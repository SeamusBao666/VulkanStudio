#pragma once
#include <sys/mman.h>
#include <sys/stat.h>
#include <cstdlib>
#include <cstdio>

// The one-shot runner supplies a read-only descriptor before global constructors run.
// Mapping the pack once keeps sizeof(asset), indexing and pointers valid for all TUs.
namespace studio_storage {
inline const unsigned char* map() {
    const char* value = std::getenv("VULKAN_STUDIO_ASSETS");
    int fd = value ? std::atoi(value) : -1;
    struct stat st{};
    if (fd >= 0 && fstat(fd, &st) == 0 && st.st_size == STUDIO_PACK_SIZE) {
        void* p = mmap(nullptr, st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
        if (p != MAP_FAILED) return static_cast<const unsigned char*>(p);
    }
    std::fputs("VicoFun: cannot map project assets\n", stderr);
    std::abort();
}
inline const unsigned char* base() {
    static const auto* data = map();
    return data;
}
template<size_t Offset, size_t Length>
inline auto& asset() {
    static_assert(Offset + Length <= STUDIO_PACK_SIZE);
    static_assert(Offset % 16 == 0);
    return *reinterpret_cast<const unsigned char (*)[Length]>(base() + Offset);
}
}
