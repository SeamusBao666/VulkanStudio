// Optional stdin: <frame width='12' hole='2'/>. No files, network or device APIs.
#include <array>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <vector>
#include <earcut/earcut.hpp>
#include <tinyxml2/tinyxml2.h>

extern "C" int frame_area(int outer, int inner);

int main() {
    tinyxml2::XMLDocument doc;
    char input[512];
    const char* xml = "<frame width='10' hole='4'/>";
    if (std::fgets(input, sizeof input, stdin) && input[0] != '\n' && input[0] != '\r') xml = input;
    if (doc.Parse(xml) != tinyxml2::XML_SUCCESS) {
        std::fprintf(stderr, "Expected <frame width='10' hole='4'/>\n");
        return 1;
    }
    const auto* frame = doc.FirstChildElement("frame");
    int width = 0, hole = 0;
    if (!frame || frame->QueryIntAttribute("width", &width) != tinyxml2::XML_SUCCESS ||
        frame->QueryIntAttribute("hole", &hole) != tinyxml2::XML_SUCCESS ||
        width > 10000 || hole <= 0 || hole >= width) {
        std::fprintf(stderr, "Expected 0 < hole < width <= 10000\n");
        return 2;
    }
    const double side = width, lo = (side - hole) / 2, hi = side - lo;
    using Point = std::array<double, 2>;
    std::vector<std::vector<Point>> polygon = {
        {{0, 0}, {side, 0}, {side, side}, {0, side}},
        {{lo, lo}, {lo, hi}, {hi, hi}, {hi, lo}}
    };
    const auto indices = mapbox::earcut<uint32_t>(polygon);
    if (indices.size() != 24) return 3;
    std::vector<Point> vertices;
    for (const auto& ring : polygon) vertices.insert(vertices.end(), ring.begin(), ring.end());
    for (auto index : indices) if (index >= vertices.size()) return 4;
    double area = 0;
    for (std::size_t i = 0; i < indices.size(); i += 3) {
        const auto& a = vertices[indices[i]];
        const auto& b = vertices[indices[i + 1]];
        const auto& c = vertices[indices[i + 2]];
        area += std::abs((b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0])) / 2;
    }
    const int expected = frame_area(width, hole);
    std::printf("TinyXML2 %d.%d.%d | Earcut triangles=%zu area=%.0f | C17 expected=%d\n",
                TIXML2_MAJOR_VERSION, TIXML2_MINOR_VERSION,
                TIXML2_PATCH_VERSION, indices.size() / 3, area, expected);
    return std::abs(area - expected) < 1e-6 ? 0 : 5;
}
