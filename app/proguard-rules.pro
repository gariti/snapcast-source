# Reflection on the hidden Bluetooth battery getter is guarded and optional.
-dontwarn android.bluetooth.**
# Keep the app's services and receivers resolvable by the manifest.
-keep class com.lattice.app.** extends android.app.Service { *; }
-keep class com.lattice.app.** extends android.content.BroadcastReceiver { *; }
# JTransforms (jlargearrays) references a JDK-internal class that does not exist on Android; never reached.
-dontwarn sun.misc.Cleaner
-dontwarn pl.edu.icm.jlargearrays.**

# Todo widget: Glance instantiates action callbacks and WorkManager workers by class name.
-keep class com.lattice.app.todo.ToggleTodo { <init>(); }
-keep class com.lattice.app.todo.TodoSyncWorker { <init>(android.content.Context, androidx.work.WorkerParameters); }
