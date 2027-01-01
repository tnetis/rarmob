# Rarmob Privacy Notes

Rarmob is designed to process archives entirely on the device.

- The app requests **no Android permissions**. In particular it has no
  `INTERNET` permission, so it cannot send data over the network.
- Files are opened only through the system document picker (SAF) after an
  explicit user selection. The app has no broad storage access.
- No accounts, analytics, advertising SDKs, crash reporters or remote logging
  are included. There is no WebView and no dynamic code loading.
- Archive contents, entry names and passwords are not written to logs.
  Passwords are held only transiently in memory (Kotlin byte/char arrays and
  native buffers), passed to the extraction engine, and wiped after use.
- No recent-files list or extraction history is persisted.
- Android cloud backup and device transfer are disabled for the app
  (`allowBackup=false`, explicit data extraction rules).
- Temporary files are not used for extraction; data is streamed directly to
  the chosen destination.
- On cancellation or failure, the app attempts to delete the output documents
  it created during that session.

If you find behavior that contradicts this document, please report it as a
security issue (see `SECURITY.md`).
