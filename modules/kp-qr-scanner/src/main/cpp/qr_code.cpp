#include "qr_code.h"

#include <BitMatrix.h>
#include <MultiFormatWriter.h>
#include <ReadBarcode.h>

std::optional<QrRead> readQr(const Luma& luma, bool harder)
{
    const auto options = ZXing::ReaderOptions()
        .formats(ZXing::BarcodeFormat::QRCode)
        .maxNumberOfSymbols(1)
        .tryHarder(harder)
        .tryInvert(harder)
        // The finder patterns are found at any angle.
        .tryRotate(false)
        .tryDownscale(true);
    const ZXing::ImageView view(luma.data, luma.width, luma.height, ZXing::ImageFormat::Lum, luma.stride);
    for (const auto& code : ZXing::ReadBarcodes(view, options)) {
        if (!code.isValid()) continue;
        QrRead read{code.text(), {}};
        for (int i = 0; i < 4; ++i) {
            read.corners[i * 2] = static_cast<float>(code.position()[i].x);
            read.corners[i * 2 + 1] = static_cast<float>(code.position()[i].y);
        }
        return read;
    }
    return std::nullopt;
}

// The new writer would bring the whole of zint only to show one code.
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wdeprecated-declarations"
std::vector<uint8_t> writeQr(const std::string& text, int& side)
{
    try {
        const auto code = ZXing::MultiFormatWriter(ZXing::BarcodeFormat::QRCode)
            .setEncoding(ZXing::CharacterSet::UTF8).setMargin(0).encode(text, 0, 0);
        side = code.width();
        std::vector<uint8_t> dark(side * side);
        for (int y = 0; y < side; ++y)
            for (int x = 0; x < side; ++x) dark[y * side + x] = code.get(x, y);
        return dark;
    } catch (const std::exception&) {
        side = 0;
        return {};
    }
}
#pragma clang diagnostic pop
