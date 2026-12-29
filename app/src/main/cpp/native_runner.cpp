// One-shot host. The Java service verifies its dedicated process before loading this
// module. Program and optional resource pack arrive as read-only FDs over Binder.
#include <android/dlext.h>
#include <android/native_window_jni.h>
#include <dlfcn.h>
#include <elf.h>
#include <fcntl.h>
#include <jni.h>
#include <condition_variable>
#include "studio_vr.hpp"
#include "studio_spatial.hpp"
#include <sys/stat.h>
#include <sys/mman.h>
#include <sys/sendfile.h>
#include <cerrno>
#include <cstring>
#include <cstdlib>
#include <unistd.h>

#include <cstdint>
#include <atomic>
#include <cstdio>
#include <memory>
#include <mutex>

namespace {
// The graphics service owns the library. A visit never loads or unloads it.
// One broker per service process. Use real UTF-8 bytes, not JNI modified UTF-8.
JavaVM* fileVm = nullptr;
jobject fileService = nullptr;
jmethodID fileMethod = nullptr;
jmethodID windowMethod = nullptr;
int windowControl(int op, int value) {
    JNIEnv* env = nullptr;
    int status = fileVm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (status == JNI_EDETACHED) {
        if (fileVm->AttachCurrentThread(&env, nullptr) != JNI_OK) return 0;
    } else if (status != JNI_OK) return 0;
    int result = env->CallIntMethod(fileService, windowMethod, op, value);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        result = 0;
    }
    if (status == JNI_EDETACHED) fileVm->DetachCurrentThread();
    return result;
}
int64_t fileRequest(int op, const char* path, int flags, char* page) {
    size_t length = strnlen(path, 4096);
    if (length == 4096) return -ENAMETOOLONG;
    JNIEnv* env = nullptr;
    int state = fileVm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (state == JNI_EDETACHED) {
        if (fileVm->AttachCurrentThread(&env, nullptr) != JNI_OK) return -EIO;
    } else if (state != JNI_OK || env->ExceptionCheck()) return -EIO;
    auto bytes = env->NewByteArray(length);
    if (bytes) env->SetByteArrayRegion(bytes, 0, length, reinterpret_cast<const jbyte*>(path));
    constexpr int capacity = 128 * 257;
    auto out = page && bytes ? env->NewByteArray(capacity) : nullptr;
    int64_t result = -EIO;
    if (!env->ExceptionCheck()) {
        result = env->CallLongMethod(fileService, fileMethod, op, bytes, flags, out);
        if (!env->ExceptionCheck() && page && result > 0) {
            if (result <= capacity) env->GetByteArrayRegion(out, 0, result, reinterpret_cast<jbyte*>(page));
            else result = -EIO;
        }
    }
    if (env->ExceptionCheck()) { env->ExceptionClear(); result = -EIO; }
    env->DeleteLocalRef(bytes);
    env->DeleteLocalRef(out);
    if (state == JNI_EDETACHED) fileVm->DetachCurrentThread();
    return result;
}

std::atomic<void*> activeProject{nullptr};
std::atomic<bool> spatialStop{false};
// One graphics project per process. The weak reference lets late user threads
// drop requests after their service has been destroyed.
JavaVM* graphicsVm=nullptr;
jweak graphicsService=nullptr;
jmethodID requestVrMethod=nullptr;
std::atomic<int> vrWindowState{0};
int readVrWindow(){return vrWindowState.load();}
void requestVrWindow(bool open){
    JNIEnv* env=nullptr;
    jint state=graphicsVm->GetEnv(reinterpret_cast<void**>(&env),JNI_VERSION_1_6);
    if(state==JNI_EDETACHED){
        if(graphicsVm->AttachCurrentThread(&env,nullptr)!=JNI_OK)return;
    }else if(state!=JNI_OK || env->ExceptionCheck())return;
    if(auto service=env->NewLocalRef(graphicsService)){
        env->CallVoidMethod(service,requestVrMethod,open?JNI_TRUE:JNI_FALSE);
        env->DeleteLocalRef(service);
    }
    if(state==JNI_EDETACHED)graphicsVm->DetachCurrentThread();
}
std::mutex vrMutex;
std::condition_variable vrChanged;
unsigned exitXr=0;
jobject currentActivity=nullptr;
jobject readActivity(JNIEnv* env) {
    std::lock_guard<std::mutex> lock(vrMutex);
    return currentActivity ? env->NewLocalRef(currentActivity) : nullptr;
}
void requestExit() {
    {
        std::lock_guard<std::mutex> lock(vrMutex);
        __atomic_store_n(&exitXr,1U,__ATOMIC_RELEASE);
    }
    vrChanged.notify_all();
}
bool stopXr() { return __atomic_load_n(&exitXr,__ATOMIC_ACQUIRE)!=0; }
std::atomic<uint64_t> pointerState{0};
std::atomic<uint64_t> windowSize{0};
uint64_t readWindow() { return windowSize.load(std::memory_order_acquire); }
std::atomic<unsigned> presentations{0};
void presented() { presentations.fetch_add(1, std::memory_order_relaxed); }
std::atomic<unsigned> vrPresentations{0};
void vrPresented() { vrPresentations.fetch_add(1, std::memory_order_relaxed); }

// Host and project exchange fixed-width values, never C++ objects across their ABI boundary.
std::mutex pointsLock;
uint64_t points[32]{};
// Includes released contacts until the consumer has seen their final edge.
std::atomic<uint32_t> pointMask{0};
int primaryId = -1;
constexpr uint64_t heldBit = 1ULL << 37, edges = 14ULL << 37;
// Published under pointsLock so an input reset and a new coordinate space
// are observed together. The legacy size-only getter remains lock-free.
constexpr int viewportWords = 23;
int32_t viewport[viewportWords]{};
void readViewport(int32_t* out, int capacity) {
    if (capacity < viewportWords) return;
    std::lock_guard<std::mutex> lock(pointsLock);
    memcpy(out, viewport, sizeof(viewport));
}

// Bounded even for programs that never read input. No allocation in the poll path.
// See TouchPacket.events() and studio_input.hpp for the fixed-width wire format.
constexpr int eventHeader = 14, pointWords = 12, eventWords = eventHeader + 32 * pointWords;
constexpr int queueLimit = 256;
int32_t events[queueLimit][eventWords];
int head = 0, pendingEvents = 0;
bool discardGesture = false;
void cancelEvents() {
    head = 0;
    pendingEvents = 1;
    memset(events[0], 0, eventHeader * sizeof(int32_t));
    events[0][0] = 3; // ACTION_CANCEL with zero contacts denotes host reset or overflow
    events[0][10] = viewport[viewportWords - 1];
    discardGesture = true;
}
int pollMotion(int32_t* out, int capacity) {
    if (capacity < eventWords) return 0;
    std::lock_guard<std::mutex> lock(pointsLock);
    if (!pendingEvents) return 0;
    auto event = events[head];
    memcpy(out, event, (eventHeader + pointWords * event[2]) * sizeof(int32_t));
    head = (head + 1) % queueLimit;
    --pendingEvents;
    return 1;
}
void enqueueMotion(JNIEnv* env, jintArray batch, bool touch) {
    int length = env->GetArrayLength(batch);
    if (!length) { cancelEvents(); return; }
    for (int offset = 0; offset + eventHeader <= length;) {
        if (pendingEvents == queueLimit) cancelEvents();
        int32_t* event = events[(head + pendingEvents) % queueLimit];
        env->GetIntArrayRegion(batch, offset, eventHeader, event);
        if (event[2] < 1 || event[2] > 32) return;
        int words = event[2] * pointWords;
        offset += eventHeader;
        if (offset + words > length) return;
        if (touch && event[0] == 0) discardGesture = false;
        if (!touch || !discardGesture) {
            env->GetIntArrayRegion(batch, offset, words, event + eventHeader);
            ++pendingEvents;
        }
        offset += words;
    }
}
void clearSnapshot() {
    primaryId = -1;
    memset(points, 0, sizeof(points));
    pointMask.store(0, std::memory_order_relaxed);
    pointerState.store(0, std::memory_order_relaxed);
}
void resetInputLocked() {
    if (pendingEvents || pointMask.load(std::memory_order_relaxed)) cancelEvents();
    clearSnapshot();
}
void clearPoints() {
    std::lock_guard<std::mutex> lock(pointsLock);
    resetInputLocked();
}
int readPoints(uint64_t* out, int limit) {
    if (!pointMask.load(std::memory_order_relaxed)) return 0;
    std::lock_guard<std::mutex> lock(pointsLock);
    int count = 0;
    uint32_t pending = pointMask.load(std::memory_order_relaxed);
    for (uint32_t bits = pending; bits && count < limit; bits &= bits-1) {
        unsigned id = __builtin_ctz(bits);
        auto& point = points[id];
        out[count++] = point;
        point = (point & heldBit) ? point & ~edges : 0;
        if (!point) pending &= ~(1U << id);
    }
    pointMask.store(pending, std::memory_order_relaxed);
    return count;
}
std::atomic<unsigned> targetFps{60};
unsigned readFps() { return targetFps.load(std::memory_order_relaxed); }
std::atomic<unsigned> resumes{0};
unsigned readResumes() { return resumes.load(std::memory_order_relaxed); }
// vrMutex serializes binding, pause/resume and XR exit. Before dlopen finishes
// even a console run can receive PAUSE. Transfer that request at binding time.
unsigned initialPause = 0;
unsigned* pauseState = &initialPause;
thread_local bool visitWorker = false;
// One project per process. Publish immutable JNI globals before ready(), never
// a JNIEnv from another thread. Keep them alive for the VR worker and any
// attached project threads until the single-use service process exits.
JavaVM* spatialVm = nullptr;
jobject spatialApplication = nullptr;
jclass spatialClass = nullptr;
jmethodID spatialPoll = nullptr;
bool stopSpatial() { return spatialStop.load() || (visitWorker && stopXr()); }
JNIEnv* spatialEnv() {
    JNIEnv* env = nullptr;
    if (!spatialVm || spatialVm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK)
        return nullptr;
    return env;
}
jobject pollSpatialActivity() {
    auto env = spatialEnv();
    return env ? env->CallStaticObjectMethod(spatialClass, spatialPoll) : nullptr;
}
const StudioSpatialContext* readSpatial() {
    auto env = spatialEnv();
    if (!env) return nullptr;
    thread_local StudioSpatialContext host;
    host = {spatialVm, env, spatialApplication, spatialClass, pollSpatialActivity, stopSpatial};
    return &host;
}
void parkProjectThread() {
    std::unique_lock<std::mutex> lock(vrMutex);
    while (__atomic_load_n(pauseState, __ATOMIC_RELAXED) != 0 && !(visitWorker && stopXr())) {
        // A quick resume/pause may arrive before this thread reacquires the lock.
        // Acknowledge the new request too. 0 running, 1 requested, 2 parked.
        __atomic_store_n(pauseState, 2U, __ATOMIC_RELEASE);
        vrChanged.wait(lock);
    }
}
// Keep a tap observable even when both Android events arrive between two frames.
constexpr uint64_t unreadDown = uint64_t(1) << 33;
constexpr uint64_t pressed = uint64_t(1) << 32;
uint64_t readTouch() {
    uint64_t bits = pointerState.load(std::memory_order_relaxed);
    if (bits & unreadDown) bits = pointerState.fetch_and(~unreadDown, std::memory_order_relaxed);
    return (bits & ~unreadDown) | ((bits & unreadDown) ? pressed : 0);
}
#if defined(__aarch64__)
constexpr uint16_t machine = EM_AARCH64;
#elif defined(__x86_64__)
constexpr uint16_t machine = EM_X86_64;
#else
#error Native runner supports arm64-v8a and x86_64.
#endif

// Reject incompatible input before the platform linker runs library constructors.
// The linker remains responsible for the detailed ELF and dependency checks.
constexpr int seals = F_SEAL_WRITE | F_SEAL_GROW | F_SEAL_SHRINK | F_SEAL_SEAL;

struct Program {
    int fd = -1;
    ~Program() { if (fd >= 0) close(fd); }

    // The isolated UID can read a Binder FD but cannot map app-data code.
    // Give the system linker a private immutable snapshot, never a writable mapping.
    const char* snapshot(int input) {
        int flags = fcntl(input, F_GETFL);
        struct stat st{};
        if (flags < 0 || (flags & O_ACCMODE) != O_RDONLY || fstat(input, &st) ||
            !S_ISREG(st.st_mode) || st.st_size < static_cast<off_t>(sizeof(Elf64_Ehdr)) ||
            st.st_size > 128 * 1024 * 1024) return "Expected a bounded read-only ELF";
        fd = memfd_create("studio-program", MFD_CLOEXEC | MFD_ALLOW_SEALING);
        if (fd < 0) return strerror(errno);
        off_t offset = 0;
        while (offset < st.st_size) {
            ssize_t n = TEMP_FAILURE_RETRY(sendfile(fd, input, &offset, st.st_size - offset));
            if (n < 0) return strerror(errno);
            if (!n) return "Incomplete ELF";
        }
        if (fcntl(fd, F_ADD_SEALS, seals) < 0 || lseek(fd, 0, SEEK_SET) != 0)
            return strerror(errno);
        return nullptr;
    }
};

const char* validate(int fd) {
    int mask = fcntl(fd, F_GET_SEALS);
    struct stat info{};
    if (mask < 0 || (mask & seals) != seals || fstat(fd, &info) || !S_ISREG(info.st_mode))
        return "Expected a sealed read-only snapshot";
    if (info.st_size < static_cast<off_t>(sizeof(Elf64_Ehdr)) || info.st_size > 128 * 1024 * 1024)
        return "Invalid ELF file size";
    const auto size = static_cast<uint64_t>(info.st_size);
    Elf64_Ehdr h{};
    if (pread(fd, &h, sizeof h, 0) != sizeof h || h.e_ident[EI_MAG0] != ELFMAG0 ||
        h.e_ident[EI_MAG1] != ELFMAG1 || h.e_ident[EI_MAG2] != ELFMAG2 ||
        h.e_ident[EI_MAG3] != ELFMAG3 || h.e_ident[EI_CLASS] != ELFCLASS64 ||
        h.e_ident[EI_DATA] != ELFDATA2LSB || h.e_ident[EI_VERSION] != EV_CURRENT ||
        h.e_type != ET_DYN || h.e_machine != machine || h.e_version != EV_CURRENT)
        return "Expected an ELF64 shared library matching the device ABI";
    if (h.e_ehsize != sizeof h || !h.e_phnum || h.e_phnum > 256 ||
        h.e_phentsize != sizeof(Elf64_Phdr) || h.e_phoff > size ||
        h.e_phnum * sizeof(Elf64_Phdr) > size - h.e_phoff)
        return "Invalid ELF program header table";
    bool executable = false, dynamic = false;
    for (uint16_t i = 0; i < h.e_phnum; i++) {
        Elf64_Phdr p{};
        if (pread(fd, &p, sizeof p, static_cast<off_t>(h.e_phoff + i * sizeof p)) != sizeof p)
            return "Unreadable ELF program header";
        if (p.p_type == PT_INTERP) return "Build a shared library with -fPIC -shared";
        if (p.p_type == PT_DYNAMIC) dynamic = true;
        if (p.p_type != PT_LOAD) continue;
        if (p.p_offset > size || p.p_filesz > size - p.p_offset || p.p_filesz > p.p_memsz)
            return "Invalid ELF segment range";
        if ((p.p_flags & PF_X) && (p.p_flags & PF_W)) return "Writable executable segment rejected";
        if (p.p_flags & PF_X) executable = true;
    }
    return executable && dynamic ? nullptr : "Missing executable or dynamic ELF segment";
}

// Redirect before dlopen so global constructors can print diagnostics too.
struct Capture {
    int out = -1, err = -1;
    bool start(int stdoutPipe, int stderrPipe) {
        out = fcntl(STDOUT_FILENO, F_DUPFD_CLOEXEC, 3);
        err = fcntl(STDERR_FILENO, F_DUPFD_CLOEXEC, 3);
        if (out < 0 || err < 0 || dup2(stdoutPipe, STDOUT_FILENO) < 0 ||
            dup2(stderrPipe, STDERR_FILENO) < 0) return false;
        setvbuf(stdout, nullptr, _IONBF, 0);
        setvbuf(stderr, nullptr, _IONBF, 0);
        return true;
    }
    ~Capture() {
        fflush(stdout);
        fflush(stderr);
        if (out >= 0) { dup2(out, STDOUT_FILENO); close(out); }
        if (err >= 0) { dup2(err, STDERR_FILENO); close(err); }
    }
};

jint fail(JNIEnv* env, const char* reason) {
    // The linker can include bytes from an ELF string table in its diagnostics.
    // Limit untrusted text and pass valid modified UTF-8 to ThrowNew.
    char text[768]{};
    if (!reason) reason = "Unknown native loader error";
    for (size_t i = 0; i + 1 < sizeof text && reason[i]; ++i) {
        unsigned char ch = reason[i];
        text[i] = ch >= 32 && ch < 127 ? static_cast<char>(ch) : '?';
    }
    jclass type = env->FindClass("java/lang/IllegalArgumentException");
    if (type) env->ThrowNew(type, text);
    return 126;
}
} // namespace

extern "C" JNIEXPORT void JNICALL
Java_dev_vklab_lab_NativeRunService_stopSpatial(JNIEnv*, jclass) {
    spatialStop.store(true);
}
extern "C" JNIEXPORT void JNICALL
Java_dev_vklab_lab_NativeRunService_setTargetFps(JNIEnv*, jclass, jint fps) {
    targetFps.store(fps > 0 ? static_cast<unsigned>(fps) : 60U, std::memory_order_relaxed);
}
extern "C" JNIEXPORT void JNICALL
Java_dev_vklab_lab_NativeRunService_requestPause(JNIEnv*, jclass, jboolean pause) {
    clearPoints();
    {
        std::lock_guard<std::mutex> lock(vrMutex);
        if (!pause && __atomic_load_n(pauseState, __ATOMIC_RELAXED) != 0)
            resumes.fetch_add(1, std::memory_order_relaxed);
        __atomic_store_n(pauseState, pause ? 1U : 0U, __ATOMIC_RELEASE);
    }
    if (!pause) vrChanged.notify_all();
}
extern "C" JNIEXPORT jboolean JNICALL
Java_dev_vklab_lab_NativeRunService_reachedPause(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(vrMutex);
    return __atomic_load_n(pauseState, __ATOMIC_RELAXED) == 2U;
}
extern "C" JNIEXPORT void JNICALL
Java_dev_vklab_lab_NativeRunService_resizeWindow(JNIEnv* env, jclass, jintArray packet, jboolean reset) {
    if (!packet || env->GetArrayLength(packet) != viewportWords) return;
    std::lock_guard<std::mutex> lock(pointsLock);
    env->GetIntArrayRegion(packet, 0, viewportWords, viewport);
    if (reset) resetInputLocked();
    windowSize.store((uint64_t(viewport[0]) << 32) | uint32_t(viewport[1]), std::memory_order_release);
}
extern "C" JNIEXPORT jlong JNICALL
Java_dev_vklab_lab_NativeRunService_frameCounts(JNIEnv*, jclass) {
    // Read both counters at the same sampling interval, outside the render loops.
    uint64_t vr = vrPresentations.load(std::memory_order_relaxed);
    return jlong((vr << 32) | presentations.load(std::memory_order_relaxed));
}
extern "C" JNIEXPORT void JNICALL
Java_dev_vklab_lab_NativeRunService_touch(JNIEnv* env, jclass, jlongArray packet, jintArray batch) {
    std::lock_guard<std::mutex> lock(pointsLock);
    if (batch) enqueueMotion(env, batch, packet != nullptr);
    if (!packet) return; // hover, scroll and button events do not modify touch state
    int count = env->GetArrayLength(packet);
    if (count <= 0 || count > 32) { clearSnapshot(); return; }
    jlong values[32];
    env->GetLongArrayRegion(packet, 0, count, values);
    if (env->ExceptionCheck()) return;
    // Old single-touch programs track just the first finger until it lifts. Never
    // promote another finger in the same gesture (that would jump across the screen).
    if (count == 1 && (values[0] & (1ULL << 38))) primaryId = (values[0] >> 32) & 31;
    uint64_t primary = 0;
    bool down = false;
    uint32_t present = 0;
    for (int i = 0; i < count; ++i) {
        uint64_t bits = uint64_t(values[i]);
        unsigned id = (bits >> 32) & 31;
        present |= 1U << id;
        points[id] = bits | (points[id] & edges);
        if (int(id) == primaryId) { primary = bits; down = (bits & heldBit) != 0; }
    }
    for (uint32_t bits = pointMask.load(std::memory_order_relaxed) & ~present; bits; bits &= bits-1) {
        unsigned id = __builtin_ctz(bits);
        if (points[id] & heldBit) points[id] = 0;
        else present |= 1U << id;
    }
    pointMask.store(present, std::memory_order_relaxed);
    // Preserve the single-contact interface for existing projects.
    if (primaryId < 0) return;
    if (!down) primaryId = -1;
    uint64_t point = primary & 0xffffffffULL;
    if (down) pointerState.store(point | pressed | unreadDown, std::memory_order_relaxed);
    else {
        uint64_t old = pointerState.load(std::memory_order_relaxed);
        while (!pointerState.compare_exchange_weak(old, point | (old & unreadDown), std::memory_order_relaxed)) {}
    }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_vklab_lab_XrRunActivity_prepareVisit(JNIEnv*, jclass) {
    __atomic_store_n(&exitXr,0U,__ATOMIC_RELEASE);
    clearPoints();
}
extern "C" JNIEXPORT void JNICALL
Java_dev_vklab_lab_NativeRunService_setVrWindowState(JNIEnv*,jclass,jint state){
    if (state != 2) vrPresentations.store(0, std::memory_order_relaxed);
    vrWindowState.store(state);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_vklab_lab_XrRunActivity_requestExit(JNIEnv*, jclass) {
    requestExit();
}

extern "C" JNIEXPORT void JNICALL
Java_dev_vklab_lab_XrRunActivity_visit(JNIEnv* env, jobject activity) {
    void* handle = activeProject.load(std::memory_order_acquire);
    if (!handle) return;
    using Event = void (*)(const StudioVrContext*);
    auto enter = reinterpret_cast<Event>(dlsym(handle, "studio_vr_enter"));
    auto exit = reinterpret_cast<Event>(dlsym(handle, "studio_vr_exit"));
    if (!enter && !exit) enter = reinterpret_cast<Event>(dlsym(handle, "studio_legacy_enter"));
    StudioVrContext ctx{nullptr, nullptr, stopXr, requestExit, env};
    if (env->GetJavaVM(&ctx.vm) != JNI_OK) { fail(env, "Missing JavaVM"); return; }
    ctx.activity = env->NewGlobalRef(activity);
    if (!ctx.activity) return;
    visitWorker=true;
    {
        std::lock_guard<std::mutex> lock(vrMutex);
        currentActivity=ctx.activity;
    }
    bool error = false;
    try {
        if (enter) enter(&ctx);
        if (!env->ExceptionCheck()) {
            std::unique_lock<std::mutex> lock(vrMutex);
            vrChanged.wait(lock, stopXr);
        }
    } catch (...) { error = true; }
    requestExit();
    try {
        if (exit && !env->ExceptionCheck()) exit(&ctx);
    } catch (...) { error = true; }
    {
        std::lock_guard<std::mutex> lock(vrMutex);
        currentActivity=nullptr;
    }
    visitWorker=false;
    env->DeleteGlobalRef(ctx.activity);
    if (error && !env->ExceptionCheck()) fail(env, "Unhandled C++ exception in VR callback");
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_vklab_lab_NativeRunService_runLibrary(JNIEnv* env, jobject service, jint fd, jintArray libraries, jint assets, jobject surface,
                                               jint outPipe, jint errPipe, jbyteArray input, jboolean eventsOnly,
                                               jclass spatialActivity) {
    // The service is single use. Provide EOF immediately after the supplied input.
    Program data;
    data.fd = memfd_create("studio-stdin", MFD_CLOEXEC);
    if (data.fd < 0) return fail(env, "Cannot prepare stdin");
    if (input && env->GetArrayLength(input)) {
        jsize n = env->GetArrayLength(input);
        if (n > 16384) return fail(env, "Input too large");
        jbyte bytes[16384];
        env->GetByteArrayRegion(input, 0, n, bytes);
        if (env->ExceptionCheck()) return 126;
        if (TEMP_FAILURE_RETRY(write(data.fd, bytes, n)) != n || lseek(data.fd, 0, SEEK_SET))
            return fail(env, "Cannot write stdin");
    }
    if (dup2(data.fd, STDIN_FILENO) < 0) return fail(env, "Cannot redirect stdin");
    clearerr(stdin);
    Program program;
    if (const char* issue = program.snapshot(fd)) return fail(env, issue);
    if (const char* issue = validate(program.fd)) return fail(env, issue);
    if (assets >= 0) {
        char value[24];
        snprintf(value, sizeof(value), "%d", assets);
        if ((fcntl(assets, F_GETFL) & O_ACCMODE) != O_RDONLY ||
            setenv("VULKAN_STUDIO_ASSETS", value, 1) != 0) return fail(env, "Invalid asset descriptor");
    }
    using Window = std::unique_ptr<ANativeWindow, decltype(&ANativeWindow_release)>;
    Window window(surface ? ANativeWindow_fromSurface(env, surface) : nullptr, ANativeWindow_release);
    if (env->ExceptionCheck()) return 126;
    if (surface && !window) return fail(env, "Cannot acquire native window");
    Capture capture;
    if (!capture.start(outPipe, errPipe)) return fail(env, "Cannot capture stdout/stderr");
    android_dlextinfo info{};
    info.flags = ANDROID_DLEXT_USE_LIBRARY_FD;
    info.library_fd = program.fd;
    try {
        // Dependencies arrive in topological order. Bionic matches their DT_SONAME
        // when the program loads. No search path, shell or editor-process dlopen.
        const jsize count = libraries ? env->GetArrayLength(libraries) : 0;
        if (count > 32) return fail(env, "Too many shared libraries");
        for (jsize i = 0; i < count; ++i) {
            jint source;
            env->GetIntArrayRegion(libraries, i, 1, &source);
            if (env->ExceptionCheck()) return 126;
            Program module;
            if (const char* issue = module.snapshot(source)) return fail(env, issue);
            if (const char* issue = validate(module.fd)) return fail(env, issue);
            android_dlextinfo dep{};
            dep.flags = ANDROID_DLEXT_USE_LIBRARY_FD;
            dep.library_fd = module.fd;
            char name[48];
            snprintf(name, sizeof name, "libstudio_dependency_%d.so", i);
            if (!android_dlopen_ext(name, RTLD_NOW | RTLD_LOCAL, &dep)) return fail(env, dlerror());
        }
        // The name identifies this module. No path is supplied by the user.
        void* handle = android_dlopen_ext("libstudio_user.so", RTLD_NOW | RTLD_LOCAL, &info);
        if (!handle) return fail(env, dlerror());
        // Keep the mapping until process death. A returned entry may leave worker
        // threads or TLS destructors, making dlclose unsafe in a one-shot process.
        using BindFiles = void (*)(decltype(&fileRequest));
        auto bindFiles = reinterpret_cast<BindFiles>(dlsym(handle, "studio_bind_files"));
        if (!bindFiles || env->GetJavaVM(&fileVm) != JNI_OK) return fail(env, "Missing file bridge");
        fileMethod = env->GetMethodID(env->GetObjectClass(service), "fileRequest", "(I[BI[B)J");
        if (!fileMethod || !(fileService = env->NewGlobalRef(service))) return 126;
        bindFiles(fileRequest);
        using BindLifecycle = unsigned* (*)(void (*)());
        auto lifecycle = reinterpret_cast<BindLifecycle>(dlsym(handle, "studio_bind_lifecycle"));
        if (!lifecycle) return fail(env, "Missing VicoFun lifecycle");
        unsigned* gate = lifecycle(parkProjectThread);
        if (!gate) return fail(env, "Missing VicoFun pause gate");
        {
            std::lock_guard<std::mutex> lock(vrMutex);
            pauseState = gate;
            __atomic_store_n(pauseState, initialPause, __ATOMIC_RELEASE);
        }
        auto ready = [&] {
            auto bindVr=reinterpret_cast<decltype(&studio_bind_vr)>(dlsym(handle,"studio_bind_vr"));
            if(bindVr){
                JavaVM* vm=nullptr;
                if(env->GetJavaVM(&vm)!=JNI_OK){ fail(env,"Missing JavaVM");return false; }
                bindVr(vm,readActivity);
                // The optional reporting hook keeps the original VR context ABI unchanged.
                auto bindFrames=reinterpret_cast<decltype(&studio_bind_vr_frames)>(dlsym(handle,"studio_bind_vr_frames"));
                if(bindFrames)bindFrames(vrPresented);
            }
            auto bindWindow=reinterpret_cast<decltype(&studio_bind_vr_window)>(dlsym(handle,"studio_bind_vr_window"));
            if(bindWindow){
                if(env->GetJavaVM(&graphicsVm)!=JNI_OK){fail(env,"Missing JavaVM");return false;}
                requestVrMethod=env->GetMethodID(env->GetObjectClass(service),"requestVrWindow","(Z)V");
                if(!requestVrMethod)return false;
                graphicsService=env->NewWeakGlobalRef(service);
                if(!graphicsService)return false;
                bindWindow(readVrWindow,requestVrWindow);
            }
            auto method = env->GetMethodID(env->GetObjectClass(service), "graphicsReady", "()V");
            if (!method) return false;
            activeProject.store(handle, std::memory_order_release);
            env->CallVoidMethod(service, method);
            return !env->ExceptionCheck();
        };
        if (spatialActivity) {
            spatialPoll = env->GetStaticMethodID(spatialActivity, "pollActivity", "()Ldev/vklab/lab/SpatialContainerActivity;");
            if (!spatialPoll) return 126;
            auto getApp = env->GetMethodID(env->GetObjectClass(service), "getApplication", "()Landroid/app/Application;");
            if (!getApp) return 126;
            auto app = env->CallObjectMethod(service, getApp);
            if (env->ExceptionCheck() || !app) return 126;
            if (env->GetJavaVM(&spatialVm) != JNI_OK) return fail(env, "Missing JavaVM");
            spatialClass = static_cast<jclass>(env->NewGlobalRef(spatialActivity));
            if (!spatialClass) return 126;
            spatialApplication = env->NewGlobalRef(app);
            if (!spatialApplication) return 126;
            auto reader = static_cast<StudioSpatialReader*>(dlsym(handle, "studio_spatial_reader"));
            if (reader) *reader = readSpatial;
        }
        if (eventsOnly) return ready() ? 0 : 126;
        using Render = int (*)(ANativeWindow*);
        using Console = int (*)();
        auto render = reinterpret_cast<Render>(dlsym(handle, "studio_main"));
        if (window) {
            if (!render) return fail(env, "Missing exported studio_main(ANativeWindow*)");
            using BindInput = void (*)(uint64_t (*)());
            auto bind = reinterpret_cast<BindInput>(dlsym(handle, "studio_bind_input"));
            if (bind) bind(readTouch);
            using BindRate = void (*)(unsigned (*)());
            auto bindRate = reinterpret_cast<BindRate>(dlsym(handle, "studio_bind_rate"));
            if (bindRate) bindRate(readFps);
            auto bindResumes = reinterpret_cast<BindRate>(dlsym(handle, "studio_bind_resumes"));
            if (bindResumes) bindResumes(readResumes);
            using BindWindow = void (*)(uint64_t (*)(), int (*)(uint64_t*, int), void (*)());
            auto bindWindow = reinterpret_cast<BindWindow>(dlsym(handle, "studio_bind_window"));
            if (bindWindow) bindWindow(readWindow, readPoints, presented);
            using BindMotion = void (*)(void (*)(int32_t*, int), int (*)(int32_t*, int));
            auto bindMotion = reinterpret_cast<BindMotion>(dlsym(handle, "studio_bind_motion"));
            if (bindMotion) bindMotion(readViewport, pollMotion);
            using BindControls = void (*)(decltype(&windowControl));
            auto controls = reinterpret_cast<BindControls>(dlsym(handle, "studio_bind_window_controls"));
            if (controls) {
                windowMethod = env->GetMethodID(env->GetObjectClass(service), "windowControl", "(II)I");
                if (!windowMethod) return 126;
                controls(windowControl);
            }
            if (!ready()) return 126;
            return render(window.get());
        }
        auto console = reinterpret_cast<Console>(dlsym(handle, "main"));
        if (console) {
            if (spatialActivity && !ready()) return 126;
            return console();
        }
        if (spatialActivity) {
            auto entry = reinterpret_cast<decltype(&studio_spatial_main)>(dlsym(handle,"studio_spatial_main"));
            if (!entry) return fail(env, "Missing exported studio_spatial_main");
            auto host = readSpatial();
            return host && ready() ? entry(host) : 126;
        }
        if (render) return fail(env, "studio_main requires a Surface");
        return fail(env, "Missing exported studio_main(ANativeWindow*) or main()");
    } catch (...) {
        return fail(env, "Unhandled C++ exception");
    }
}
