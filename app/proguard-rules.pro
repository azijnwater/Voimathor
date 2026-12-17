# Voimathor R8 / ProGuard rules

# Preserve readable stack traces for on-device diagnostics.
-keepattributes SourceFile,LineNumberTable

# app_process UID 0 entry points launched by FQCN via PServerBinder.
-keep class fi.voima.thor.core.helper.HelperMain {
    public static void main(java.lang.String[]);
}
-keep class fi.voima.thor.replay.CaptureMain {
    public static void main(java.lang.String[]);
}
-keep class fi.voima.thor.panel.root.PanelWorkerMain {
    public static void main(java.lang.String[]);
}
-keep class fi.voima.thor.core.priv.RootMain {
    public static void main(java.lang.String[]);
}

# Preserve cross-process wire contracts and argument types used with app_process workers.
-keep class fi.voima.thor.replay.CaptureArgs { *; }
-keep class fi.voima.thor.panel.root.WorkerProtocol { *; }

# Keep custom Binder subclasses' onTransact dispatch and dynamic Proxy targets.
-keepclassmembers class * extends android.os.Binder {
    public boolean onTransact(int, android.os.Parcel, android.os.Parcel, int);
}

# Keep enum values()/valueOf(String) for persisted & CLI-parsed enums (e.g., ReplayAudio, LogKind, Step).
-keepclassmembers enum fi.voima.thor.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep Kotlin Metadata only where reflection/Compose/DataStore requires it (libraries ship their own rules).
-keep class kotlin.Metadata { *; }
