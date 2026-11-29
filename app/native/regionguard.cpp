// libregionguard.so: hooks libc's property reads in a protected app, so native code and the framework's
// SystemProperties (which reads through __system_property_read_callback) see the configured region.
// LSPosed calls native_init when GuardHook loads this library; GuardHook then calls configure().
#include <jni.h>
#include <sys/system_properties.h>
#include <dlfcn.h>
#include <atomic>
#include <cstdio>
#include <cstring>

namespace {

using HookFunction = int (*)(void*, void*, void**);
using LibraryCallback = void (*)(const char*, void*);
struct NativeAPIEntries { uint32_t version; HookFunction hook_func; int (*unhook_func)(void*); };

struct PropertyProfile {
    char timezone[PROP_VALUE_MAX];
    char locale[PROP_VALUE_MAX];
    char language[PROP_VALUE_MAX];
    char country[PROP_VALUE_MAX];
};
PropertyProfile configured_profile;
std::atomic_flag configuring = ATOMIC_FLAG_INIT;
// Null until configure(): reads pass through unchanged.
std::atomic<const PropertyProfile*> active_profile{nullptr};
int hook_status = 0;

int (*original_get)(const char*, char*) = nullptr;
int (*original_read)(const prop_info*, char*, char*) = nullptr;
using PropertyCallback = void (*)(void*, const char*, const char*, uint32_t);
void (*original_read_callback)(const prop_info*, PropertyCallback, void*) = nullptr;

bool starts_with(const char* key, const char* prefix) { return strncmp(key, prefix, strlen(prefix)) == 0; }

// The value a protected app reads for this property, or null to keep the real one.
const char* replacement(const char* key) {
    const PropertyProfile* profile = active_profile.load(std::memory_order_acquire);
    if (!profile || !key) return nullptr;
    if (!strcmp(key, "persist.sys.timezone")) return profile->timezone;
    if (!strcmp(key, "persist.sys.locale") || !strcmp(key, "ro.product.locale")) return profile->locale;
    if (!strcmp(key, "persist.sys.language") || !strcmp(key, "ro.product.locale.language")) return profile->language;
    if (!strcmp(key, "persist.sys.country") || !strcmp(key, "ro.product.locale.region")) return profile->country;
    // SIM and network operator: as without a SIM.
    if (starts_with(key, "gsm.sim.operator.") || starts_with(key, "gsm.operator.")
        || starts_with(key, "vendor.gsm.sim.operator.") || starts_with(key, "vendor.gsm.operator.")) return "";
    if (!strcmp(key, "gsm.sim.state")) return "ABSENT,ABSENT";
    // Vendor region marks (OPPO/OnePlus, Xiaomi, Samsung).
    if (!strcmp(key, "ro.oplus.regionmark") || !strcmp(key, "ro.vendor.oplus.regionmark")
        || !strcmp(key, "persist.sys.oplus.region") || !strcmp(key, "persist.sys.oplus.regionmark")
        || !strcmp(key, "ro.miui.region") || !strcmp(key, "ro.csc.countryiso_code")) return "";
    return nullptr;
}

int copy_value(const char* value, char* output) {
    size_t size = strlen(value);
    memcpy(output, value, size + 1);
    return static_cast<int>(size);
}

int guarded_get(const char* key, char* value) {
    const char* changed = replacement(key);
    // Like the other read paths, a property that does not exist stays absent.
    if (changed && __system_property_find(key)) return copy_value(changed, value);
    return original_get(key, value);
}

int guarded_read(const prop_info* property, char* name, char* value) {
    char resolved[PROP_NAME_MAX]{};
    char* target = name ? name : resolved;
    int result = original_read(property, target, value);
    const char* changed = replacement(target);
    return changed ? copy_value(changed, value) : result;
}

struct CallbackContext { PropertyCallback callback; void* cookie; };

void guarded_callback(void* cookie, const char* key, const char* value, uint32_t serial) {
    auto* context = static_cast<CallbackContext*>(cookie);
    const char* changed = replacement(key);
    context->callback(context->cookie, key, changed ? changed : value, serial);
}

void guarded_read_callback(const prop_info* property, PropertyCallback callback, void* cookie) {
    CallbackContext context{callback, cookie};
    original_read_callback(property, guarded_callback, &context);
}

bool copy_string(JNIEnv* env, jstring value, char (&output)[PROP_VALUE_MAX]) {
    if (!value) return false;
    jsize length = env->GetStringUTFLength(value);
    if (length >= PROP_VALUE_MAX) return false;
    env->GetStringUTFRegion(value, 0, env->GetStringLength(value), output);
    output[length] = '\0';
    return !env->ExceptionCheck();
}

}  // namespace

extern "C" __attribute__((visibility("default"), used)) LibraryCallback native_init(const NativeAPIEntries* entries) {
    hook_status = 1;
    if (void* libc = dlopen("libc.so", RTLD_NOW | RTLD_LOCAL)) {
        void* get = dlsym(libc, "__system_property_get");
        void* read_callback = dlsym(libc, "__system_property_read_callback");
        void* read = dlsym(libc, "__system_property_read");
        if (get && entries->hook_func(get, reinterpret_cast<void*>(guarded_get), reinterpret_cast<void**>(&original_get)) == 0) hook_status |= 2;
        if (read_callback && entries->hook_func(read_callback, reinterpret_cast<void*>(guarded_read_callback),
                                                reinterpret_cast<void**>(&original_read_callback)) == 0) hook_status |= 4;
        if (read && entries->hook_func(read, reinterpret_cast<void*>(guarded_read), reinterpret_cast<void**>(&original_read)) == 0) hook_status |= 8;
        dlclose(libc);
    }
    return nullptr;
}

extern "C" JNIEXPORT void JNICALL Java_dev_local_regionguard_NativeBridge_configure(
        JNIEnv* env, jclass, jstring timezone, jstring locale, jstring language, jstring country) {
    PropertyProfile values{};
    if (!copy_string(env, timezone, values.timezone) || !copy_string(env, locale, values.locale)
            || !copy_string(env, language, values.language) || !copy_string(env, country, values.country)) {
        if (!env->ExceptionCheck()) {
            if (jclass error = env->FindClass("java/lang/IllegalArgumentException")) env->ThrowNew(error, "invalid region values");
        }
        return;
    }
    // A process keeps the profile it started with.
    if (configuring.test_and_set(std::memory_order_relaxed)) return;
    configured_profile = values;
    active_profile.store(&configured_profile, std::memory_order_release);
}

extern "C" JNIEXPORT jstring JNICALL Java_dev_local_regionguard_NativeBridge_probe(JNIEnv* env, jclass) {
    char country[PROP_VALUE_MAX]{}, timezone[PROP_VALUE_MAX]{}, locale[PROP_VALUE_MAX]{}, buffer[256]{};
    __system_property_get("gsm.sim.operator.iso-country", country);
    __system_property_get("persist.sys.timezone", timezone);
    __system_property_get("persist.sys.locale", locale);
    snprintf(buffer, sizeof(buffer), "{\"hookStatus\":%d,\"simCountry\":\"%s\",\"timezone\":\"%s\",\"locale\":\"%s\"}",
             hook_status, country, timezone, locale);
    return env->NewStringUTF(buffer);
}
