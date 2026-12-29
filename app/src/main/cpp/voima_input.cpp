// Loaded by the root helper (power/helper/PadFiles.kt, panel/root/Finger.kt), which has no other way to pass an ioctl a struct.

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

/** Of [type] only the codes in [codes] pass. The kernel refuses a size that isn't a multiple of 8, and codes beyond it don't pass. */
int passOnly(int fd, uint32_t type, uint64_t codes) {
    input_mask mask{};
    mask.type = type;
    mask.codes_size = sizeof(codes);
    mask.codes_ptr = reinterpret_cast<uintptr_t>(&codes);
    return ioctl(fd, EVIOCSMASK, &mask) == 0 ? 0 : errno;
}

/**
 * Asks the kernel to queue only keys and the d-pad's two axes for this open file. A packet without one then wakes no reader.
 * EV_SYN, SYN_DROPPED included, always passes. Returns 0 or the errno.
 */
int passButtonsOnly(int fd) {
    const bool sticksOff = passOnly(fd, EV_ABS, uint64_t{1} << ABS_HAT0X | uint64_t{1} << ABS_HAT0Y) == 0;
    // Under type EV_SYN the codes are the event types. Without the first mask the sticks would come along with the d-pad.
    return passOnly(fd, EV_SYN, uint64_t{1} << EV_KEY | (sticksOff ? uint64_t{1} << EV_ABS : 0));
}

constexpr int64_t kNoFinger = -1;
constexpr int64_t kNotTheTopScreen = -2;
/** The long side of the top screen. The bottom one's is 1240. */
constexpr int kTopLongSide = 1920;

template <size_t N>
bool slots(int fd, uint32_t axis, int32_t (&values)[N]) {
    values[0] = static_cast<int32_t>(axis);
    return ioctl(fd, EVIOCGMTSLOTS(sizeof(values)), values) >= 0;
}

/**
 * Where a finger is on the top screen now, x in the high half and y in the low one, in the touchscreen's own upright measures. Only
 * asks the kernel for its state, so whoever reads the touches misses nothing.
 */
int64_t fingerOf(int fd) {
    input_absinfo x{}, y{}, slot{};
    if (ioctl(fd, EVIOCGABS(ABS_MT_POSITION_X), &x) < 0 || ioctl(fd, EVIOCGABS(ABS_MT_POSITION_Y), &y) < 0 ||
        ioctl(fd, EVIOCGABS(ABS_MT_SLOT), &slot) < 0) return kNotTheTopScreen;
    const int longSide = x.maximum > y.maximum ? x.maximum : y.maximum;
    if (longSide < kTopLongSide - 1 || longSide > kTopLongSide) return kNotTheTopScreen;
    constexpr int kMost = 32;
    // The first number of each names the axis.
    int32_t ids[1 + kMost], xs[1 + kMost], ys[1 + kMost];
    if (!slots(fd, ABS_MT_TRACKING_ID, ids) || !slots(fd, ABS_MT_POSITION_X, xs) || !slots(fd, ABS_MT_POSITION_Y, ys)) return kNotTheTopScreen;
    const int count = slot.maximum + 1 < kMost ? slot.maximum + 1 : kMost;
    for (int i = 1; i <= count; ++i) {
        if (ids[i] >= 0) return (static_cast<int64_t>(xs[i]) << 32) | static_cast<uint32_t>(ys[i]);
    }
    return kNoFinger;
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL Java_fi_voima_thor_power_helper_KeyMask_set(JNIEnv*, jobject, jint fd) {
    return passButtonsOnly(fd);
}

extern "C" JNIEXPORT jlong JNICALL Java_fi_voima_thor_panel_root_TopFinger_of(JNIEnv*, jobject, jint fd) {
    return fingerOf(fd);
}
