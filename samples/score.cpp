#include <cstdio>
#include "score.hpp"

int main() {
    int points[] = {10, 20, 35};
    std::printf("Players: 3\n");
    std::printf("Total score: %d\n", sum(points, 3));
    return 0;
}
