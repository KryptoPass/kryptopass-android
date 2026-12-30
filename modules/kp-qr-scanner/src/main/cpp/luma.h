#pragma once

#include <cstdint>

/** A rectangle of the Y plane, in place: nothing is copied. */
struct Luma {
    const uint8_t* data;
    int width;
    int height;
    int stride;
};
