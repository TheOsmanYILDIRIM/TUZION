#ifndef TUZION_NATIVE_KERNEL_V1_H
#define TUZION_NATIVE_KERNEL_V1_H
#include <stdint.h>
#include <string.h>
#ifdef __cplusplus
extern "C" {
#endif
uint32_t tuz_kernel_abi_version(void);
uint64_t tuz_ease_v1(float t, uint32_t curve);
uint64_t tuz_crop_v1(float image_aspect, float viewport_aspect, float pan,
                     uint32_t axis, uint32_t component);
#ifdef __cplusplus
}
#endif
#define TUZ_STATUS_TRAP 0u
#define TUZ_STATUS_OK 1u
#define TUZ_STATUS_INVALID 2u
static inline uint32_t tuz_status(uint64_t result) { return (uint32_t)(result >> 32); }
/* Only decode after TUZ_STATUS_OK. No aliasing or shared allocator. */
static inline float tuz_value(uint64_t result) {
    uint32_t bits = (uint32_t)result;
    float value;
    memcpy(&value, &bits, sizeof value);
    return value;
}
#endif
