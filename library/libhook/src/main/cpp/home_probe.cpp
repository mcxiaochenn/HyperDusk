#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <link.h>

#include <cstdint>
#include <cstring>
#include <string>

namespace {

constexpr const char* kTag = "HyperDuskNative";
constexpr jint kProbeAbiVersion = 2;

constexpr jint kFlagAppLauncher = 1 << 0;
constexpr jint kFlagFlutterApp = 1 << 1;
constexpr jint kFlagHyperOsFlutter = 1 << 2;

constexpr jint kFrbFlagHash = 1 << 0;
constexpr jint kFrbFlagDispatcherPrimary = 1 << 1;
constexpr jint kFrbFlagDispatcherSync = 1 << 2;

struct LibraryScanResult {
    jint flags = 0;
    std::string app_launcher_path;
};

int InspectLoadedLibrary(struct dl_phdr_info* info, size_t /*size*/, void* data) {
    if (info == nullptr || info->dlpi_name == nullptr || data == nullptr) {
        return 0;
    }
    auto* result = static_cast<LibraryScanResult*>(data);
    const char* name = info->dlpi_name;
    if (std::strstr(name, "libapp_launcher.so") != nullptr) {
        result->flags |= kFlagAppLauncher;
        if (result->app_launcher_path.empty()) {
            result->app_launcher_path = name;
        }
    }
    if (std::strstr(name, "libapp.so") != nullptr) {
        result->flags |= kFlagFlutterApp;
    }
    if (std::strstr(name, "libhyper_os_flutter.so") != nullptr) {
        result->flags |= kFlagHyperOsFlutter;
    }
    return 0;
}

LibraryScanResult ScanLoadedLibraries() {
    LibraryScanResult result;
    dl_iterate_phdr(InspectLoadedLibrary, &result);
    return result;
}

void* OpenAppLauncherNoLoad(const LibraryScanResult& scan) {
    if (scan.app_launcher_path.empty()) {
        return nullptr;
    }
    return dlopen(scan.app_launcher_path.c_str(), RTLD_NOLOAD | RTLD_NOW);
}

using FrbHashFn = int32_t (*)();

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
    return ScanLoadedLibraries().flags;
}

JNIEXPORT jint JNICALL
Java_com_mcxiaochen_hyperdusk_hook_home_HomeNativeBridge_nativeProbeFrbSymbols(
    JNIEnv* /*env*/,
    jclass /*clazz*/
) {
    const LibraryScanResult scan = ScanLoadedLibraries();
    void* handle = OpenAppLauncherNoLoad(scan);
    if (handle == nullptr) {
        return 0;
    }

    jint mask = 0;
    if (dlsym(handle, "frb_get_rust_content_hash") != nullptr) {
        mask |= kFrbFlagHash;
    }
    if (dlsym(handle, "frb_pde_ffi_dispatcher_primary") != nullptr) {
        mask |= kFrbFlagDispatcherPrimary;
    }
    if (dlsym(handle, "frb_pde_ffi_dispatcher_sync") != nullptr) {
        mask |= kFrbFlagDispatcherSync;
    }
    dlclose(handle);
    return mask;
}

JNIEXPORT jint JNICALL
Java_com_mcxiaochen_hyperdusk_hook_home_HomeNativeBridge_nativeReadFrbContentHash(
    JNIEnv* /*env*/,
    jclass /*clazz*/
) {
    const LibraryScanResult scan = ScanLoadedLibraries();
    void* handle = OpenAppLauncherNoLoad(scan);
    if (handle == nullptr) {
        return 0;
    }

    void* sym = dlsym(handle, "frb_get_rust_content_hash");
    jint hash = 0;
    if (sym != nullptr) {
        auto fn = reinterpret_cast<FrbHashFn>(sym);
        hash = static_cast<jint>(fn());
    }
    dlclose(handle);
    return hash;
}

}  // extern "C"
