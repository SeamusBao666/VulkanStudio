// Linked into the project, including its static libc++. Only intercept the
// Studio roots. Once open, reads, seeks, writes and mmap use the actual kernel FD.
#include <cerrno>
#include <climits>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <memory>
#include <mutex>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

namespace {
using Call = int64_t (*)(int, const char*, int, char*);
Call broker;
enum { OPEN=1, STAT, MKDIR, LIST, REMOVE };
bool managed(const char* path) {
    while (!strncmp(path, "./", 2)) path += 2;
    auto n = strcspn(path, "/");
    return (n == 5 && !memcmp(path, "input", n)) || (n == 6 && !memcmp(path, "output", n))
        || (n == 4 && !memcmp(path, "temp", n)) || (n == 6 && !memcmp(path, "picked", n));
}
int64_t call(int op, const char* path, int flags=0, char* page=nullptr) {
    int64_t value = broker ? broker(op, path, flags, page) : -ENODEV;
    if (value >= 0) return value;
    errno = int(-value);
    return -1;
}
int metadata(const char* path, struct stat* st) {
    int64_t size = call(STAT, path);
    if (size < 0) return -1;
    *st = {};
    bool dir = size == INT64_MAX;
    st->st_mode = (dir ? S_IFDIR | 0500 : S_IFREG | 0400);
    while (!strncmp(path, "./", 2)) path += 2;
    if (strncmp(path, "input", 5) && strncmp(path, "picked", 6)) st->st_mode |= 0200;
    st->st_size = dir ? 0 : size;
    st->st_nlink = 1;
    return 0;
}
// DIR is opaque. Never dereference an unknown pointer from libc or another DSO.
struct Listing {
    std::vector<dirent> entries;
    size_t index = 0;
    Listing* next = nullptr;
};
Listing* listings;
std::mutex lock;
}

extern "C" {
__attribute__((visibility("default"))) void studio_bind_files(Call fn) { broker = fn; }
// Starts and polls are short Binder calls. Never wait for Android UI in a Binder thread.
int studio_document(int op, const char* arg, int id, char* result) {
    if (op < 6 || op > 11 || (op == 11 && !result)) return -EINVAL;
    return broker ? static_cast<int>(broker(op, arg, id, result)) : -ENODEV;
}
int studio_permission(int capability, int request) {
    if (!broker) return ENODEV;
    int status = static_cast<int>(broker(12, request ? "request" : "check", capability, nullptr));
    return status < 0 ? -status : status;
}
int __real_open(const char*, int, ...);
FILE* __real_fopen(const char*, const char*);
int __real_stat(const char*, struct stat*);
int __real_lstat(const char*, struct stat*);
int __real_mkdir(const char*, mode_t);
int __real_remove(const char*);
DIR* __real_opendir(const char*);
dirent* __real_readdir(DIR*);
int __real_closedir(DIR*);

int __wrap_open(const char* path, int flags, ...) {
    if (managed(path)) return call(OPEN, path, flags);
    mode_t mode = 0;
    if ((flags & O_CREAT) || (flags & O_TMPFILE) == O_TMPFILE) {
        va_list args;
        va_start(args, flags);
        mode = va_arg(args, mode_t);
        va_end(args);
    }
    return __real_open(path, flags, mode);
}
FILE* __wrap_fopen(const char* path, const char* mode) {
    if (!managed(path)) return __real_fopen(path, mode);
    int flags;
    switch (*mode) {
        case 'r': flags = O_RDONLY; break;
        case 'w': flags = O_CREAT | O_TRUNC | O_WRONLY; break;
        case 'a': flags = O_CREAT | O_APPEND | O_WRONLY; break;
        default: errno = EINVAL; return nullptr;
    }
    if (strchr(mode, '+')) flags = (flags & ~O_ACCMODE) | O_RDWR;
    if (strchr(mode, 'x')) flags |= O_EXCL;
    int fd = call(OPEN, path, flags);
    if (fd < 0) return nullptr;
    FILE* stream = fdopen(fd, mode);
    if (!stream) close(fd);
    return stream;
}
int __wrap_stat(const char* path, struct stat* st) {
    return managed(path) ? metadata(path, st) : __real_stat(path, st);
}
int __wrap_lstat(const char* path, struct stat* st) {
    return managed(path) ? metadata(path, st) : __real_lstat(path, st);
}
int __wrap_mkdir(const char* path, mode_t mode) {
    return managed(path) ? call(MKDIR, path) : __real_mkdir(path, mode);
}
int __wrap_remove(const char* path) {
    return managed(path) ? call(REMOVE, path) : __real_remove(path);
}
DIR* __wrap_opendir(const char* path) {
    if (!managed(path)) return __real_opendir(path);
    auto dir = std::make_unique<Listing>();
    char page[128 * 257];
    for (;;) {
        int n = call(LIST, path, int(dir->entries.size()), page);
        if (n < 0) return nullptr;
        if (!n) break;
        for (int pos = 0; pos < n;) {
            auto& e = dir->entries.emplace_back();
            e.d_type = page[pos++] ? DT_DIR : DT_REG;
            e.d_ino = dir->entries.size();
            e.d_reclen = sizeof(e);
            auto len = strnlen(page + pos, n - pos);
            if (len >= sizeof(e.d_name) || pos + len >= size_t(n)) { errno = EIO; return nullptr; }
            memcpy(e.d_name, page + pos, len + 1);
            pos += len + 1;
        }
    }
    std::lock_guard<std::mutex> guard(lock);
    dir->next = listings;
    listings = dir.release();
    return reinterpret_cast<DIR*>(listings);
}
dirent* __wrap_readdir(DIR* stream) {
    std::lock_guard<std::mutex> guard(lock);
    for (auto p = listings; p; p = p->next)
        if (reinterpret_cast<DIR*>(p) == stream)
            return p->index == p->entries.size() ? nullptr : &p->entries[p->index++];
    return __real_readdir(stream);
}
int __wrap_closedir(DIR* stream) {
    std::lock_guard<std::mutex> guard(lock);
    for (auto p = &listings; *p; p = &(*p)->next) {
        if (reinterpret_cast<DIR*>(*p) == stream) {
            auto old = *p;
            *p = old->next;
            delete old;
            return 0;
        }
    }
    return __real_closedir(stream);
}
}
