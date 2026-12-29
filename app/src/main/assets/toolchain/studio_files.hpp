#pragma once
// VicoFun C++17 runtime files. Available inside all entry points and callbacks.
// input/ contains manually authorized raw copies, including the selected folder name.
// output/ is new and retained per run. temp/ and read-only picked/ last one run.
// AI-initiated runs have empty input/ and cannot launch document pickers.
// No content:// URIs or absolute Android paths. Only the user can export or share.
// Use std::filesystem::directory_iterator, create_directories, file_size, ifstream,
// ofstream or fopen(path.c_str(), "rb"). Large data: stream, check close, then report.
// These paths work in code linked by VicoFun, not in system or prebuilt shared libraries.
// For an SDK use file callbacks or pass an open fd. Close files before returning.
#include <cerrno>
#include <filesystem>
#include <fstream>
#include <fcntl.h>
#include <unistd.h>
#include <cstdint>
#include <string_view>
#include <stdexcept>
#include <vector>

namespace studio::files {
using path = std::filesystem::path;

inline path under(const char* root, const path& relative) {
    const auto& s = relative.native();
    if (relative.is_absolute() || s.find_first_of("\\:\0", 0, 3) != std::string::npos)
        throw std::invalid_argument("Expected a relative file path");
    for (const auto& part : relative)
        if (part == "..") throw std::invalid_argument("Parent traversal");
    return s.empty() ? path(root) : path(root) / relative;
}
inline path input(const path& relative = {})  { return under("input", relative); }
inline path output(const path& relative = {}) { return under("output", relative); }
inline path temp(const path& relative = {})   { return under("temp", relative); }

inline bool is_file_path(const path& file) {
    const auto& s = file.native();
    return s.find('\0') == std::string::npos &&
        (s.rfind("input/", 0) == 0 || s.rfind("picked/", 0) == 0 || s.rfind("output/", 0) == 0 || s.rfind("temp/", 0) == 0);
}

// Seekable regular fd for SDKs (e.g. AMediaMuxer_new). Returns -1 and sets errno
// on failure. Caller owns it: finish SDK use, then close(fd) before the run ends.
// Use pread/pwrite for ranges or lseek + read/write. Create parent directories first.
inline int open_fd(const path& file, int flags = O_RDONLY) {
    if (!is_file_path(file)) {
        errno = EINVAL;
        return -1;
    }
    return ::open(file.c_str(), flags | O_CLOEXEC, 0600);
}

// Small files. Errors throw. These helpers preserve bytes, including embedded zeros.
template<class Buffer> inline Buffer read(const path& file, size_t limit) {
    if (!is_file_path(file)) throw std::invalid_argument("Expected a VicoFun file");
    std::ifstream in;
    in.exceptions(std::ios::badbit | std::ios::failbit);
    in.open(file, std::ios::binary | std::ios::ate);
    const auto n = static_cast<std::streamoff>(in.tellg());
    if (n < 0 || static_cast<uint64_t>(n) > limit) throw std::length_error("Stream this file");
    Buffer data(static_cast<size_t>(n), 0);
    in.seekg(0);
    if (n) in.read(reinterpret_cast<char*>(data.data()), n);
    return data;
}
inline auto read_bytes(const path& file, size_t limit = 64u << 20) {
    return read<std::vector<uint8_t>>(file, limit);
}
inline auto read_text(const path& file, size_t limit = 64u << 20) {
    return read<std::string>(file, limit);
}
// Creates parents. Replaces the named file in this run, never a selected original.
inline void write_bytes(const path& file, const void* data, size_t size) {
    if (!is_file_path(file)) throw std::invalid_argument("Expected a VicoFun file");
    if ((size && !data) || size > INT64_MAX) throw std::invalid_argument("Invalid buffer");
    std::filesystem::create_directories(file.parent_path());
    std::ofstream out;
    out.exceptions(std::ios::badbit | std::ios::failbit);
    out.open(file, std::ios::binary | std::ios::trunc);
    if (size) out.write(static_cast<const char*>(data), size);
    out.close();
}
inline void write_text(const path& file, std::string_view text) {
    write_bytes(file, text.data(), text.size());
}

// Android system picker. Manual foreground runs only. A selection is a private,
// read-only copy under picked/ for this run, never an Android path or URI.
// Close the source under output/ before saving and do not change it until done.
// One outstanding request per run. poll() on a frame loop, wait() in main or a worker.
extern "C" int studio_document(int, const char*, int, char*);
struct document_result {
    path file; // pick_file: file; pick_files/pick_folder: directory. Empty after save.
    int error = 0; // errno: ECANCELED, EACCES (e.g. AI run), EBUSY, EEXIST, EIO, ...
    explicit operator bool() const { return error == 0; }
    bool cancelled() const { return error == ECANCELED; }
};

class document_request {
    int id = 0;
    document_result result{{}, EINVAL};
public:
    document_request() = default;
    document_request(int op, const std::string& argument) {
        if (argument.find(char(0)) != std::string::npos) return;
        int started = studio_document(op, argument.c_str(), 0, nullptr);
        if (started > 0) id = started;
        else result.error = -started;
    }
    bool poll() { // true on success, cancellation or failure; consume the result with wait()
        if (!id) return true;
        char name[512]; // picked/<ticket>/<one validated UTF-8 name>
        int n = studio_document(11, "", id, name);
        if (n == -EAGAIN) return false;
        id = 0;
        result.error = n < 0 ? -n : 0;
        if (n > 0) result.file = std::string(name, n);
        return true;
    }
    document_result wait() {
        while (!poll()) ::usleep(30000);
        return result;
    }
};
inline document_request request_file(const std::string& mime = "*/*") { return {6, mime}; }
inline document_request request_files(const std::string& mime = "*/*") { return {7, mime}; }
inline document_request request_folder() { return {8, ""}; }
inline document_request request_save(const path& source) { return {9, source.string()}; }
// Select a parent directory. A new subfolder named after source is created inside.
inline document_request request_save_folder(const path& source) { return {10, source.string()}; }
inline document_result pick_file(const std::string& mime = "*/*") { return request_file(mime).wait(); }
inline document_result pick_files(const std::string& mime = "*/*") { return request_files(mime).wait(); }
inline document_result pick_folder() { return request_folder().wait(); }
inline document_result save_file(const path& source) { return request_save(source).wait(); }
inline document_result save_folder(const path& source) { return request_save_folder(source).wait(); }
}
