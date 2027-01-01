# Keep the JNI bridge names intact: native code looks them up by name.
-keep class app.rarmob.nativebridge.NativeArchive { *; }
-keep interface app.rarmob.nativebridge.ExtractCallback { *; }
