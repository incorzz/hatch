# JSch loads algorithm classes (including com.jcraft.jsch.bc.*) by name via reflection.
# Keep com.jcraft.jsch.** intact and let R8 tree-shake org.bouncycastle.** down to the
# lightweight crypto classes statically referenced by com.jcraft.jsch.bc.*.
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**
-dontwarn org.conscrypt.**

# Keep enum names used in persisted settings and diagnostics.
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep the public engine surface used by the app module.
-keep class pw.barateza.hatch.model.** { *; }
