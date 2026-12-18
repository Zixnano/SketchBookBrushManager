# Claude double-check brief

Please review this project as a skeptical Android/SQLite safety reviewer. Do not assume the README is correct. Inspect every source file and report concrete defects with file/line references.

## Required review areas
1. Kotlin/Compose compilation against AGP 8.7.3, Kotlin 2.0.21, Compose BOM 2024.12.01, compileSdk 35, minSdk 26.
2. Storage Access Framework behavior on Android 10+ and especially the target tablet's document provider. Check persistable URI grants, stream truncation, read-back, file metadata, and delete behavior.
3. SQLite snapshot correctness: DB plus WAL/SHM/rollback journal copying, race detection, checkpoint return values, integrity checks, and schema validation.
4. Restore transaction safety: verify the pre-restore snapshot, staged payload, live write, read-back, sidecar cleanup, and rollback failure path. Identify any situation in which the live database can be left damaged.
5. ZIP validation, checksum handling, path traversal, malformed archives, storage exhaustion, interrupted writes, and backup retention.
6. UI state, coroutine cancellation, lifecycle behavior, error reporting, and accidental double taps.
7. Whether the app should refuse restore if any sidecar cannot be deleted or if the selected provider cannot guarantee truncation.

## Hard constraints
- Never delete the live database before a verified replacement is ready.
- Never enable brush import until restore/rollback is tested on-device.
- Never claim tablet compatibility without testing on the target device.
- Prefer fail-closed behavior over a best-effort destructive operation.
- Keep a separate full copy of the `.DATABASE` directory before any live test.

## Current known limitation
The app currently implements restore-point creation and restore only. It deliberately does NOT import `.zbrush` files yet. The fixture verifier checks the supplied Z1 database experiment, not actual runtime loading by SketchBook. Please distinguish source-level findings from tests you actually execute.
