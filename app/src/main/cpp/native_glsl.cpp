#include <jni.h>
#include <shaderc/shaderc.hpp>
#include <algorithm>
#include <cstdint>
#include <string>

namespace {
// Source and diagnostics use regular UTF-8, not JNI's modified UTF-8.
jbyteArray bytes(JNIEnv* env, const void* data, size_t size) {
    auto n = static_cast<jsize>(size);
    auto result = env->NewByteArray(n);
    if (result && n) env->SetByteArrayRegion(result, 0, n, static_cast<const jbyte*>(data));
    return result;
}

void report(JNIEnv* env, jobjectArray messages, const std::string& text) {
    if (text.empty()) return;
    auto value = bytes(env, text.data(), std::min<size_t>(text.size(), 32768));
    if (value) env->SetObjectArrayElement(messages, 0, value);
}
} // namespace

extern "C" JNIEXPORT jbyteArray JNICALL
Java_dev_vklab_lab_NativeAssets_glsl(JNIEnv* env, jclass, jstring filename, jint stage,
                                    jbyteArray input, jobjectArray diagnostics) {
    // Filenames have already been checked to contain only ASCII identifier characters, '.' and '-'.
    const char* raw = env->GetStringUTFChars(filename, nullptr);
    if (!raw) return nullptr;
    char name[65]{};
    const jsize length = env->GetStringUTFLength(filename);
    if (length < static_cast<jsize>(sizeof name)) std::copy_n(raw, length, name);
    env->ReleaseStringUTFChars(filename, raw);
    if (!name[0] || stage < 0 || stage > 2) return nullptr;
    try {
        const jsize size = env->GetArrayLength(input);
        std::string source(size, '\0');
        if (size) env->GetByteArrayRegion(input, 0, size, reinterpret_cast<jbyte*>(source.data()));
        if (env->ExceptionCheck()) return nullptr;
        constexpr shaderc_shader_kind kinds[] = {
            shaderc_vertex_shader, shaderc_fragment_shader, shaderc_compute_shader
        };
        shaderc::Compiler compiler;
        shaderc::CompileOptions options;
        if (!compiler.IsValid()) {
            report(env, diagnostics, "shaderc initialization failed");
            return nullptr;
        }
        options.SetTargetEnvironment(shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_1);
        auto result = compiler.CompileGlslToSpv(source.data(), source.size(), kinds[stage], name, options);
        report(env, diagnostics, result.GetErrorMessage());
        if (env->ExceptionCheck() || result.GetCompilationStatus() != shaderc_compilation_status_success)
            return nullptr;
        return bytes(env, result.cbegin(), (result.cend() - result.cbegin()) * sizeof(uint32_t));
    } catch (const std::exception& error) {
        report(env, diagnostics, error.what());
        return nullptr;
    } catch (...) {
        report(env, diagnostics, "shaderc internal error");
        return nullptr;
    }
}
