// Run with address and undefined-behavior sanitizers. No Android dependencies.
#include "graphics/pixels.h"
#include "graphics/cutout.h"
#include "home/panel.h"
#include "media/media.h"
#include "graphics/preview_rgb.h"
#include "graphics/glass_lens.h"
#include <algorithm>
#include <cassert>
#include <cstdio>
#include <random>
#include <vector>

using Buffer = std::vector<uint8_t>;

// Direct convolution, independent of the production rolling sums.
static void axis(Buffer& image, int w, int h, int stride, int r, bool horizontal) {
    Buffer src = image;
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            for (int k = 0; k < 3; ++k) {
                int sum = 0;
                for (int d = -r; d <= r; ++d) {
                    int u = horizontal ? std::clamp(x + d, 0, w - 1) : x;
                    int v = horizontal ? y : std::clamp(y + d, 0, h - 1);
                    sum += src[v * stride + u * 4 + k];
                }
                image[y * stride + x * 4 + k] = sum / (2 * r + 1);
            }
        }
    }
}

static void panelReference(Buffer& ref, int w, int h, int stride) {
    const int delta[] = {-1, 1, -2, 2};
    const int weights[] = {103, 74, 18, 17};
    for (bool vertical : {false, true}) {
        const Buffer input = ref;
        for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) {
            for (int i = 0; i < 4; ++i) {
                int u = vertical ? x : x + delta[i], v = vertical ? y + delta[i] : y;
                if (u < 0 || v < 0 || u >= w || v >= h) continue;
                for (int c = 0; c < 4; ++c) {
                    auto& value = ref[y * stride + 4 * x + c];
                    value = (value * (256 - weights[i]) + input[v * stride + 4 * u + c] * weights[i]) / 256;
                }
            }
        }
    }
}

static void testArtwork(const Buffer& src, int w, int h, int stride) {
    Buffer surface = src, ref = src, dst(src.size(), 33);
    artwork::Image im{surface.data(), w, h, size_t(stride), false};
    artwork::Image out{dst.data(), w, h, size_t(stride), false};
    assert(!artwork::extract(im, -1, 0, out, artwork::Copy::FlatMark));
    assert(!artwork::logo(im, 0, 1, out, 1, 0));
    assert(artwork::logo(im, 0, 0, out, 1, 0));
    for (int y = 0; y + 1 < h; ++y)
        std::fill(ref.begin() + y * stride + w * 4, ref.begin() + (y + 1) * stride, 33);
    assert(dst == ref);
    assert(artwork::extract(im, 0, 0, out, artwork::Copy::WhiteGlyph));
    assert(artwork::solidCount(im, 0, 1) == 1);
    assert(artwork::trim(im).right == w);
    assert(artwork::edgeColor(im, 0, 0) >> 24 == 255);
    assert(!media::visible(dst.data(), w, h, stride));
    ref = src;
    bool valid = w >= 3 && h >= 3;
    assert(artwork::panel(im) == valid);
    if (valid) panelReference(ref, w, h, stride);
    assert(surface == ref);
    surface.back() = ref.back() = 254;
    assert(!artwork::panel(im));
    assert(surface == ref);
}

static void testCutout(Buffer src, int w, int h, int stride) {
    std::vector<int32_t> data(cutout::Limit);
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            auto* p = &src[y*stride + 4*x];
            p[3] %= 20;
            for (int i = 0; i < 3; ++i) p[i] = std::min(p[3],p[i]);
        }
    }
    Buffer original = src;
    int n = cutout::encode(src.data(), w, h, stride, data.data(), cutout::Limit);
    assert(n >= 4 && n <= cutout::Limit);
    assert(!cutout::encode(src.data(), w, h, stride, data.data(), n-1));
    assert(original == src);
    cutout::detachFringe(src.data(), stride, data.data(), n);
    for (int left : {0,w/3,w-1}) for (int top : {0,h/4,h-1}) {
        int width = w-left, height = h-top;
        int pitch = width+5;
        Buffer mask(pitch * height), edge(4*pitch*height), refMask = mask, refEdge = edge;
        assert(cutout::render(data.data(), n, mask.data(), pitch, left, top, width, height, true));
        assert(cutout::render(data.data(), n, edge.data(), 4*pitch, left, top, width, height, false));
        for (int y = top; y < h; ++y) for (int x = left; x < w; ++x) {
            int idx = (y-top)*pitch + x-left, off = stride*y + 4*x;
            auto* pixel = &original[off];
            if (pixel[3] >= 8) {
                refMask[idx] = 255;
                assert(!memcmp(pixel, &src[off], 4));
            } else {
                memcpy(&refEdge[4*idx], pixel, 4);
                assert(src[off] == 0 && src[off+1] == 0 && src[off+2] == 0 && src[off+3] == 0);
            }
        }
        assert(refMask == mask && refEdge == edge);
    }
    assert(!cutout::render(data.data(), n, src.data(), stride, 1, 0, w, h, true));
    assert(!cutout::render(data.data(), n, src.data(), stride, 0, -1, w, h, false));
    assert(!cutout::render(data.data(), n-1, src.data(), stride, 0, 0, w, h, false));
    if (n >= 6) {
        data[5] = INT32_MAX;
        assert(!cutout::render(data.data(), n, src.data(), stride, 0, 0, w, h, true));
        data[4] = INT32_MIN;
        assert(!cutout::render(data.data(), n, src.data(), stride, 0, 0, w, h, true));
    }
}

static void previewRoundTrips() {
    std::mt19937 random(105);
    for (int count : {1, 2047, 2048, 2049, 389 * 207, 1440 * 810, 1920 * 1080}) {
        Buffer input(4 * count), rgb(3 * count), output(input.size());
        for (int i = 0; i < count; i++) {
            for (int j = 0; j < 3; j++) input[4*i+j] = random();
            input[4*i+3] = 255;
        }
        assert(preview_rgb::opaque(input.data(), count));
        assert(preview_rgb::transfer<true>(input.data(), count, [&](int at, int size, uint8_t* chunk) {
            std::copy_n(chunk, size, rgb.data() + at);
            return true;
        }));
        assert(preview_rgb::transfer<false>(output.data(), count, [&](int at, int size, uint8_t* chunk) {
            std::copy_n(rgb.data() + at, size, chunk);
            return true;
        }));
        assert(input == output);
        input.back() = 254;
        assert(!preview_rgb::opaque(input.data(), count));
        assert(!preview_rgb::transfer<true>(input.data(), count, [](int, int, uint8_t*) { return false; }));
    }
    std::puts("Opaque preview round trips passed, 1440x810 RGBA 4665600 -> RGB 3499200 bytes");
}

static void refraction() {
    constexpr int N = 128, pixels = N*N;
    std::vector<int32_t> tex(2*pixels+1, 0);
    for (int y=0; y<N; ++y) for (int x=0; x<N; ++x)
        tex[y*N+x] = int32_t(0xff000000u | unsigned(x*2)<<16 | unsigned(y*2)<<8);
    auto original = tex;
    assert(glass::render(tex.data(), 2*pixels, N,N,N,N,N,N,0,0,N,N,22,6));
    const int32_t* out = tex.data()+pixels;
    assert(std::equal(tex.begin(),tex.begin()+pixels,original.begin()));
    assert(out[64*N+64] == tex[64*N+64]);
    assert(((out[64*N+2] >> 16)&255) > 30 && ((out[64*N+125] >> 16)&255) < 225);
    assert(((out[2*N+64] >> 8)&255) > 30 && ((out[125*N+64] >> 8)&255) < 225);
    assert(!glass::render(tex.data(), 2*pixels-1, N,N,N,N,N,N,0,0,N,N,22,6));
    assert(!glass::render(tex.data(), 2*pixels, N,N,N,N,N,N,0,0,N,N,NAN,6));
    assert(!glass::render(tex.data(), 2*pixels, INT32_MAX,N,N,N,N,N,0,0,N,N,22,6));
    for (int i=1;i<=N;++i)
        assert(glass::render(tex.data(), 2*pixels,N,N,i,N,1920,1080,i*19-300,1060,180,91,i,6));
    assert(tex.back()==0);
    puts("Glass: centre, edge normals, capsule, bounds, input ownership OK");
}

int main() {
    refraction();
    previewRoundTrips();
    for (int n : {21, 25, 29, 37, 177}) {
        Buffer modules(n*n);
        for (int i = 0; i < n*n; ++i) modules[i] = (i % 7) < 3;
        for (int side : {18, 90, 191, 260, 384, 500}) {
            int stride = side*4 + 9;
            Buffer image(stride * side, 23);
            int cell = side / (n + 2), margin = (side - cell*n) / 2;
            assert(pixels::qr(image.data(), stride, side, modules.data(), n, 1) == (cell > 0));
            if (!cell) continue;
            for (int y = 0; y < side; ++y) {
                for (int x = 0; x < side; ++x) {
                    bool dark = x >= margin && y >= margin && x < margin + cell*n && y < margin + cell*n
                            && modules[(y-margin)/cell*n + (x-margin)/cell];
                    int pos = y*stride + x*4;
                    for (int c = 0; c < 4; ++c)
                        assert(image[pos+c] == (c == 3 || !dark ? 255 : 0));
                }
                assert(image[y*stride + side*4] == 23);
            }
        }
    }
    const uint8_t header[] = {0, 0, 1, 0x65, 0, 0, 1, 0x40};
    assert(!media::startsVideo(nullptr, 4, false));
    assert(!media::startsVideo(header, 3, false));
    assert(media::startsVideo(header, 4, false));
    assert(!media::startsVideo(header, 7, true));
    assert(media::startsVideo(header, 8, true));
    assert(!pixels::fits(1, 0, 4, 4, 4));
    assert(!pixels::fits(UINT32_MAX, 3, 128, 4, SIZE_MAX));
    assert(!pixels::fits(2, UINT32_MAX, UINT32_MAX, 4, UINT32_MAX));
    std::mt19937 rng(104);
    for (int sample = 0; sample < 200; ++sample) {
        int w = 1 + rng() % 51, h = 1 + rng() % 39, stride = w * 4 + rng() % 32;
        int n = (h - 1) * stride + w * 4;
        assert(pixels::fits(w, h, stride, 4, n));
        assert(!pixels::fits(w, h, stride, 4, n - 1));
        Buffer src(n), dst(n, 37), expected = dst;
        for (auto& c : src) c = rng();
        testCutout(src, w, h, stride);
        for (int y = 0; y < h; ++y)
            std::copy_n(src.data() + y * stride, w * 4, expected.data() + y * stride);
        pixels::copyRows(src.data(), stride, dst.data(), stride, w, h);
        assert(dst == expected);
        for (int bytes : {1, 4}) {
            int pitch = w * bytes + 3;
            Buffer mask(h * pitch, 29), ref = mask;
            for (int y = 0; y < h; ++y) {
                for (int x = 0; x < w; ++x) {
                    int i = y * pitch + x * bytes;
                    std::fill_n(ref.data() + i, bytes - 1, 0);
                    ref[i + bytes - 1] = src[y * stride + x * 4 + 3] >= 8 ? 255 : 0;
                }
            }
            pixels::mask(src.data(), stride, mask.data(), pitch, w, h, bytes == 1);
            assert(mask == ref);
        }
        for (int y = 0; y < h; ++y)
            for (int x = 0; x < w; ++x) src[y * stride + x * 4 + 3] = 255;
        testArtwork(src, w, h, stride);
        dst = src;
        for (int r = 2; r <= 5; ++r) {
            int passes = 1 + rng() % 3;
            assert(pixels::blur(dst.data(), w, h, stride, r, passes));
            for (int p = 0; p < passes; ++p) {
                axis(src, w, h, stride, r, true);
                axis(src, w, h, stride, r, false);
            }
            assert(dst == src);
        }
        dst.back() = src.back() = 254;
        assert(!pixels::blur(dst.data(), w, h, stride, 4, 3));
        assert(!pixels::blur(dst.data(), w, h, w * 4 - 1, 4, 3));
        assert(dst == src);
    }
    std::puts("200 padded images passed, including cutouts, artwork, panels, 800 blurs and AVC/HEVC checks");
}
