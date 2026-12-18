# SketchBook Brush Manager — recovery-first review build

Standalone Android companion project for Autodesk SketchBook 3.7.5. It uses Android's Storage Access Framework to access the user-selected `.DATABASE` directory; it does not patch or reinstall the SketchBook APK.

## What is implemented
- Select and persist access to the SketchBook `.DATABASE` folder.
- Create timestamped ZIP restore points in app-private storage.
- Snapshot `brushes.sqlite3` and any present `-wal`, `-shm`, and rollback-journal sidecars into a private working directory before opening the local copy with SQLite.
- Check the expected SketchBook brush schema and SQLite integrity.
- Checkpoint the local snapshot and store the canonical database plus a SHA-256 manifest.
- Verify the archive checksum and database again before restore.
- Create a verified pre-restore emergency point automatically.
- Stage the restore payload, write to the existing SAF document without deleting it first, read the result back, and compare SHA-256.
- Attempt automatic rollback from the emergency point if restore fails.
- Remove stale SQLite sidecars after the main database has been verified.
- GitHub Actions workflow to compile a debug APK in the cloud and upload it as an artifact.

## Not implemented yet
- `.zbrush` package import/export and brush removal.
- Automatic detection that SketchBook is running. The user must force-stop it.
- Verified compatibility with a specific tablet, Android version, or SAF document provider.
- A signed release APK. CI currently produces a debug APK.

Brush import is intentionally disabled. The database fixture suggests a brush must have coordinated records in `Brush` and `BrushFactoryDefaults`, plus a brush-set mapping; it is not safe to assume that inserting a row alone is sufficient.

## Safety warning
This is a review build, not a certified recovery utility. Keep SketchBook force-stopped and make a separate copy of the entire `.DATABASE` folder (including `brushes.bin`) to another device or SD card before testing. Start with a duplicate database directory, not your only live copy. SAF providers differ; a provider that does not reliably truncate and read back a document must not be used for live restore.

The backup engine's local sidecar snapshot and metadata checks reduce risk but cannot prove that SketchBook was closed or prevent another process from changing files between checks. Treat any failure as a reason to stop and preserve all copies.

## Build without installing Android tools locally
1. Put this project in a GitHub repository.
2. Push to `main` or `master`, or run the `Android build` workflow manually.
3. GitHub Actions compiles `app-debug.apk` and publishes it as the artifact `sketchbook-brush-manager-debug-apk`.
4. Download the artifact from the workflow run. It is a debug-signed APK, not a Play Store release.

The project currently targets Android SDK 35, minSdk 26, AGP 8.7.3, Kotlin 2.0.21, and Gradle 8.9.

## Fixture review
The files `brushes_original.sqlite3` and `brushes_Z1_test.sqlite3` are not bundled in this source zip because they are large user-provided working fixtures. If placed one directory above this project, run:

```bash
python3 tools/verify_fixtures.py
```

This checks integrity, expected table counts, and the Z1 fixture's added active/factory rows and mapping. It does not test brush rendering in SketchBook.

## Claude review
Read `CLAUDE_REVIEW.md` and review the implementation critically. Please report any unsafe restore path before suggesting that the app be used against the live database.
