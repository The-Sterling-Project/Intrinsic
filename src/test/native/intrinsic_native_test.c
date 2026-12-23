#include <stdint.h>
#include <stddef.h>

#if defined(_WIN32)
#define EXPORT __declspec(dllexport)
#else
#define EXPORT __attribute__((visibility("default")))
#endif

EXPORT int32_t dot_add_i32(const int32_t* a, const int32_t* b, int32_t* out, int32_t count) {
    int32_t sum = 0;
    for (int32_t i = 0; i < count; i++) {
        out[i] = a[i] + b[i];
        sum += out[i];
    }
    return sum;
}

EXPORT int32_t cull_sections_test(const float* planes30, const float* cx, const float* cy, const float* cz, float halfExtent, int32_t* outVisible, int32_t count) {
    int32_t visible = 0;
    for (int32_t i = 0; i < count; i++) {
        int inside = 1;
        float px = cx[i], py = cy[i], pz = cz[i];
        for (int p = 0; p < 6; p++) {
            const float* plane = planes30 + p * 5;
            float nx = plane[0], ny = plane[1], nz = plane[2], d = plane[3];
            float dist = nx * px + ny * py + nz * pz + d;
            float r = halfExtent * ((nx < 0 ? -nx : nx) + (ny < 0 ? -ny : ny) + (nz < 0 ? -nz : nz));
            if (dist + r < 0.0f) { inside = 0; break; }
        }
        if (inside) outVisible[visible++] = i;
    }
    return visible;
}

EXPORT int64_t offheap_xor_sum(const uint8_t* ptr, int64_t len) {
    int64_t x = 0;
    for (int64_t i = 0; i < len; i++) {
        x ^= (int64_t)(uint64_t)ptr[i];
        x += i;
    }
    return x;
}
