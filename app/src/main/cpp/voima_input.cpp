// Loaded by the root helper (power/helper/PadFiles.kt), which has no other way to pass an ioctl a struct.

#include <cerrno>
#include <cstddef>
#include <cstdint>
#include <jni.h>
#include <linux/input.h>
#include <sys/ioctl.h>

namespace {

static_assert(sizeof(input_mask) == 16);
static_assert(offsetof(input_mask, type) == 0);
static_assert(offsetof(input_mask, codes_size) == 4);
static_assert(offsetof(input_mask, codes_ptr) == 8);
static_assert(EVIOCSMASK == 0x40104593);

/**
 * Asks the kernel to queue only key events for this open file. A packet without one then wakes no reader. EV_SYN,
 * SYN_DROPPED included, always passes. Returns 0 or the errno.
 */
int passKeysOnly(int fd) {
    // Under type EV_SYN the codes are the event types. The kernel refuses a size that isn't a multiple of 8.
    const uint64_t types = uint64_t{1} << EV_KEY;
    input_mask mask{};
    mask.type = EV_SYN;
    mask.codes_size = sizeof(types);
    mask.codes_ptr = reinterpret_cast<uintptr_t>(&types);
    return ioctl(fd, EVIOCSMASK, &mask) == 0 ? 0 : errno;
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL Java_fi_voima_thor_power_helper_KeyMask_set(JNIEnv*, jobject, jint fd) {
    return passKeysOnly(fd);
}
