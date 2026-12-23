#pragma once
#include <android/bitmap.h>
#include <android/data_space.h>
void png(const Frame& frame) {
    FILE* f = std::fopen(files::output("frame.png").c_str(), "wb");
    require(f, "open PNG");
    AndroidBitmapInfo info{W,H,W*4,ANDROID_BITMAP_FORMAT_RGBA_8888,ANDROID_BITMAP_FLAGS_ALPHA_OPAQUE};
    int result = AndroidBitmap_compress(&info, ADATASPACE_SRGB, frame.data(),
        ANDROID_BITMAP_COMPRESS_FORMAT_PNG, 100, f,
        [](void* file,const void* data,size_t n){return std::fwrite(data,1,n,static_cast<FILE*>(file))==n;});
    require(!std::fclose(f) && result==ANDROID_BITMAP_RESULT_SUCCESS, "write PNG");
    std::puts("Vulkan PNG OK");
}
