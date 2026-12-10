/* SPDX-License-Identifier: GPL-2.0-or-later */
#include <jni.h>

#include <string>
#include <vector>

/**
 * Runs the Manager CA command as the current process user.
 * @param arguments Command and arguments, excluding argv[0].
 * @param output Receives captured stdout and stderr when non-null.
 * @return The command's exit status.
 */
int ygg_ca_manager_run(const std::vector<std::string> &arguments, std::string *output);

/**
 * JNI bridge that runs a CA command and returns its exit status and captured output.
 * @param env JNI environment for the calling thread.
 * @param java_arguments Java array containing the command and arguments.
 * @return String array containing the exit status followed by captured output.
 */
extern "C" JNIEXPORT jobjectArray JNICALL
Java_ng1ok_yggdrasilmanager_native_YggdrasilNative_caClientRun(
    JNIEnv *env, jobject, jobjectArray java_arguments)
{
    jsize count = env->GetArrayLength(java_arguments);
    std::vector<std::string> arguments;
    arguments.reserve(static_cast<size_t>(count));
    for (jsize i = 0; i < count; ++i) {
        auto value = static_cast<jstring>(env->GetObjectArrayElement(java_arguments, i));
        if (!value)
            return nullptr;
        const char *chars = env->GetStringUTFChars(value, nullptr);
        if (!chars) {
            env->DeleteLocalRef(value);
            return nullptr;
        }
        arguments.emplace_back(chars);
        env->ReleaseStringUTFChars(value, chars);
        env->DeleteLocalRef(value);
    }

    std::string output;
    int result = ygg_ca_manager_run(arguments, &output);
    jobjectArray response = env->NewObjectArray(2, env->FindClass("java/lang/String"), nullptr);
    if (!response)
        return nullptr;
    jstring status = env->NewStringUTF(std::to_string(result).c_str());
    jstring body = env->NewStringUTF(output.c_str());
    if (!status || !body)
        return nullptr;
    env->SetObjectArrayElement(response, 0, status);
    env->SetObjectArrayElement(response, 1, body);
    env->DeleteLocalRef(status);
    env->DeleteLocalRef(body);
    return response;
}
