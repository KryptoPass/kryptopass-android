// qrbench detect.param detect.bin side picture.pgm...
// One line per picture: what each engine sees and how long it takes.
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <fstream>

#include "qr_code.h"
#include "wechat_detector.h"

template <typename Work>
static double ms(Work work)
{
    double best = 1e9;
    for (int i = 0; i < 3; ++i) {
        const auto start = std::chrono::steady_clock::now();
        work();
        best = std::min(best, std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count());
    }
    return best;
}

int main(int count, char** args)
{
    if (count < 5) return std::fprintf(stderr, "qrbench detect.param detect.bin side picture.pgm...\n"), 2;
    WeChatDetector detector(std::atoi(args[3]));
    if (detector.net.load_param(args[1]) != 0 || detector.net.load_model(args[2]) != 0) return 1;
    for (int i = 4; i < count; ++i) {
        std::ifstream file(args[i], std::ios::binary);
        std::string magic;
        int width = 0, height = 0, white = 0;
        file >> magic >> width >> height >> white;
        file.get();
        if (magic != "P5" || white != 255) { std::fprintf(stderr, "%s: not an 8 bit PGM\n", args[i]); continue; }
        std::vector<uint8_t> pixels(static_cast<size_t>(width) * height);
        file.read(reinterpret_cast<char*>(pixels.data()), static_cast<std::streamsize>(pixels.size()));
        const Luma luma{pixels.data(), width, height, width};
        std::optional<QrRead> fast, hard;
        Box box{};
        const double fastMs = ms([&] { fast = readQr(luma, false); });
        const double hardMs = ms([&] { hard = readQr(luma, true); });
        const double boxMs = ms([&] { if (!detector.detect(luma, box)) box = {}; });
        std::printf("%s %dx%d fast=%d %.1fms hard=%d %.1fms box=%.3f [%.0f %.0f %.0f %.0f] %.1fms\n", args[i], width, height,
            fast.has_value(), fastMs, hard.has_value(), hardMs, box.score, box.left, box.top, box.right, box.bottom, boxMs);
    }
}
