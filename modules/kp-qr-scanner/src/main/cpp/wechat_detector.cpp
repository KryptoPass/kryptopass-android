#include "wechat_detector.h"

#include <algorithm>
#include <cmath>

WeChatDetector::WeChatDetector(int side) : side_(side)
{
    // It runs on the thread of the camera: more threads only heat the phone.
    net.opt.num_threads = 1;
    net.opt.lightmode = true;
}

bool WeChatDetector::detect(const Luma& luma, Box& best) const
{
    const float scale = std::min(1.f, side_ / std::sqrt(static_cast<float>(luma.width) * luma.height));
    const int width = std::max(1, static_cast<int>(luma.width * scale));
    const int height = std::max(1, static_cast<int>(luma.height * scale));
    ncnn::Mat input = ncnn::Mat::from_pixels_resize(luma.data, ncnn::Mat::PIXEL_GRAY, luma.width, luma.height, luma.stride, width, height);
    const float norm[] = {1 / 255.f};
    input.substract_mean_normalize(nullptr, norm);

    ncnn::Extractor run = net.create_extractor();
    ncnn::Mat found;
    if (run.input("data", input) != 0 || run.extract("detection_output", found) != 0) return false;

    best.score = 0;
    for (int i = 0; i < found.h; ++i) {
        // label, score, left, top, right, bottom, from 0 to 1.
        const float* row = found.row(i);
        if (row[0] != 1 || row[1] <= best.score) continue;
        best = {
            std::clamp(row[2], 0.f, 1.f) * luma.width, std::clamp(row[3], 0.f, 1.f) * luma.height,
            std::clamp(row[4], 0.f, 1.f) * luma.width, std::clamp(row[5], 0.f, 1.f) * luma.height, row[1],
        };
    }
    return best.score > 0;
}
