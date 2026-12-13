# Keep Shizuku AIDL user service classes from R8 stripping in release builds.
-keep class ai.nuphos.phonecontrol.IShizukuDisplay { *; }
-keep class ai.nuphos.phonecontrol.IShizukuDisplay$** { *; }
-keep class ai.nuphos.phonecontrol.ShizukuDisplayService { *; }
