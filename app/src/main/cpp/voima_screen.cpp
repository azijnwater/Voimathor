// Loaded by the root helper (lights/ScreenColours.kt): Java can't read a hardware buffer without starting its own renderer.

#include <android/hardware_buffer_jni.h>
#include <jni.h>

/** Copies an RGBA picture into [argb], a row at a time. */
extern "C" JNIEXPORT jboolean JNICALL Java_fi_voima_thor_lights_SurfaceFlingerReader_copy(JNIEnv* env, jobject, jobject buffer, jintArray argb) {
    AHardwareBuffer* picture = AHardwareBuffer_fromHardwareBuffer(env, buffer);
    if (picture == nullptr) return JNI_FALSE;
    AHardwareBuffer_Desc desc{};
    AHardwareBuffer_describe(picture, &desc);
    const bool rgba = desc.format == AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM || desc.format == AHARDWAREBUFFER_FORMAT_R8G8B8X8_UNORM;
    if (!rgba || env->GetArrayLength(argb) < static_cast<jsize>(desc.width * desc.height)) return JNI_FALSE;
    void* from = nullptr;
    if (AHardwareBuffer_lock(picture, AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN, -1, nullptr, &from) != 0) return JNI_FALSE;
    jint* to = env->GetIntArrayElements(argb, nullptr);
    if (to != nullptr) {
        for (uint32_t y = 0; y < desc.height; ++y) {
            const uint8_t* row = static_cast<const uint8_t*>(from) + static_cast<size_t>(y) * desc.stride * 4;
            for (uint32_t x = 0; x < desc.width; ++x, row += 4) {
                to[y * desc.width + x] = static_cast<jint>(0xff000000u | row[0] << 16 | row[1] << 8 | row[2]);
            }
        }
        env->ReleaseIntArrayElements(argb, to, 0);
    }
    AHardwareBuffer_unlock(picture, nullptr);
    return to != nullptr ? JNI_TRUE : JNI_FALSE;
}
