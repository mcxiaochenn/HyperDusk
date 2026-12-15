#include <android/log.h>
#include <jni.h>
#include <link.h>

#include <cstring>

namespace {

constexpr const char* kTag = "HyperDuskNative";
constexpr jint kProbeAbiVersion = 1;

constexpr jint kFlagAppLauncher = 1 << 0;
constexpr jint kFlagFlutterApp = 1 << 1;
constexpr jint kFlagHyperOsFlutter = 1 << 2;

int InspectLoadedLibrary(struct dl_phdr_info* info, size_t /*size*/, void* data) {
    if (info == nullptr || info->dlpi_name == nullptr || data == nullptr) {
        return 0;
    }
    auto* flags = static_cast<jint*>(data);
    const char* name = info->dlpi_name;
    if (std::strstr(name, "libapp_launcher.so") != nullptr) {
        *flags |= kFlagAppLauncher;
    }
    if (std::strstr(name, "libapp.so") != nullptr) {
        *flags |= kFlagFlutterApp;
    }
    if (std::strstr(name, "libhyper_os_flutter.so") != nullptr) {
        *flags |= kFlagHyperOsFlutter;
    }
    return 0;
}

}  // namespace

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* /*vm*/, void* /*reserved*/) {
    __android_log_print(ANDROID_LOG_INFO, kTag, "hyperdusk_home_probe loaded (abi=%d)", kProbeAbiVersion);
    return JNI_VERSION_1_6;
}

JNIEXPORT jint JNICALL
Java_com_mcxiaochen_hyperdusk_hook_home_HomeNativeBridge_nativeGetProbeAbiVersion(
    JNIEnv* /*env*/,
    jclass /*clazz*/
) {
    return kProbeAbiVersion;
}

JNIEXPORT jint JNICALL
Java_com_mcxiaochen_hyperdusk_hook_home_HomeNativeBridge_nativeProbeHomeRuntime(
    JNIEnv* /*env*/,
    jclass /*clazz*/
) {
    jint flags = 0;
    dl_iterate_phdr(InspectLoadedLibrary, &flags);
    return flags;
}

}  // extern "C"
