#include <cstdio>

// 点控制台的「输入」，给出两个整数再运行。
int main() {
    int a, b;
    if (std::scanf("%d %d", &a, &b) != 2) {
        std::fprintf(stderr, "需要两个整数\n");
        return 1;
    }
    std::printf("%d + %d = %lld\n", a, b, 1LL * a + b);
    std::fflush(stdout);
    std::fprintf(stderr, "这行是 stderr 测试日志\n");
    return 0;
}
