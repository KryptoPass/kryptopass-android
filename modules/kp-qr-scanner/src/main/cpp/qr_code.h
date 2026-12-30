#pragma once

#include <optional>
#include <string>
#include <vector>

#include "luma.h"

struct QrRead {
    std::string text;
    /** x, y of its four corners, from its own top left and clockwise, in pixels of the picture. */
    float corners[8];
};

/** @param harder slower: also inverted codes and more positions. */
std::optional<QrRead> readQr(const Luma& luma, bool harder);

/** The squares of a code, row by row, without margin. Empty if the text does not fit. */
std::vector<uint8_t> writeQr(const std::string& text, int& side);
