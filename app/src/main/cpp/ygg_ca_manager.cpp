/* SPDX-License-Identifier: GPL-2.0-or-later */
/* Keep sync/clear, validation, collision allocation and PEM publication in the
 * upstream client. Manager adds a bounded, tab-separated read protocol only. */
#include "yggdrasil_ca_client.cpp"

static bool manager_number(const char *value, uint32_t *number)
{
    char *end;
    errno = 0;
    unsigned long long parsed = strtoull(value, &end, 10);
    if (errno || !*value || *value < '0' || *value > '9' || *end || parsed >= UINT32_MAX)
        return false;
    *number = static_cast<uint32_t>(parsed);
    return true;
}

static int manager_certificates(uint32_t user)
{
    std::string directory = "/data/misc/user/" + std::to_string(user) + "/cacerts-added";
    struct stat st;
    if (lstat(directory.c_str(), &st) && errno == ENOENT)
        return 0;
    std::vector<std::string> names;
    if (ca_entries(directory, &names))
        return 1;
    for (const auto &name : names) {
        if (!ygg_ca_filename_valid(name.c_str()))
            continue;
        std::string path = directory + "/" + name;
        if (lstat(path.c_str(), &st))
            return ca_error(path), 1;
        // Android retains zero-byte tombstones to keep hash suffixes stable.
        if (S_ISREG(st.st_mode) && !st.st_size)
            continue;
        std::vector<unsigned char> der;
        if (!ca_read_certificate(path, &der)) {
            printf("INVALID\t%u\t%s\n", user, name.c_str());
            continue;
        }
        printf("CERT\t%u\t%s\t%s\n", user, name.c_str(), ca_base64_encode(der).c_str());
    }
    return 0;
}

static int manager_rules(uint32_t uid)
{
    std::vector<ygg_ca_rule> rules(YGG_CA_MAX_RULES);
    long count = ca_request(YGG_CA_OP_QUERY, uid, &rules);
    if (count < 0)
        return ca_error("CA query"), 1;
    if (count > YGG_CA_MAX_RULES)
        return 1;
    if (uid == YGG_CA_GLOBAL_UID)
        printf("GLOBAL\t%ld\n", count);
    else
        printf("UID\t%u\t%ld\n", uid, count);
    rules.resize(count);
    for (const auto &rule : rules) {
        if (!ygg_ca_rule_valid(&rule))
            return 1;
        std::vector<unsigned char> der;
        // Rules can outlive their backing file. Preserve the rule and expose
        // the missing bytes instead of reporting a successful certificate.
        if (!ca_read_certificate(rule.backing_path, &der))
            der.clear();
        if (uid == YGG_CA_GLOBAL_UID)
            printf("GLOBAL_RULE\t%s\t%s\t%s\n", rule.virtual_path,
                   rule.backing_path, ca_base64_encode(der).c_str());
        else
            printf("RULE\t%u\t%s\t%s\t%s\n", uid, rule.virtual_path,
                   rule.backing_path, ca_base64_encode(der).c_str());
    }
    return 0;
}

/** Runs the upstream CLI or Manager's certificate/rule inventory as root. */
static int ygg_ca_manager_main(int argc, char **argv)
{
    if (getuid()) {
        fprintf(stderr, "CA trust requires root\n");
        return 1;
    }
    for (int i = 2; i < argc; ++i) {
        if (strcmp(argv[i], "--global"))
            continue;
        // Older kernels accept the sentinel as an ordinary UID but do not apply it globally.
        constexpr long global_ca_version = (2L << 16) | (5L << 8) | 1L;
        if (prctl(PR_YGGDRASIL_GET_VERSION, 0, 0, 0, 0) < global_ca_version) {
            fprintf(stderr, "Global CA trust requires Yggdrasil 2.5.1 or newer\n");
            return 1;
        }
        break;
    }
    if (argc >= 2 && !strcmp(argv[1], "manager-list")) {
        if (argc == 3 && !strcmp(argv[2], "--global"))
            return manager_rules(YGG_CA_GLOBAL_UID);
        if (argc < 3)
            return 2;
        for (int i = 2; i < argc; ++i) {
            uint32_t uid;
            if (!manager_number(argv[i], &uid) || !uid)
                return 2;
            if (manager_rules(uid))
                return 1;
        }
        return 0;
    }
    if (argc == 3 && !strcmp(argv[1], "manager-certificates")) {
        uint32_t user;
        if (!manager_number(argv[2], &user) || user > 21474)
            return 2;
        return manager_certificates(user);
    }
    return ygg_ca_client_main(argc, argv);
}

int ygg_ca_manager_run(const std::vector<std::string> &arguments, std::string *output)
{
    std::vector<char *> argv;
    argv.reserve(arguments.size() + 1);
    argv.push_back(const_cast<char *>("yggdrasil_ca"));
    for (const std::string &argument : arguments)
        argv.push_back(const_cast<char *>(argument.c_str()));

    std::string captured;
    struct CaptureReset {
        std::string *previous;
        ~CaptureReset() { ca_output_capture = previous; }
    } reset{ca_output_capture};
    ca_output_capture = &captured;
    int result = ygg_ca_manager_main(static_cast<int>(argv.size()), argv.data());
    if (output)
        *output = std::move(captured);
    return result;
}

#ifndef YGG_CA_LIBRARY
int main(int argc, char **argv)
{
    std::vector<std::string> arguments;
    arguments.reserve(static_cast<size_t>(argc > 0 ? argc - 1 : 0));
    for (int i = 1; i < argc; ++i)
        arguments.emplace_back(argv[i]);
    return ygg_ca_manager_run(arguments, nullptr);
}
#endif
