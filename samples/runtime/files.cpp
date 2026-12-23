#include <studio_files.hpp>
#include <cstdio>
#include <thread>

namespace files = studio::files;
namespace fs = std::filesystem;
#define CHECK(p) do { if (!(p)) { std::perror(#p); return __LINE__; } } while(0)
int main() {
    CHECK(!std::fopen("input/blocked", "wb"));
    CHECK(!std::fopen("output/../escape", "wb"));
    CHECK(!std::fopen("temp/../../escape", "wb"));
    CHECK(!std::fopen("input/missing", "rb"));
    CHECK(!std::fopen("output/absent/child", "wb"));
    CHECK(files::open_fd("/etc/passwd") == -1);
    CHECK(files::open_fd("content://provider/doc") == -1);
    CHECK(files::open_fd("output/../escape", O_CREAT|O_RDWR) == -1);
    files::write_text(files::temp("work.txt"), "temp");
    CHECK(files::read_text(files::temp("work.txt"))=="temp");
    CHECK(fs::remove(files::temp("work.txt")));
    CHECK(fs::create_directories(files::output("目录/empty")));
    auto path=files::output("目录/📊.csv");
    std::thread writer([&]{files::write_text(path, "a,b\r\n1,2\r\n");});
    writer.join();
    CHECK(files::read_text(path)=="a,b\r\n1,2\r\n");
    CHECK(files::open_fd(path,O_CREAT|O_EXCL|O_RDWR)<0 && errno==EEXIST);
    int fd=files::open_fd(files::output("data.raw"),O_RDWR|O_CREAT|O_TRUNC);
    CHECK(fd>=0);
    const char data[]={'a',0,'c',char(255)};
    CHECK(write(fd,data,4)==4 && lseek(fd,0,SEEK_CUR)==4);
    CHECK(pwrite(fd,"b",1,2)==1);
    char pair[2];
    CHECK(pread(fd,pair,2,1)==2 && !pair[0] && pair[1]=='b');
    CHECK(close(fd)==0 && fs::file_size("output/data.raw")==4);
    FILE* out=std::fopen("output/big.raw","wb");
    CHECK(out);
    std::vector<char> chunk(131072,'x');
    for(int i=0;i<256;++i) CHECK(std::fwrite(chunk.data(),chunk.size(),1,out)==1);
    CHECK(!std::fclose(out));
    CHECK(fs::file_size("output/big.raw")==32u*1024*1024);
    int count=0;
    for(auto& item:fs::recursive_directory_iterator("output")) ++count;
    CHECK(count==5);
    std::puts("files OK");
    return 0;
}
