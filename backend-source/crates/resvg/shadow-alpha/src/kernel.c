// SPDX-License-Identifier: MPL-2.0
#include <stdint.h>
#include <stddef.h>
#include <string.h>

// Match box_blur.rs, including intermediate rounding after each axis.
static uint8_t sample(uint32_t sum, float reciprocal) {
    float value = (float)sum * reciprocal;
    return (uint8_t)((value + 12582912.0f) - 12582912.0f);
}

static void vertical(const uint8_t *src, uint8_t *dst, uint32_t *sums,
                     size_t w, size_t h, size_t r) {
    if (!r) { memcpy(dst, src, w * h); return; }
    float scale = 1.0f / (float)(2 * r + 1);
    memset(sums, 0, w * sizeof(*sums));
    for (size_t y = 0; y < r && y < h; ++y)
        for (size_t x = 0; x < w; ++x) sums[x] += src[y * w + x];
    for (size_t y = 0; y < h; ++y) {
        if (r < h - y) {
            const uint8_t *enter = src + (y + r) * w;
            for (size_t x = 0; x < w; ++x) sums[x] += enter[x];
        }
        if (y > r) {
            const uint8_t *leave = src + (y - r - 1) * w;
            for (size_t x = 0; x < w; ++x) sums[x] -= leave[x];
        }
        for (size_t x = 0; x < w; ++x) dst[y * w + x] = sample(sums[x], scale);
    }
}

static void horizontal(const uint8_t *src, uint8_t *dst, size_t w, size_t h, size_t r) {
    if (!r) { memcpy(dst, src, w * h); return; }
    float scale = 1.0f / (float)(2 * r + 1);
    for (size_t y = 0; y < h; ++y, src += w, dst += w) {
        uint32_t sum = 0;
        for (size_t x = 0; x < r && x < w; ++x) sum += src[x];
        for (size_t x = 0; x < w; ++x) {
            if (r < w - x) sum += src[x + r];
            if (x > r) sum -= src[x - r - 1];
            dst[x] = sample(sum, scale);
        }
    }
}

void psq_blur_shadow_alpha(uint8_t *alpha, uint8_t *work, uint32_t *sums,
                           size_t w, size_t h, const uint32_t *rx, const uint32_t *ry) {
    for (size_t step = 0; step < 5; ++step) {
        vertical(alpha, work, sums, w, h, ry[step]);
        horizontal(work, alpha, w, h, rx[step]);
    }
}
