// Loaded by the root helper (power/gyro/GyroPad.kt).

#include <cstdint>
#include <jni.h>
#include <linux/input.h>
#include <sys/ioctl.h>

extern "C" JNIEXPORT jlong JNICALL Java_fi_voima_thor_power_gyro_AxisRange_of(JNIEnv*, jobject, jint fd, jint axis) {
    input_absinfo info{};
    if (axis < 0 || axis > ABS_MAX || ioctl(fd, EVIOCGABS(axis), &info) < 0) return 0;
    return static_cast<jlong>(info.minimum) << 32 | static_cast<uint32_t>(info.maximum);
}
