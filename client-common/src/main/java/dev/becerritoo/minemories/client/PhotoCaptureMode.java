package dev.becerritoo.minemories.client;

import java.util.Locale;
import java.util.function.Function;

/** 只根据启动器和图形库的明确标记选择拍照方式，ARM 架构本身不代表 Android。 */
enum PhotoCaptureMode {
    AUTO, SAFE, STANDARD;

    private static final boolean MOBILE = detect(System::getenv, System::getProperty);

    static boolean detect(Function<String, String> env, Function<String, String> property) {
        for (String key : new String[]{"FCL_NATIVEDIR", "FCL_VERSION_CODE", "POJAV_NATIVEDIR", "POJAV_RENDERER"}) {
            String value = env.apply(key);
            if (value != null && !value.isBlank()) return true;
        }
        return mobileGlues(env.apply("LIBGL_EGL")) || mobileGlues(env.apply("SDL_OPENGL_LIBRARY"))
                || mobileGlues(property.apply("org.lwjgl.opengl.libname"))
                || mobileGlues(property.apply("org.lwjgl.egl.libname"));
    }

    private static boolean mobileGlues(String value) {
        return value != null && value.toLowerCase(Locale.ROOT).contains("mobileglues");
    }

    boolean safe(boolean mobile) { return this == SAFE || this == AUTO && mobile; }
    boolean safe() { return safe(MOBILE); }

    static Shot single(Shot original) {
        if (original.scale() == 1 && original.drive() == Shot.Drive.SINGLE) return original;
        return new Shot(original.format(), 1, Shot.Drive.SINGLE, original.u(), original.v(),
                original.lock(), original.aeLock());
    }
}
