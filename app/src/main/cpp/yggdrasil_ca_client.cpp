/* SPDX-License-Identifier: GPL-2.0-or-later */
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <sys/types.h>
#include <unistd.h>
#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif

#include <algorithm>
#include <cstdarg>
#include <ctime>
#include <set>
#include <string>
#include <utility>
#include <vector>

#include "yggdrasil_ca_paths.h"

// RootService returns client output over a pipe; thread-local capture avoids
// redirecting process-wide stdout while other root services are active.
static thread_local std::string *ca_output_capture;

static int ca_client_vprint(FILE *stream, const char *format, va_list arguments)
{
    if (!ca_output_capture)
        return stream == stdout ? vprintf(format, arguments) : vfprintf(stream, format, arguments);

    va_list measure;
    va_copy(measure, arguments);
    int length = vsnprintf(nullptr, 0, format, measure);
    va_end(measure);
    if (length < 0)
        return length;
    size_t start = ca_output_capture->size();
    ca_output_capture->resize(start + static_cast<size_t>(length) + 1);
    vsnprintf(ca_output_capture->data() + start, static_cast<size_t>(length) + 1, format, arguments);
    ca_output_capture->resize(start + static_cast<size_t>(length));
    return length;
}

static int ca_client_printf(const char *format, ...)
{
    va_list arguments;
    va_start(arguments, format);
    int result = ca_client_vprint(stdout, format, arguments);
    va_end(arguments);
    return result;
}

static int ca_client_fprintf(FILE *stream, const char *format, ...)
{
    va_list arguments;
    va_start(arguments, format);
    int result = ca_client_vprint(stream, format, arguments);
    va_end(arguments);
    return result;
}

#define printf ca_client_printf
#define fprintf ca_client_fprintf

static_assert(sizeof(ygg_ca_request) == 32, "CA request ABI");
static_assert(sizeof(ygg_ca_rule) == 512, "CA rule ABI");

static int ca_usage()
{
    fprintf(stderr,
        "Usage:\n"
        "  yggdrasil_client ca sync (--uid UID | --global) [--system-dir PATH] [--source-dir PATH] [--managed-dir PATH] [--dry-run | --repair-permissions]\n"
        "  yggdrasil_client ca apply (--uid UID | --global) [--managed-dir PATH] VIRTUAL BACKING [VIRTUAL BACKING ...] [--dry-run]\n"
        "  yggdrasil_client ca list (--uid UID | --global)\n"
        "  yggdrasil_client ca clear (--uid UID | --global) [--managed-dir PATH]\n"
        "Global sync requires --source-dir and does not support --repair-permissions.\n"
        "Backing files must be readable by every target UID.\n"
        "Stop the target app before changing rules; restart it afterwards.\n");
    return 2;
}

static constexpr size_t CA_MAX_CERTIFICATE = 4U * 1024U * 1024U;

struct ca_der_tlv {
    unsigned char tag;
    size_t content;
    size_t length;
    size_t end;
};

static bool ca_is_space(unsigned char value)
{
    return value == ' ' || value == '\t' || value == '\r' || value == '\n' ||
           value == '\f' || value == '\v';
}

static bool ca_parse_der_tlv(const std::vector<unsigned char> &der, size_t offset,
                             ca_der_tlv *out)
{
    if (!out || offset >= der.size())
        return false;
    unsigned char first = der[offset++];
    size_t length = 0;
    if ((first & 0x1fU) == 0x1fU)
        return false;
    if (offset >= der.size())
        return false;
    unsigned char length_byte = der[offset++];
    if (!(length_byte & 0x80U)) {
        length = length_byte;
    } else {
        size_t bytes = length_byte & 0x7fU;
        if (!bytes || bytes > sizeof(size_t) || offset + bytes > der.size())
            return false;
        if (!der[offset])
            return false;
        for (size_t i = 0; i < bytes; i++)
            length = (length << 8) | der[offset++];
        if (length < 128)
            return false;
    }
    if (length > der.size() - offset)
        return false;
    out->tag = first;
    out->content = offset;
    out->length = length;
    out->end = offset + length;
    return true;
}

static bool ca_validate_der(const std::vector<unsigned char> &der)
{
    ca_der_tlv certificate;
    ca_der_tlv tbs;
    ca_der_tlv algorithm;
    ca_der_tlv signature;
    size_t offset;

    if (!ca_parse_der_tlv(der, 0, &certificate) || certificate.tag != 0x30 ||
        certificate.end != der.size())
        return false;
    offset = certificate.content;
    if (!ca_parse_der_tlv(der, offset, &tbs) || tbs.tag != 0x30)
        return false;
    offset = tbs.end;
    if (!ca_parse_der_tlv(der, offset, &algorithm) || algorithm.tag != 0x30 ||
        !algorithm.length)
        return false;
    offset = algorithm.end;
    if (!ca_parse_der_tlv(der, offset, &signature) || signature.tag != 0x03 ||
        signature.length < 2 || der[signature.content] != 0 ||
        signature.end != certificate.end)
        return false;
    return true;
}

static bool ca_subject_der(const std::vector<unsigned char> &der,
                           std::vector<unsigned char> *subject)
{
    ca_der_tlv certificate;
    ca_der_tlv tbs;
    ca_der_tlv field;
    size_t offset;
    size_t subject_start;

    if (!ca_parse_der_tlv(der, 0, &certificate) || certificate.tag != 0x30 ||
        !ca_parse_der_tlv(der, certificate.content, &tbs) || tbs.tag != 0x30)
        return false;
    offset = tbs.content;
    if (offset < tbs.end && der[offset] == 0xa0) {
        if (!ca_parse_der_tlv(der, offset, &field))
            return false;
        offset = field.end;
    }
    if (!ca_parse_der_tlv(der, offset, &field) || field.tag != 0x02)
        return false;
    offset = field.end;
    if (!ca_parse_der_tlv(der, offset, &field) || field.tag != 0x30)
        return false;
    offset = field.end;
    if (!ca_parse_der_tlv(der, offset, &field) || field.tag != 0x30)
        return false;
    offset = field.end;
    if (!ca_parse_der_tlv(der, offset, &field) || field.tag != 0x30)
        return false;
    offset = field.end;
    subject_start = offset;
    if (!ca_parse_der_tlv(der, offset, &field) || field.tag != 0x30)
        return false;
    subject->assign(der.begin() + subject_start, der.begin() + field.end);
    return true;
}

static uint32_t ca_md5_rotate(uint32_t value, unsigned int shift)
{
    return (value << shift) | (value >> (32U - shift));
}

static void ca_md5_transform(uint32_t state[4], const unsigned char block[64])
{
    static const unsigned int shifts[64] = {
        7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
        5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
        4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
        6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
    };
    static const uint32_t constants[64] = {
        0xd76aa478U, 0xe8c7b756U, 0x242070dbU, 0xc1bdceeeU,
        0xf57c0fafU, 0x4787c62aU, 0xa8304613U, 0xfd469501U,
        0x698098d8U, 0x8b44f7afU, 0xffff5bb1U, 0x895cd7beU,
        0x6b901122U, 0xfd987193U, 0xa679438eU, 0x49b40821U,
        0xf61e2562U, 0xc040b340U, 0x265e5a51U, 0xe9b6c7aaU,
        0xd62f105dU, 0x02441453U, 0xd8a1e681U, 0xe7d3fbc8U,
        0x21e1cde6U, 0xc33707d6U, 0xf4d50d87U, 0x455a14edU,
        0xa9e3e905U, 0xfcefa3f8U, 0x676f02d9U, 0x8d2a4c8aU,
        0xfffa3942U, 0x8771f681U, 0x6d9d6122U, 0xfde5380cU,
        0xa4beea44U, 0x4bdecfa9U, 0xf6bb4b60U, 0xbebfbc70U,
        0x289b7ec6U, 0xeaa127faU, 0xd4ef3085U, 0x04881d05U,
        0xd9d4d039U, 0xe6db99e5U, 0x1fa27cf8U, 0xc4ac5665U,
        0xf4292244U, 0x432aff97U, 0xab9423a7U, 0xfc93a039U,
        0x655b59c3U, 0x8f0ccc92U, 0xffeff47dU, 0x85845dd1U,
        0x6fa87e4fU, 0xfe2ce6e0U, 0xa3014314U, 0x4e0811a1U,
        0xf7537e82U, 0xbd3af235U, 0x2ad7d2bbU, 0xeb86d391U,
    };
    uint32_t words[16];
    uint32_t a = state[0];
    uint32_t b = state[1];
    uint32_t c = state[2];
    uint32_t d = state[3];
    for (unsigned int i = 0; i < 16; i++)
        words[i] = block[i * 4] | (block[i * 4 + 1] << 8) |
                   (block[i * 4 + 2] << 16) | (block[i * 4 + 3] << 24);
    for (unsigned int i = 0; i < 64; i++) {
        uint32_t f;
        unsigned int index;
        if (i < 16) {
            f = (b & c) | (~b & d);
            index = i;
        } else if (i < 32) {
            f = (d & b) | (~d & c);
            index = (5 * i + 1) % 16;
        } else if (i < 48) {
            f = b ^ c ^ d;
            index = (3 * i + 5) % 16;
        } else {
            f = c ^ (b | ~d);
            index = (7 * i) % 16;
        }
        uint32_t next = d;
        d = c;
        c = b;
        b += ca_md5_rotate(a + f + constants[i] + words[index], shifts[i]);
        a = next;
    }
    state[0] += a;
    state[1] += b;
    state[2] += c;
    state[3] += d;
}

static bool ca_subject_hash_old(const std::vector<unsigned char> &der,
                                std::string *hash)
{
    std::vector<unsigned char> subject;
    std::vector<unsigned char> padded;
    uint32_t state[4] = {0x67452301U, 0xefcdab89U, 0x98badcfeU, 0x10325476U};
    unsigned char digest[16];
    uint32_t value;

    if (!ca_subject_der(der, &subject))
        return false;
    padded = subject;
    padded.push_back(0x80);
    while ((padded.size() % 64) != 56)
        padded.push_back(0);
    uint64_t bits = static_cast<uint64_t>(subject.size()) * 8;
    for (unsigned int i = 0; i < 8; i++)
        padded.push_back(static_cast<unsigned char>(bits >> (i * 8)));
    for (size_t offset = 0; offset < padded.size(); offset += 64)
        ca_md5_transform(state, padded.data() + offset);
    for (unsigned int i = 0; i < 4; i++) {
        digest[i * 4] = state[i] & 0xff;
        digest[i * 4 + 1] = (state[i] >> 8) & 0xff;
        digest[i * 4 + 2] = (state[i] >> 16) & 0xff;
        digest[i * 4 + 3] = (state[i] >> 24) & 0xff;
    }
    value = digest[0] | (digest[1] << 8) | (digest[2] << 16) |
            (digest[3] << 24);
    char rendered[9];
    snprintf(rendered, sizeof(rendered), "%08x", value);
    *hash = rendered;
    return true;
}

static int ca_base64_value(unsigned char value)
{
    if (value >= 'A' && value <= 'Z')
        return value - 'A';
    if (value >= 'a' && value <= 'z')
        return value - 'a' + 26;
    if (value >= '0' && value <= '9')
        return value - '0' + 52;
    if (value == '+')
        return 62;
    if (value == '/')
        return 63;
    return -1;
}

static bool ca_decode_pem(const std::vector<unsigned char> &input,
                          std::vector<unsigned char> *der)
{
    static constexpr char begin[] = "-----BEGIN CERTIFICATE-----";
    static constexpr char end[] = "-----END CERTIFICATE-----";
    size_t begin_at = 0;
    size_t end_at;
    std::string encoded;

    while (begin_at < input.size() && ca_is_space(input[begin_at]))
        begin_at++;
    if (begin_at + sizeof(begin) - 1 > input.size() ||
        memcmp(input.data() + begin_at, begin, sizeof(begin) - 1))
        return false;
    begin_at += sizeof(begin) - 1;
    end_at = begin_at;
    while (end_at < input.size() && input[end_at] != '-')
        end_at++;
    if (end_at == input.size() || end_at + sizeof(end) - 1 > input.size() ||
        memcmp(input.data() + end_at, end, sizeof(end) - 1))
        return false;
    for (size_t i = begin_at; i < end_at; i++) {
        unsigned char value = input[i];
        if (!ca_is_space(value))
            encoded.push_back(static_cast<char>(value));
    }
    end_at += sizeof(end) - 1;
    while (end_at < input.size()) {
        if (!ca_is_space(input[end_at]))
            return false;
        end_at++;
    }
    if (encoded.empty() || encoded.size() % 4)
        return false;
    der->clear();
    for (size_t i = 0; i < encoded.size(); i += 4) {
        int a = ca_base64_value(encoded[i]);
        int b = ca_base64_value(encoded[i + 1]);
        bool third_pad = encoded[i + 2] == '=';
        bool fourth_pad = encoded[i + 3] == '=';
        int c = third_pad ? 0 : ca_base64_value(encoded[i + 2]);
        int d = fourth_pad ? 0 : ca_base64_value(encoded[i + 3]);
        if (a < 0 || b < 0 || c < 0 || d < 0 ||
            (third_pad && !fourth_pad) ||
            ((third_pad || fourth_pad) && i + 4 != encoded.size()) ||
            (third_pad && (b & 0x0f)) || (!third_pad && fourth_pad && (c & 3)))
            return false;
        der->push_back(static_cast<unsigned char>((a << 2) | (b >> 4)));
        if (!third_pad)
            der->push_back(static_cast<unsigned char>((b << 4) | (c >> 2)));
        if (!fourth_pad)
            der->push_back(static_cast<unsigned char>((c << 6) | d));
    }
    return !der->empty();
}

static bool ca_read_certificate(const std::string &path,
                                std::vector<unsigned char> *der)
{
    int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
    struct stat st;
    std::vector<unsigned char> input;
    ssize_t count;

    if (fd < 0)
        return false;
    if (fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_nlink != 1 ||
        st.st_size <= 0 || static_cast<uint64_t>(st.st_size) > CA_MAX_CERTIFICATE) {
        close(fd);
        return false;
    }
    input.resize(static_cast<size_t>(st.st_size));
    size_t read_bytes = 0;
    while (read_bytes < input.size()) {
        count = read(fd, input.data() + read_bytes, input.size() - read_bytes);
        if (count <= 0) {
            close(fd);
            return false;
        }
        read_bytes += static_cast<size_t>(count);
    }
    close(fd);
    size_t first = 0;
    while (first < input.size() && ca_is_space(input[first]))
        first++;
    if (first < input.size() && input[first] == '-') {
        if (!ca_decode_pem(input, der))
            return false;
    } else {
        *der = std::move(input);
    }
    return ca_validate_der(*der);
}

static std::string ca_base64_encode(const std::vector<unsigned char> &der)
{
    static constexpr char alphabet[] =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    std::string encoded;
    encoded.reserve(((der.size() + 2) / 3) * 4);
    for (size_t i = 0; i < der.size(); i += 3) {
        size_t remaining = der.size() - i;
        unsigned int value = der[i] << 16;
        if (remaining > 1)
            value |= der[i + 1] << 8;
        if (remaining > 2)
            value |= der[i + 2];
        encoded.push_back(alphabet[(value >> 18) & 63]);
        encoded.push_back(alphabet[(value >> 12) & 63]);
        encoded.push_back(remaining > 1 ? alphabet[(value >> 6) & 63] : '=');
        encoded.push_back(remaining > 2 ? alphabet[value & 63] : '=');
    }
    return encoded;
}

static bool ca_write_all(int fd, const char *data, size_t length)
{
    while (length) {
        ssize_t written = write(fd, data, length);
        if (written <= 0)
            return false;
        data += written;
        length -= static_cast<size_t>(written);
    }
    return true;
}

static bool ca_write_pem(const std::string &path,
                         const std::vector<unsigned char> &der)
{
    std::string encoded = ca_base64_encode(der);
    std::string output = "-----BEGIN CERTIFICATE-----\n";
    int fd;

    for (size_t i = 0; i < encoded.size(); i += 64)
        output.append(encoded, i, std::min<size_t>(64, encoded.size() - i)).push_back('\n');
    output += "-----END CERTIFICATE-----\n";
    fd = open(path.c_str(), O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC | O_NOFOLLOW, 0644);
    if (fd < 0)
        return false;
    bool ok = ca_write_all(fd, output.data(), output.size()) && !fsync(fd) &&
              !fchmod(fd, 0644);
    int error = errno;
    close(fd);
    if (!ok)
        unlink(path.c_str());
    errno = error;
    return ok;
}

static bool ca_sync_directory(const std::string &path)
{
    int fd = open(path.c_str(), O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0)
        return false;
    bool ok = !fsync(fd);
    close(fd);
    return ok;
}

static int ca_restorecon(const std::string &path);

static bool ca_directory_secure(const std::string &path)
{
    struct stat st;
    if (lstat(path.c_str(), &st) || !S_ISDIR(st.st_mode) ||
        (st.st_mode & 0022) || (st.st_mode & 0555) != 0555)
        return false;
#ifdef __ANDROID__
    return st.st_uid == 0 || st.st_uid == 1000;
#else
    return st.st_uid == 0 || st.st_uid == static_cast<uid_t>(getuid());
#endif
}

static bool ca_ensure_directory(const std::string &path)
{
    std::string current;
    size_t start = 0;

    if (path.empty() || path[0] != '/')
        return false;
    current = "/";
    while (start < path.size()) {
        size_t slash = path.find('/', start + 1);
        std::string component = path.substr(start + 1,
                                            (slash == std::string::npos ? path.size() : slash) - start - 1);
        if (!component.empty()) {
            if (current.size() > 1)
                current += '/';
            current += component;
            struct stat st;
            bool created = false;
            if (lstat(current.c_str(), &st)) {
                if (errno != ENOENT || mkdir(current.c_str(), 0755))
                    return false;
                created = true;
                if (chmod(current.c_str(), 0755))
                    return false;
            } else if (!S_ISDIR(st.st_mode)) {
                return false;
            }
            if (created && !ca_directory_secure(current))
                return false;
        }
        if (slash == std::string::npos)
            break;
        start = slash;
    }
    return true;
}

static std::string ca_default_managed_dir(uint32_t uid)
{
    if (uid == YGG_CA_GLOBAL_UID)
        return "/data/misc/user/0/cacerts-added/.yggdrasil-pem-global";
    return "/data/misc/user/" + std::to_string(uid / 100000) +
           "/cacerts-added/.yggdrasil-pem-uid-" + std::to_string(uid);
}

static bool ca_create_generation(const std::string &root, std::string *generation)
{
    struct timespec now;
    if (!ca_ensure_directory(root) || chmod(root.c_str(), 0755) ||
        ca_restorecon(root) ||
        clock_gettime(CLOCK_REALTIME, &now))
        return false;
    if (!ca_directory_secure(root))
        return false;
    for (unsigned int attempt = 0; attempt < 100; attempt++) {
        std::string name = root + "/generation-" + std::to_string(now.tv_sec) +
                           "-" + std::to_string(now.tv_nsec) + "-" +
                           std::to_string(getpid()) + "-" + std::to_string(attempt);
        if (!mkdir(name.c_str(), 0755)) {
            if (chmod(name.c_str(), 0755)) {
                rmdir(name.c_str());
                return false;
            }
            if (!ca_directory_secure(name)) {
                rmdir(name.c_str());
                return false;
            }
            if (ca_restorecon(name)) {
                rmdir(name.c_str());
                return false;
            }
            *generation = name;
            return true;
        }
        if (errno != EEXIST)
            return false;
    }
    return false;
}

static void ca_discard_generation(const std::string &generation,
                                  const std::vector<std::string> &files)
{
    for (const auto &file : files)
        unlink(file.c_str());
    if (!generation.empty())
        rmdir(generation.c_str());
}

static bool ca_remove_tree(const std::string &path)
{
    DIR *dir = opendir(path.c_str());
    if (!dir)
        return errno == ENOENT;
    bool ok = true;
    for (;;) {
        errno = 0;
        dirent *entry = readdir(dir);
        if (!entry) {
            if (errno)
                ok = false;
            break;
        }
        if (!strcmp(entry->d_name, ".") || !strcmp(entry->d_name, ".."))
            continue;
        std::string child = path + "/" + entry->d_name;
        struct stat st;
        if (lstat(child.c_str(), &st)) {
            ok = false;
        } else if (S_ISDIR(st.st_mode)) {
            if (!ca_remove_tree(child) || rmdir(child.c_str()))
                ok = false;
        } else if (S_ISREG(st.st_mode)) {
            if (unlink(child.c_str()))
                ok = false;
        } else {
            ok = false;
        }
    }
    closedir(dir);
    return ok;
}

static bool ca_cleanup_generations(const std::string &root,
                                   const std::string &keep)
{
    struct stat root_stat;
    if (!lstat(root.c_str(), &root_stat) && !ca_directory_secure(root))
        return false;
    DIR *dir = opendir(root.c_str());
    if (!dir)
        return errno == ENOENT;
    bool ok = true;
    for (;;) {
        errno = 0;
        dirent *entry = readdir(dir);
        if (!entry) {
            if (errno)
                ok = false;
            break;
        }
        if (strncmp(entry->d_name, "generation-", 11))
            continue;
        std::string path = root + "/" + entry->d_name;
        if (path == keep)
            continue;
        struct stat st;
        if (lstat(path.c_str(), &st) || !S_ISDIR(st.st_mode) ||
            !ca_remove_tree(path) || rmdir(path.c_str()))
            ok = false;
    }
    closedir(dir);
    return ok;
}

static int ca_error(const std::string &path)
{
    fprintf(stderr, "%s: %s\n", path.c_str(), strerror(errno));
    return -1;
}

static int ca_entries(const std::string &path, std::vector<std::string> *names)
{
    DIR *dir = opendir(path.c_str());
    if (!dir)
        return ca_error(path);
    errno = 0;
    while (dirent *entry = readdir(dir)) {
        if (strcmp(entry->d_name, ".") && strcmp(entry->d_name, ".."))
            names->emplace_back(entry->d_name);
        errno = 0;
    }
    int error = errno;
    closedir(dir);
    if (error) {
        errno = error;
        return ca_error(path);
    }
    std::sort(names->begin(), names->end());
    return 0;
}

static int ca_present(const std::string &path)
{
    struct stat st;
    if (!lstat(path.c_str(), &st))
        return 1;
    if (errno == ENOENT)
        return 0;
    return ca_error(path);
}

static int ca_android_sdk()
{
#ifdef __ANDROID__
    char value[PROP_VALUE_MAX] = {};
    if (__system_property_get("ro.build.version.sdk", value) > 0)
        return atoi(value);
#endif
    return 0;
}

static int ca_restorecon(const std::string &path)
{
#ifndef __ANDROID__
    (void)path;
    return 0;
#else
    pid_t child = fork();
    if (child < 0)
        return ca_error("fork restorecon");
    if (!child) {
        execl("/system/bin/restorecon", "restorecon", path.c_str(),
              static_cast<char *>(nullptr));
        _exit(127);
    }
    int status;
    while (waitpid(child, &status, 0) < 0) {
        if (errno != EINTR)
            return ca_error("wait restorecon");
    }
    if (!WIFEXITED(status) || WEXITSTATUS(status)) {
        fprintf(stderr, "restorecon failed: %s\n", path.c_str());
        return -1;
    }
    return 0;
#endif
}

static int ca_repair_permissions(uint32_t uid, const std::string &source_dir)
{
    std::string user = std::to_string(uid / 100000);
    if (getuid() || source_dir != "/data/misc/user/" + user + "/cacerts-added") {
        fprintf(stderr, "Permission repair requires root and the default user CA directory\n");
        return -1;
    }
    int fd = open("/", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (fd < 0)
        return ca_error("/");
    for (const std::string &part : {std::string("data"), std::string("misc"),
                                    std::string("user"), user,
                                    std::string("cacerts-added")}) {
        int next = openat(fd, part.c_str(), O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
        int error = errno;
        close(fd);
        if (next < 0) {
            errno = error;
            return ca_error(source_dir);
        }
        fd = next;
    }
    struct stat st;
    if (fstat(fd, &st)) {
        int error = errno;
        close(fd);
        errno = error;
        return ca_error(source_dir);
    }
    // An app-writable store could replace entries between chmod and restorecon.
    if ((st.st_uid != 0 && st.st_uid != 1000) || (st.st_mode & 0022)) {
        close(fd);
        fprintf(stderr, "Refusing to repair an untrusted CA directory: %s\n", source_dir.c_str());
        return -1;
    }
    if (fchmod(fd, 0755)) {
        int error = errno;
        close(fd);
        errno = error;
        return ca_error(source_dir);
    }
    if (ca_restorecon(source_dir)) {
        close(fd);
        return -1;
    }
    DIR *dir = fdopendir(fd);
    if (!dir) {
        int error = errno;
        close(fd);
        errno = error;
        return ca_error(source_dir);
    }
    int result = 0;
    for (;;) {
        errno = 0;
        dirent *entry = readdir(dir);
        if (!entry) {
            if (errno)
                result = ca_error(source_dir);
            break;
        }
        if (!ygg_ca_filename_valid(entry->d_name))
            continue;
        std::string path = source_dir + "/" + entry->d_name;
        int certificate = openat(fd, entry->d_name, O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
        if (certificate < 0) {
            result = ca_error(path);
            break;
        }
        int ret = fstat(certificate, &st);
        if (!ret && (!S_ISREG(st.st_mode) || st.st_nlink != 1 ||
                     (st.st_uid != 0 && st.st_uid != 1000))) {
            errno = EPERM;
            ret = -1;
        }
        if (!ret)
            ret = fchmod(certificate, 0644);
        int error = errno;
        close(certificate);
        if (ret) {
            errno = error;
            result = ca_error(path);
            break;
        }
        if (ca_restorecon(path)) {
            result = -1;
            break;
        }
        printf("Restored CA permissions and Android label: %s\n", path.c_str());
    }
    closedir(dir);
    return result;
}

static int ca_add_rule(std::vector<ygg_ca_rule> *rules,
                       const std::string &virtual_path,
                       const std::string &backing_path)
{
    ygg_ca_rule rule = {};
    if (virtual_path.size() >= sizeof(rule.virtual_path) ||
        backing_path.size() >= sizeof(rule.backing_path)) {
        fprintf(stderr, "CA path exceeds %u bytes\n", YGG_CA_PATH_MAX - 1);
        return -1;
    }
    memcpy(rule.virtual_path, virtual_path.c_str(), virtual_path.size() + 1);
    memcpy(rule.backing_path, backing_path.c_str(), backing_path.size() + 1);
    if (!ygg_ca_rule_valid(&rule)) {
        fprintf(stderr, "Invalid CA alias: %s -> %s\n",
                virtual_path.c_str(), backing_path.c_str());
        return -1;
    }
    for (const auto &existing : *rules) {
        if (!strcmp(existing.virtual_path, rule.virtual_path)) {
            fprintf(stderr, "Duplicate virtual CA path: %s\n", rule.virtual_path);
            return -1;
        }
    }
    if (rules->size() == YGG_CA_MAX_RULES) {
        fprintf(stderr, "Too many CA aliases (maximum %u per UID)\n", YGG_CA_MAX_RULES);
        return -1;
    }
    rules->push_back(rule);
    return 0;
}

struct ca_managed_certificate {
    std::vector<unsigned char> der;
    std::string path;
};

static int ca_publish_certificate(const std::vector<unsigned char> &der,
                                   const std::string &hash,
                                   const std::string &managed_dir,
                                   bool write_managed,
                                   std::vector<ca_managed_certificate> *certificates,
                                   std::vector<std::string> *staged,
                                   std::string *published)
{
    for (const auto &certificate : *certificates) {
        if (certificate.der == der) {
            *published = certificate.path;
            return 0;
        }
    }
    unsigned int index = 0;
    for (;;) {
        *published = managed_dir + "/" + hash + "." + std::to_string(index++);
        if (std::none_of(certificates->begin(), certificates->end(),
                         [&](const ca_managed_certificate &certificate) {
                             return certificate.path == *published;
                         }))
            break;
    }
    if (published->size() >= YGG_CA_PATH_MAX) {
        fprintf(stderr, "Managed CA path exceeds %u bytes: %s\n",
                YGG_CA_PATH_MAX - 1, published->c_str());
        return -1;
    }
    if (write_managed) {
        if (!ca_write_pem(*published, der)) {
            fprintf(stderr, "Unable to publish managed PEM copy: %s\n", published->c_str());
            return -1;
        }
        if (staged)
            staged->push_back(*published);
        if (ca_restorecon(*published)) {
            unlink(published->c_str());
            return -1;
        }
    }
    certificates->push_back({der, *published});
    return 0;
}

static int ca_plan_managed(uint32_t uid, std::string system_dir,
                           const std::string &source_dir,
                           const std::string &managed_dir,
                           std::vector<ygg_ca_rule> *rules,
                           std::vector<std::string> *staged,
                           bool write_managed,
                           int sdk = ca_android_sdk())
{
    struct ca_store {
        std::string directory;
        std::set<std::string> occupied;
    };
    std::vector<ca_store> stores;
    std::vector<ca_managed_certificate> certificates;
    std::vector<std::string> source_names;
    std::string removed_dir;

    if (uid == YGG_CA_GLOBAL_UID) {
        const std::string added_suffix = "/cacerts-added";
        if (source_dir.size() >= added_suffix.size() &&
            source_dir.compare(source_dir.size() - added_suffix.size(),
                               added_suffix.size(), added_suffix) == 0)
            removed_dir = source_dir.substr(0, source_dir.size() - added_suffix.size()) +
                          "/cacerts-removed";
    } else {
        removed_dir = "/data/misc/user/" + std::to_string(uid / 100000) +
                      "/cacerts-removed";
    }

    if (system_dir.empty()) {
        stores.push_back({YGG_CA_SYSTEM_DIR, {}});
        if (!sdk || sdk >= 34) {
            int present = ca_present(YGG_CA_APEX_DIR);
            if (present < 0)
                return -1;
            if (present)
                stores.push_back({YGG_CA_APEX_DIR, {}});
        }
    } else if (system_dir != YGG_CA_SYSTEM_DIR && system_dir != YGG_CA_APEX_DIR) {
        fprintf(stderr, "--system-dir must name a supported system CA directory\n");
        return -1;
    } else {
        stores.push_back({system_dir, {}});
    }
    for (auto &store : stores) {
        std::vector<std::string> names;
        if (ca_entries(store.directory, &names))
            return -1;
        store.occupied.insert(names.begin(), names.end());
    }
    if (ca_entries(source_dir, &source_names))
        return -1;

    for (const auto &name : source_names) {
        struct stat st;
        if (!ygg_ca_filename_valid(name.c_str()))
            continue;
        std::string backing = source_dir + "/" + name;
        if (lstat(backing.c_str(), &st))
            return ca_error(backing);
        if (!S_ISREG(st.st_mode)) {
            fprintf(stderr, "Certificate is not a regular file: %s\n", backing.c_str());
            return -1;
        }
        if (st.st_nlink != 1 ||
#ifdef __ANDROID__
            (st.st_uid != 0 && st.st_uid != 1000) || (st.st_mode & 0022)
#else
            false
#endif
        ) {
            fprintf(stderr, "Certificate is not in a trusted CA store: %s\n",
                    backing.c_str());
            return -1;
        }
        // Android can leave empty slots to preserve a hash's numeric sequence.
        if (!st.st_size)
            continue;
        std::vector<unsigned char> der;
        if (!ca_read_certificate(backing, &der)) {
            fprintf(stderr, "Invalid DER/PEM X.509 certificate: %s\n", backing.c_str());
            return -1;
        }
        std::string certificate_hash;
        if (!ca_subject_hash_old(der, &certificate_hash) ||
            certificate_hash != name.substr(0, 8)) {
            fprintf(stderr, "Certificate subject hash does not match filename: %s\n",
                    backing.c_str());
            return -1;
        }
        std::string published = backing;
        if (!managed_dir.empty() &&
            ca_publish_certificate(der, certificate_hash, managed_dir, write_managed,
                                    &certificates, staged, &published))
            return -1;
        for (auto &store : stores) {
            std::string candidate;
            unsigned int index;
            for (index = 0; index < 65536; index++) {
                candidate = certificate_hash + "." + std::to_string(index);
                if (!store.occupied.count(candidate))
                    break;
            }
            if (index == 65536) {
                fprintf(stderr, "No free CA suffix for %s in %s\n",
                        name.c_str(), store.directory.c_str());
                return -1;
            }
            int removed = removed_dir.empty() ? 0 :
                          ca_present(removed_dir + "/" + candidate);
            if (removed < 0)
                return -1;
            if (removed) {
                if (uid == YGG_CA_GLOBAL_UID)
                    fprintf(stderr, "CA slot %s is marked removed in the source user's store; restore it before syncing\n",
                            candidate.c_str());
                else
                    fprintf(stderr, "CA slot %s is marked removed for user %u; restore it before syncing\n",
                            candidate.c_str(), uid / 100000);
                return -1;
            }
            if (ca_add_rule(rules, store.directory + "/" + candidate, published))
                return -1;
            store.occupied.insert(candidate);
        }
    }
    return 0;
}

static int ca_plan(uint32_t uid, std::string system_dir,
                   const std::string &source_dir,
                   std::vector<ygg_ca_rule> *rules,
                   int sdk = ca_android_sdk())
{
    return ca_plan_managed(uid, std::move(system_dir), source_dir, "", rules,
                           nullptr, false, sdk);
}

static long ca_request(uint32_t op, uint32_t uid, std::vector<ygg_ca_rule> *rules)
{
    ygg_ca_request request = {};
    request.size = sizeof(request);
    request.version = YGG_CA_ABI_VERSION;
    request.op = op;
    request.uid = uid;
    request.count = rules->size();
    request.rules = rules->empty() ? 0 : reinterpret_cast<uintptr_t>(rules->data());
    return prctl(PR_YGGDRASIL_CA_TRUST, &request, 0, 0, 0);
}

int ygg_ca_client_main(int argc, char **argv)
{
    uint32_t uid = 0;
    bool global = false;
    bool dry_run = false;
    bool repair_permissions = false;
    std::string system_dir;
    std::string source_dir;
    std::string managed_dir;
    std::string generation;
    std::vector<std::string> staged;
    std::vector<std::string> paths;
    std::vector<ygg_ca_rule> rules;

    if (argc < 2)
        return ca_usage();
    std::string action = argv[1];
    for (int i = 2; i < argc; i++) {
        std::string option = argv[i];
        if (option == "--dry-run") {
            dry_run = true;
        } else if (option == "--repair-permissions") {
            repair_permissions = true;
        } else if (option == "--global" && !global) {
            global = true;
        } else if (option == "--uid" && i + 1 < argc) {
            char *end;
            const char *value = argv[++i];
            errno = 0;
            unsigned long long parsed = strtoull(value, &end, 10);
            if (errno || !*value || *value < '0' || *value > '9' || *end ||
                !parsed || parsed >= UINT32_MAX || uid)
                return ca_usage();
            uid = static_cast<uint32_t>(parsed);
        } else if (option == "--system-dir" && i + 1 < argc && system_dir.empty()) {
            system_dir = argv[++i];
        } else if (option == "--source-dir" && i + 1 < argc && source_dir.empty()) {
            source_dir = argv[++i];
        } else if (option == "--managed-dir" && i + 1 < argc && managed_dir.empty()) {
            managed_dir = argv[++i];
        } else if (!option.empty() && option[0] == '/') {
            paths.push_back(option);
        } else {
            return ca_usage();
        }
    }
    if ((global ? uid != 0 : uid == 0) || (dry_run && repair_permissions) ||
        (global && repair_permissions))
        return ca_usage();
    uint32_t policy_uid = global ? YGG_CA_GLOBAL_UID : uid;

    if (action == "sync") {
        if (!paths.empty())
            return ca_usage();
        if (global && source_dir.empty())
            return ca_usage();
        if (source_dir.empty())
            source_dir = "/data/misc/user/" + std::to_string(uid / 100000) +
                         "/cacerts-added";
        if (repair_permissions && ca_repair_permissions(uid, source_dir))
            return 1;
        if (managed_dir.empty())
            managed_dir = ca_default_managed_dir(policy_uid);
        if (dry_run) {
            managed_dir += "/planned";
            if (ca_plan_managed(policy_uid, system_dir, source_dir, managed_dir, &rules,
                                nullptr, false))
                return 1;
        } else {
            if (!ca_create_generation(managed_dir, &generation)) {
                fprintf(stderr, "Unable to create managed CA generation under %s\n",
                        managed_dir.c_str());
                return 1;
            }
            if (ca_plan_managed(policy_uid, system_dir, source_dir, generation, &rules,
                                &staged, true)) {
                ca_discard_generation(generation, staged);
                return 1;
            }
        }
    } else {
        if (!system_dir.empty() || !source_dir.empty() || repair_permissions ||
            (!managed_dir.empty() && action != "apply" && action != "clear"))
            return ca_usage();
        if (action == "apply") {
            if (paths.empty() || paths.size() % 2)
                return ca_usage();
            if (managed_dir.empty())
                managed_dir = ca_default_managed_dir(policy_uid);
            if (!dry_run && !ca_create_generation(managed_dir, &generation)) {
                fprintf(stderr, "Unable to create managed CA generation under %s\n",
                        managed_dir.c_str());
                return 1;
            }
            std::vector<ca_managed_certificate> certificates;
            for (size_t i = 0; i < paths.size(); i += 2) {
                std::string name = paths[i].substr(paths[i].find_last_of('/') + 1);
                std::string destination;
                std::vector<unsigned char> der;
                if (!ygg_ca_filename_valid(name.c_str()) ||
                    !ca_read_certificate(paths[i + 1], &der)) {
                    fprintf(stderr, "Invalid DER/PEM X.509 certificate: %s\n",
                            paths[i + 1].c_str());
                    if (!generation.empty())
                        ca_discard_generation(generation, staged);
                    return 1;
                }
                std::string certificate_hash;
                if (!ca_subject_hash_old(der, &certificate_hash) ||
                    certificate_hash != name.substr(0, 8)) {
                    fprintf(stderr, "Certificate subject hash does not match filename: %s\n",
                            paths[i + 1].c_str());
                    if (!generation.empty())
                        ca_discard_generation(generation, staged);
                    return 1;
                }
                if (ca_publish_certificate(der, certificate_hash,
                                            dry_run ? managed_dir + "/planned" : generation,
                                            !dry_run, &certificates, &staged, &destination) ||
                    ca_add_rule(&rules, paths[i], destination)) {
                    if (!generation.empty())
                        ca_discard_generation(generation, staged);
                    return 1;
                }
            }
        } else if (action == "list") {
            if (!paths.empty() || dry_run || !managed_dir.empty())
                return ca_usage();
            rules.resize(YGG_CA_MAX_RULES);
            long count = ca_request(YGG_CA_OP_QUERY, policy_uid, &rules);
            if (count < 0)
                return ca_error("CA query"), 1;
            rules.resize(count);
        } else if (action != "clear" || !paths.empty() || dry_run) {
            return ca_usage();
        }
        if (action == "clear" && managed_dir.empty())
            managed_dir = ca_default_managed_dir(policy_uid);
    }
    if (action == "clear") {
        struct stat managed_stat;
        if (!lstat(managed_dir.c_str(), &managed_stat) &&
            !ca_directory_secure(managed_dir)) {
            fprintf(stderr, "Refusing to clean an untrusted managed CA directory: %s\n",
                    managed_dir.c_str());
            return 1;
        }
    }
    if (!generation.empty() && (!ca_sync_directory(generation) ||
                                !ca_sync_directory(managed_dir))) {
        fprintf(stderr, "Unable to sync managed CA generation: %s\n",
                generation.c_str());
        ca_discard_generation(generation, staged);
        return 1;
    }
    for (const auto &rule : rules) {
        if (global)
            printf("global %s -> %s\n", rule.virtual_path, rule.backing_path);
        else
            printf("uid=%u %s -> %s\n", uid, rule.virtual_path, rule.backing_path);
    }
    if (action != "list" && !dry_run) {
        if (ca_request(YGG_CA_OP_REPLACE, policy_uid, &rules) < 0) {
            if (!generation.empty())
                ca_discard_generation(generation, staged);
            return ca_error("CA replace"), 1;
        }
        if (!generation.empty())
            printf("Managed PEM generation: %s\n", generation.c_str());
        if (!generation.empty() &&
            !ca_cleanup_generations(managed_dir, rules.empty() ? "" : generation))
            fprintf(stderr, "Warning: unable to remove stale managed CA generations under %s\n",
                    managed_dir.c_str());
        if (action == "clear" && !ca_cleanup_generations(managed_dir, ""))
            fprintf(stderr, "Warning: unable to remove stale managed CA generations under %s\n",
                    managed_dir.c_str());
    }
    if (global)
        printf("%s%zu CA aliases for global scope\n",
               dry_run ? "Planned " : action == "list" ? "Found " : "Published ",
               rules.size());
    else
        printf("%s%zu CA aliases for UID %u\n",
               dry_run ? "Planned " : action == "list" ? "Found " : "Published ",
               rules.size(), uid);
    return 0;
}
