# BeatWall v31.6.0 — Focused R8/ProGuard keep rules (enables shrinking & inlining on hot paths!)

# Manifest components instantiated by Android framework
-keep public class com.beatwall.lyrics.MainActivity { *; }
-keep public class com.beatwall.lyrics.BeatWallService { *; }
-keep public class com.beatwall.lyrics.MediaListenerService { *; }
-keep public class com.beatwall.lyrics.BeatWallTileService { *; }
-keep public class com.beatwall.lyrics.LyricMomentTileService { *; }
-keep public class com.beatwall.lyrics.spotify.MoodLaunchActivity { *; }
-keep public class com.beatwall.lyrics.spotify.MoodSearchActivity { *; }
-keep public class com.beatwall.lyrics.spotify.MoodMoreSheetActivity { *; }
-keep public class com.beatwall.lyrics.spotify.MoodDialTileService { *; }
-keep public class com.beatwall.lyrics.spotify.MoodDialWidgetProvider { *; }
-keep public class com.beatwall.lyrics.spotify.MoodDialActionReceiver { *; }
-keep public class com.beatwall.lyrics.spotify.SleepFadeAlarmReceiver { *; }
-keep public class com.beatwall.lyrics.spotify.BluetoothMoodReceiver { *; }
-keep public class com.beatwall.lyrics.spotify.BeatWallAutoMediaService { *; }

# Generic safeguards for Android framework components
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends androidx.media.MediaBrowserServiceCompat

# WorkManager workers instantiated via reflection
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.beatwall.lyrics.VaultSyncWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Parcelable, enums, and reflective models
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}
-keepclassmembers enum com.beatwall.lyrics.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers class com.beatwall.lyrics.** {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
