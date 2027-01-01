# Keep the JNI bridge names intact: native code looks them up by name.
-keep class app.rarmob.nativebridge.NativeArchive { *; }
-keep interface app.rarmob.nativebridge.ExtractCallback { *; }
-keepclassmembers class * implements app.rarmob.nativebridge.ExtractCallback {
    public boolean isCancelled();
    public boolean makeDirectory(java.lang.String);
    public int openFile(java.lang.String, long);
    public void onProgress(long);
}
