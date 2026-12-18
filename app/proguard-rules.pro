# Keep BuildForge models and entry points
-keep class com.buildforge.app.model.** { *; }
-keep class com.buildforge.app.MainActivity { *; }
-keep class com.buildforge.app.service.BuildWatchService { *; }
-keep class com.buildforge.app.service.InstallResultReceiver { *; }

# Keep org.json classes used in GitHub API parsing
-dontwarn org.json.**
