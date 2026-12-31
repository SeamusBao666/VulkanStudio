// In-process llama.cpp transport for the local provider. No socket, tools or agent loop.
#include <jni.h>
#include <asm/hwcap.h>
#include <sys/auxv.h>
#include <sys/stat.h>
#include <atomic>
#include <chrono>
#include <functional>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <thread>
#include "common.h"
#include "log.h"
#include "server-context.h"
#include "sampling.h"

namespace {
using Clock = std::chrono::steady_clock;
struct Failure { std::string reason; };
struct Cancelled {};

void raise(JNIEnv * env, const char * type, const char * message) {
    if (!env->ExceptionCheck()) {
        if (auto cls = env->FindClass(type)) env->ThrowNew(cls, message);
    }
}

// Do not include upstream exception text: templates, file paths and prompts can be sensitive.
template<class T, class F>
T safely(JNIEnv * env, T fallback, F work) {
    try {
        return work();
    } catch (const Cancelled &) {
        raise(env, "java/util/concurrent/CancellationException", "Local generation cancelled");
    } catch (const Failure & error) {
        raise(env, "java/lang/IllegalStateException", error.reason.c_str());
    } catch (const std::bad_alloc &) {
        raise(env, "java/lang/IllegalStateException", "Insufficient memory for local inference");
    } catch (...) {
        raise(env, "java/lang/IllegalStateException", "Local model, chat template or request failed");
    }
    return fallback;
}

// JNI's modified UTF-8 corrupts non-BMP chat text. Use Android's standard UTF-8 encoder.
std::string utf8(JNIEnv * env, jstring input, jsize limit) {
    if (!input || env->GetStringLength(input) > limit) throw Failure{"Missing or oversized local input"};
    jclass cls = env->GetObjectClass(input);
    if (!cls) throw Failure{"Missing string class"};
    auto bytes = env->GetMethodID(cls, "getBytes", "(Ljava/lang/String;)[B");
    if (!bytes) throw Failure{"Missing string encoder"};
    auto name = env->NewStringUTF("UTF-8");
    if (!name) throw Failure{"Failed to allocate charset"};
    auto buf = static_cast<jbyteArray>(env->CallObjectMethod(input, bytes, name));
    if (env->ExceptionCheck() || !buf) throw Failure{"UTF-8 encoding failed"};
    auto size = env->GetArrayLength(buf);
    std::string result(size, '\0');
    env->GetByteArrayRegion(buf, 0, size, reinterpret_cast<jbyte *>(result.data()));
    if (env->ExceptionCheck()) throw Failure{"Failed to read local input"};
    return result;
}

void init_backend() {
    constexpr unsigned long needed = HWCAP_ASIMDDP | HWCAP_ASIMDHP | HWCAP_FPHP;
    if ((getauxval(AT_HWCAP) & needed) != needed || !(getauxval(AT_HWCAP2) & HWCAP2_I8MM)) {
        throw Failure{"This local build requires Arm dot product, FP16 and I8MM"};
    }
    static std::once_flag once;
    std::call_once(once, [] {
        common_log_set_verbosity_thold(-1);
        common_log_set_stdo(common_log_main(), false);
        common_init();
        llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
        llama_backend_init();
    });
}

common_params model_params(const std::string & path, int context, int threads) {
    struct stat st{};
    if (path.empty() || path.front() != '/' || path.find('\0') != std::string::npos ||
        stat(path.c_str(), &st) || !S_ISREG(st.st_mode) || st.st_size < 16) {
        throw Failure{"Local model file is unavailable"};
    }
    if ((context != 4096 && context != 8192) || threads < 1 || threads > 8) {
        throw Failure{"Invalid context size or thread count"};
    }
    common_params p;
    p.model.path = path;
    p.model_alias = {"local"};
    p.offline = true;
    p.no_mmproj = true;
    p.ui = false;
    p.fit_params = false;
    p.load_mode = LLAMA_LOAD_MODE_NONE; // buffered loading avoids a second mapping while repacking
    p.no_extra_bufts = false; // use upstream Q4_K repacking on this I8MM-capable PICO
    p.n_gpu_layers = 0;
    p.cpuparams.n_threads = p.cpuparams_batch.n_threads = threads;
    p.cpuparams.poll = p.cpuparams_batch.poll = 0;
    p.n_ctx = context;
    p.n_batch = 96;
    p.n_ubatch = 96;
    p.n_parallel = 1;
    p.ctx_shift = false;
    p.cache_prompt = true;
    p.cache_ram_mib = 0; // no second, cross-slot prompt cache
    p.cache_idle_slots = false;
    p.n_ctx_checkpoints = 1; // Qwen3.5's recurrent states are expensive
    p.enable_reasoning = 0;
    p.use_jinja = true;
    return p;
}

// VicoFun supplies chat messages and function declarations. Do not forward untrusted
// server extensions (filesystem, media, adapters, scripts, arbitrary templates, etc.).
json chat_request(const std::string & data) {
    const auto in = json::parse(data);
    if (!in.is_object() || in.value("stream", false) || in.value("n", 1) != 1 ||
        !in.contains("messages") || !in.at("messages").is_array() || in.at("messages").empty()) {
        throw Failure{"Expected one nonstreaming local chat request"};
    }
    for (const auto & message : in.at("messages")) {
        if (!message.is_object()) throw Failure{"Invalid chat message"};
        if (!message.contains("content")) continue;
        const auto & content = message.at("content");
        if (content.is_string() || content.is_null()) continue;
        if (!content.is_array()) throw Failure{"Only text is supported by this local build"};
        for (const auto & part : content) {
            if (!part.is_object() || part.value("type", "") != "text" ||
                !part.contains("text") || !part.at("text").is_string()) {
                throw Failure{"Only text is supported by this local build"};
            }
        }
    }
    json out = {
        {"stream", false}, {"cache_prompt", true}, {"parallel_tool_calls", false},
        {"chat_template_kwargs", {{"enable_thinking", false}}}
    };
    for (auto field : {"model", "messages", "tools", "tool_choice", "max_tokens", "max_completion_tokens",
                       "temperature", "top_p", "top_k", "min_p", "stop", "seed", "repeat_penalty",
                       "presence_penalty", "frequency_penalty", "response_format"}) {
        if (in.contains(field) && !in.at(field).is_null()) out[field] = in.at(field);
    }
    if (!out.contains("max_tokens") && !out.contains("max_completion_tokens")) out["max_tokens"] = 1024;
    return out;
}

// server-context 7b923e60 replaces the model-load callback, treats an aborted
// graph as a retry, and delays the non-streaming response until EOS. Interpose
// only at these boundaries in the static Android link, without forking upstream.
// Remove the wrappers once server-context exposes cancellation and token events.
struct Signals {
    std::atomic<bool> cancelled{false};
    std::atomic<int> phase{0}; // 1 = first real batch, 2 = first generated token accepted
};
thread_local Signals * current = nullptr;
struct BindSignals {
    explicit BindSignals(Signals & signals) { current = &signals; }
    ~BindSignals() { current = nullptr; }
};
struct LoadProgress {
    Signals * signals;
    llama_progress_callback callback;
    void * data;
    static bool report(float value, void * opaque) {
        auto & p = *static_cast<LoadProgress *>(opaque);
        return !p.signals->cancelled.load() && (!p.callback || p.callback(value, p.data));
    }
};
} // namespace

extern "C" {
decltype(llama_model_load_from_file) __real_llama_model_load_from_file;
llama_model * __wrap_llama_model_load_from_file(const char * path, llama_model_params params) {
    if (!current) return __real_llama_model_load_from_file(path, params);
    LoadProgress progress{current, params.progress_callback, params.progress_callback_user_data};
    params.progress_callback = LoadProgress::report;
    params.progress_callback_user_data = &progress;
    return __real_llama_model_load_from_file(path, params);
}

decltype(llama_process) __real_llama_process;
int32_t __wrap_llama_process(llama_context * ctx, llama_process_type type, llama_batch_ext * batch) {
    if (current && type == LLAMA_PROCESS_TYPE_DECODE && current->phase.load() == 0) {
        current->phase.store(1);
    }
    const auto rc = __real_llama_process(ctx, type, batch);
    // Upstream's non-retrying error path clears the slot. Cancel is terminal.
    return rc == 2 && current && current->cancelled.load() ? -3 : rc;
}

// Android Itanium ABI for common_sampler_accept(common_sampler*, llama_token, bool).
decltype(common_sampler_accept) real_accept asm("__real_" VICO_ACCEPT_SYMBOL);
decltype(common_sampler_accept) wrap_accept asm("__wrap_" VICO_ACCEPT_SYMBOL);
void wrap_accept(common_sampler * sampler, llama_token token, bool generated) {
    real_accept(sampler, token, generated);
    if (generated && current && current->phase.load() == 1) current->phase.store(2);
}
}

namespace {
struct Engine : Signals {
    jint turn = 0; // protected by gate
    common_params params;
    server_context context;
    server_routes routes;
    std::thread worker;
    bool first_request = true; // requests are serialized by the handle lease
    std::atomic<bool> failed{false};

    Engine(const std::string & path, int nctx, int nthreads)
        : params(model_params(path, nctx, nthreads)), routes(params, context) {}

    void load() {
        if (worker.joinable()) throw Failure{"Local model already loaded"};
        BindSignals bind(*this);
        const bool loaded = context.load_model(params);
        if (cancelled.load()) throw Cancelled{};
        if (!loaded) throw Failure{"Could not load the local GGUF or allocate context"};
        auto * ctx = context.get_llama_context();
        if (!ctx) throw Failure{"Local model has no inference context"};
        llama_set_abort_callback(ctx, [](void * self) {
            return static_cast<Engine *>(self)->cancelled.load();
        }, this);
        phase.store(0);
        routes.update_meta(context);
        worker = std::thread([this] {
            BindSignals bind(*this);
            try {
                context.start_loop();
            } catch (...) {
                failed.store(true);
                context.terminate();
            }
        });
    }

    ~Engine() {
        context.terminate();
        if (worker.joinable()) worker.join();
    }

    // Use the same Jinja and vocabulary as the completed request. This route only
    // renders and tokenizes text. It never enqueues another completion or touches KV.
    int rendered_tokens(const std::string & body, const std::function<bool()> & stop) {
        if (stop()) throw Cancelled{};
        server_http_req render{{}, {}, "/apply-template", "", body, {}, stop};
        auto rendered = routes.post_apply_template(render);
        if (!rendered || rendered->status != 200 || rendered->is_stream()) throw Failure{"Template unavailable"};
        const auto data = json::parse(rendered->data);
        if (!data.at("prompt").is_string() || stop()) throw Failure{"No rendered prompt"};
        const json input = {{"content", data.at("prompt")}, {"add_special", true}, {"parse_special", true}};
        server_http_req tokenize{{}, {}, "/tokenize", "", input.dump(), {}, stop};
        auto response = routes.post_tokenize(tokenize);
        if (!response || response->status != 200 || response->is_stream()) throw Failure{"Tokenizer unavailable"};
        const auto tokens = json::parse(response->data);
        if (!tokens.at("tokens").is_array() || tokens.at("tokens").empty()) throw Failure{"No tokens returned"};
        return static_cast<int>(tokens.at("tokens").size());
    }

    void measure_first(const server_http_req & request, json & result) noexcept {
        const auto start = Clock::now();
        try {
            const int total = rendered_tokens(request.body, request.should_stop);
            // Skip incomparable counts, for example if a different tokenizer policy was used.
            if (total == result.at("usage").at("prompt_tokens").get<int>()) {
                auto baseline = json::parse(request.body);
                baseline.erase("tools");
                baseline.erase("tool_choice");
                const int plain = rendered_tokens(baseline.dump(), request.should_stop);
                auto & timing = result.at("timings");
                timing["first_rendered_tokens"] = total;
                timing["first_tool_delta_tokens"] = total - plain;
            }
        } catch (...) {
            // Unsupported template shape or unavailable tokenizer. Preserve the real result.
        }
        try {
            result.at("timings")["first_measurement_ms"] =
                std::chrono::duration<double, std::milli>(Clock::now() - start).count();
        } catch (...) {
            // Even the measurement's own metadata is optional.
        }
    }

    std::string complete(const std::string & data) {
        const bool measure = first_request;
        first_request = false;
        auto start = Clock::now();
        if (failed.load()) throw Failure{"Local backend stopped, reopen model"};
        const std::function<bool()> stop = [this] { return cancelled.load() || failed.load(); };
        server_http_req req{{}, {}, "/v1/chat/completions", "", chat_request(data).dump(), {}, stop};
        if (cancelled.load()) throw Cancelled{};
        // This is the upstream in-process route. No server_http_context or socket is started.
        auto response = routes.post_chat_completions(req);
        if (failed.load()) throw Failure{"Local backend stopped, reopen model"};
        if (cancelled.load()) throw Cancelled{};
        if (!response || response->is_stream()) throw Failure{"Unexpected local completion response"};
        const auto elapsed = std::chrono::duration<double, std::milli>(Clock::now() - start).count();
        auto result = json::parse(response->data);
        if (response->status != 200 || result.contains("error")) {
            if (result.contains("error") && result.at("error").value("type", "") == "exceed_context_size_error") {
                const auto & error = result.at("error");
                throw Failure{"Local context size exceeded: " + std::to_string(error.value("n_prompt_tokens", 0)) +
                              " prompt tokens, context " + std::to_string(error.value("n_ctx", 0))};
            }
            throw Failure{"Upstream local chat completion rejected the request"};
        }
        auto & timing = result.at("timings");
        // In v1.2.0 slot.stats.update_prompt_last() is called after sampling the first token.
        timing["ttft_ms"] = timing.at("prompt_ms").get<double>();
        timing["elapsed_ms"] = elapsed;
        if (measure) measure_first(req, result);
        return result.dump();
    }
};

// A ticket guards against stale handles. JNI close is exclusive. Cancellation can run
// on a different thread while the model thread is in post_chat_completions.
std::mutex gate;
std::unique_ptr<Engine> engine;
jlong ticket = 0;
bool busy = false;

struct Request {
    explicit Request(jlong handle, jint turn = 0) {
        std::lock_guard<std::mutex> lock(gate);
        if (!engine || handle != ticket || busy) throw Failure{"Local model unavailable or busy"};
        // Cancellation is terminal for this handle, including before the first request.
        if (engine->cancelled.load()) throw Cancelled{};
        if (turn != 0 && (!engine->worker.joinable() || turn <= engine->turn)) {
            throw Failure{"Invalid local request sequence"};
        }
        engine->turn = turn;
        engine->phase.store(0);
        busy = true;
    }
    ~Request() {
        std::lock_guard<std::mutex> lock(gate);
        busy = false;
    }
};
} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_dev_vklab_lab_LocalLlama_nativeOpen(JNIEnv * env, jclass, jstring path, jint context, jint threads) {
    return safely<jlong>(env, 0, [&] {
        std::lock_guard<std::mutex> lock(gate);
        if (engine) throw Failure{"Close the previous local model before opening another"};
        init_backend();
        engine = std::make_unique<Engine>(utf8(env, path, 4096), context, threads);
        return ++ticket;
    });
}

extern "C" JNIEXPORT void JNICALL
Java_dev_vklab_lab_LocalLlama_nativeLoad(JNIEnv * env, jclass, jlong handle) {
    safely<int>(env, 0, [&] {
        Request request(handle);
        engine->load();
        return 0;
    });
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_vklab_lab_LocalLlama_nativePhase(JNIEnv * env, jclass, jlong handle, jint turn) {
    return safely<jint>(env, 0, [&] {
        std::lock_guard<std::mutex> lock(gate);
        if (!engine || handle != ticket || turn != engine->turn || turn <= 0) return 0;
        return engine->phase.load();
    });
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_vklab_lab_LocalLlama_nativeComplete(JNIEnv * env, jclass, jlong handle, jint turn, jstring input) {
    return safely<jstring>(env, nullptr, [&] {
        if (turn <= 0) throw Failure{"Invalid local request sequence"};
        Request request(handle, turn);
        auto result = engine->complete(utf8(env, input, 2 * 1024 * 1024));
        if (engine->cancelled.load()) throw Cancelled{};
        if (result.size() > 16 * 1024 * 1024) throw Failure{"Local completion is too large"};
        auto size = static_cast<jsize>(result.size());
        auto bytes = env->NewByteArray(size);
        if (!bytes) throw Failure{"Could not allocate local completion"};
        env->SetByteArrayRegion(bytes, 0, size, reinterpret_cast<const jbyte *>(result.data()));
        if (env->ExceptionCheck()) throw Failure{"Could not copy local completion"};
        auto cls = env->FindClass("java/lang/String");
        if (!cls) throw Failure{"Missing string class"};
        auto ctor = env->GetMethodID(cls, "<init>", "([BLjava/lang/String;)V");
        if (!ctor) throw Failure{"Missing string decoder"};
        auto encoding = env->NewStringUTF("UTF-8");
        if (!encoding) throw Failure{"Could not allocate charset"};
        return static_cast<jstring>(env->NewObject(cls, ctor, bytes, encoding));
    });
}

extern "C" JNIEXPORT void JNICALL
Java_dev_vklab_lab_LocalLlama_nativeCancel(JNIEnv * env, jclass, jlong handle) {
    safely<int>(env, 0, [&] {
        std::lock_guard<std::mutex> lock(gate);
        if (engine && handle == ticket) engine->cancelled.store(true);
        return 0;
    });
}

extern "C" JNIEXPORT void JNICALL
Java_dev_vklab_lab_LocalLlama_nativeClose(JNIEnv * env, jclass, jlong handle) {
    safely<int>(env, 0, [&] {
        std::lock_guard<std::mutex> lock(gate);
        if (!engine || handle != ticket) return 0;
        if (busy) throw Failure{"Wait for the current completion to finish before closing"};
        engine.reset();
        return 0;
    });
}
