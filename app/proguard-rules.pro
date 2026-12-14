# Keep source filenames and line numbers so Diagnostics crash traces are actionable
-keepattributes SourceFile,LineNumberTable

# Keep Android entry points referenced from AndroidManifest.xml
-keep class io.github.barybht.unreel.UnreelApplication { *; }
-keep class io.github.barybht.unreel.MainActivity { *; }
-keep class io.github.barybht.unreel.storage.ExtractionForegroundService { *; }
