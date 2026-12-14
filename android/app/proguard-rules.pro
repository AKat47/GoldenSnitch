# Library consumer rules (Compose, WorkManager, coroutines) cover what the app needs.
# Keep worker class names stable for WorkManager's persisted work specs.
-keep class com.akat47.goldensnitch.work.** { *; }
