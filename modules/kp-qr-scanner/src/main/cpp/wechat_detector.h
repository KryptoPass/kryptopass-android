#pragma once

#include <net.h>

#include "luma.h"

struct Box {
    float left, top, right, bottom, score;
};

/** The SSD detector of WeChatQRCode, converted from Caffe. */
class WeChatDetector {
public:
    /** @param side the picture is shrunk to the area of a square of this side, keeping its shape. */
    explicit WeChatDetector(int side);

    /** The box with the best score, in pixels of the picture. False if there is none. */
    bool detect(const Luma& luma, Box& best) const;

    /** Load detect.param and detect.bin here, from wherever they are. */
    ncnn::Net net;

private:
    int side_;
};
