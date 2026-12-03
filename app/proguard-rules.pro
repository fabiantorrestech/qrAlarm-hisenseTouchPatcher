# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile
# E-ink fork: Shizuku starts this class by name in its own process, so R8 must not rename or
# remove it (or its AIDL stub).
-keep class com.sweak.qralarm.eink.shizuku.ShellUserService { *; }
-keep class com.sweak.qralarm.eink.shizuku.IShellService { *; }
-keep class com.sweak.qralarm.eink.shizuku.IShellService$* { *; }
# E-ink fork: the Shizuku fallback calls the private Shizuku.newProcess by reflection.
-keepclassmembers class rikka.shizuku.Shizuku {
    private static rikka.shizuku.ShizukuRemoteProcess newProcess(java.lang.String[], java.lang.String[], java.lang.String);
}
-keep class rikka.shizuku.ShizukuRemoteProcess { *; }
