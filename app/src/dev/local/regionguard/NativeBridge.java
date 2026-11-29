package dev.local.regionguard;

/** libregionguard.so: the property values that libc's property reads return in a protected app. */
final class NativeBridge {
    static native void configure(String timezone, String locale, String language, String country);
    /** Which libc functions are hooked, and what a native property read returns now, as JSON. */
    static native String probe();
    private NativeBridge() {}
}
