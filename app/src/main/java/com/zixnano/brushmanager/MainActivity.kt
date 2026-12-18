package com.zixnano.brushmanager

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.*
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase

private const val DB_NAME = "brushes.sqlite3"
private const val MAX_DB_BYTES = 256L * 1024 * 1024
private val SIDEcars = listOf("brushes.sqlite3-wal", "brushes.sqlite3-shm", "brushes.sqlite3-journal")

class MainActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("manager", MODE_PRIVATE) }
    // Observable copy of the saved folder so the UI recomposes after choose/disconnect.
    private var folderUriState by mutableStateOf<String?>(null)
    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            prefs.edit().putString("folder", uri.toString()).apply()
            folderUriState = uri.toString()
        }
    }

    private var safeUriState by mutableStateOf<String?>(null)
    private val safePicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            prefs.edit().putString("safe", uri.toString()).apply()
            safeUriState = uri.toString()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        folderUriState = prefs.getString("folder", null)
        safeUriState = prefs.getString("safe", null)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme())
                darkColorScheme(primary = Color(0xFFCDB7FF), secondary = Color(0xFFFFC857))
            else lightColorScheme(primary = Color(0xFF5B3E96), secondary = Color(0xFFB07A00))) {
                Surface(Modifier.fillMaxSize()) {
                    ManagerScreen(
                        folderUri = folderUriState,
                        safeUri = safeUriState,
                        onChooseSafe = { safePicker.launch(null) },
                        onForgetSafe = { prefs.edit().remove("safe").apply(); safeUriState = null },
                        onChooseFolder = { folderPicker.launch(null) },
                        onForgetFolder = { prefs.edit().remove("folder").apply(); folderUriState = null },
                        backupDir = File(filesDir, "restore-points")
                    )
                }
            }
        }
    }
}

data class BackupEntry(val file: File, val label: String)

@Composable
fun ManagerScreen(folderUri: String?, safeUri: String?, onChooseSafe: () -> Unit, onForgetSafe: () -> Unit, onChooseFolder: () -> Unit, onForgetFolder: () -> Unit, backupDir: File) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("Connect SketchBook's .DATABASE folder. Close SketchBook before every operation.") }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Pair<String, () -> Any>?>(null) }
    pending?.let { (message, action) ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Are you sure?") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { pending = null; action() }) { Text("Yes, continue") } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } }
        )
    }
    var backups by remember { mutableStateOf(listOf<BackupEntry>()) }
    fun refresh() {
        backupDir.mkdirs()
        backups = backupDir.listFiles()?.filter { it.extension == "zip" }?.sortedByDescending { it.lastModified() }
            ?.map { BackupEntry(it, it.nameWithoutExtension) } ?: emptyList()
    }
    LaunchedEffect(Unit) { refresh() }
    var folder by remember { mutableStateOf<DocumentFile?>(null) }
    var folderName by remember { mutableStateOf<String?>(null) }
    var valid by remember { mutableStateOf(false) }
    // SAF queries are IPC calls to the document provider: keep them off the main thread.
    var safe by remember { mutableStateOf<DocumentFile?>(null) }
    var safeName by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(safeUri, busy) {
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val f = safeUri?.let { DocumentFile.fromTreeUri(context, Uri.parse(it)) }
                if (f != null && f.isDirectory && f.canWrite()) Pair(f, f.name) else Pair(null, null)
            }.getOrDefault(Pair(null, null))
        }
        safe = result.first; safeName = result.second
    }
    LaunchedEffect(folderUri, busy) {
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val f = folderUri?.let { DocumentFile.fromTreeUri(context, Uri.parse(it)) }
                val ok = f != null && f.isDirectory && f.findFile(DB_NAME)?.isFile == true
                Triple(f, f?.name, ok)
            }.getOrDefault(Triple(null, null, false))
        }
        folder = result.first; folderName = result.second; valid = result.third
    }

    // One scrolling list for the whole screen so nothing is cut off on small or landscape screens.
    LazyColumn(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      item { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Image(painterResource(R.drawable.ic_brush), contentDescription = "Brush Manager icon", modifier = Modifier.size(48.dp))
            Column {
                Text("SketchBook Brush Manager", style = MaterialTheme.typography.headlineSmall)
                Text("Recovery-first companion for SketchBook 3.7.5")
            }
        }
        Card { Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (valid) "Database folder connected" else "Database folder not connected", style = MaterialTheme.typography.titleMedium)
            Text(folderName ?: "Select Autodesk/SketchBook3/.DATABASE")
            Button(onClick = onChooseFolder, enabled = !busy) { Text("Choose .DATABASE folder") }
            if (folderUri != null) TextButton(onClick = onForgetFolder, enabled = !busy) { Text("Disconnect") }
        } }
        Card { Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (safe != null) "Safe backup folder connected" else "Safe backup folder not connected", style = MaterialTheme.typography.titleMedium)
            Text(safeName ?: "Pick a folder on an SD card or in Documents. Every restore point is copied there and verified.")
            Button(onClick = onChooseSafe, enabled = !busy) { Text("Choose safe backup folder") }
            if (safeUri != null) TextButton(onClick = onForgetSafe, enabled = !busy) { Text("Disconnect safe folder") }
        } }
        Card { Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Before you continue", style = MaterialTheme.typography.titleMedium)
            Text("1. Force-stop SketchBook and make sure it is not open.")
            Text("2. Keep a separate copy of the whole .DATABASE folder on another device or SD card.")
            Text("3. Do not interrupt a backup or restore.")
            Text("Brush import is experimental: the only installable brush is the built-in Z1 test brush. A verified restore point is made automatically first, and any failure rolls back.")
        } }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = valid && !busy, onClick = { pending = "SketchBook must be force-stopped. A verified restore point is made first, then the Z1 test brush is added to your brush library." to {
                busy = true
                scope.launch {
                    status = runCatching { withContext(Dispatchers.IO + NonCancellable) { BackupEngine.installZ1(context, folder!!, backupDir) } }
                        .fold({ it }, { if (it is CancellationException) throw it; "Z1 install failed safely: ${it.message}" })
                    busy = false; refresh()
                }
            } }) { Text("Add Z1 test brush") }
            Button(enabled = valid && !busy, onClick = {
                busy = true
                scope.launch {
                    status = runCatching { withContext(Dispatchers.IO + NonCancellable) {
                        val zip = BackupEngine.create(context, folder!!, backupDir)
                        val note = safe?.let { sf ->
                            runCatching { BackupEngine.copyToSafe(context, sf, folder!!, zip, true) }
                                .fold({ "Verified copy saved to \"$it\" (zip plus raw brush files)." }, { "SAFE COPY FAILED: ${it.message}" })
                        } ?: "No safe folder chosen: this restore point only exists inside this app and is deleted if the app is uninstalled."
                        zip to note
                    } }
                        .fold({ "Verified restore point created: ${it.first.name}. ${it.second}" }, { if (it is CancellationException) throw it; "Backup failed safely: ${it.message}" })
                    busy = false; refresh()
                }
            }) { Text("Create restore point") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(status, style = MaterialTheme.typography.bodyMedium)
        Text("Restore point history (${backups.size})", style = MaterialTheme.typography.titleMedium)
      } }
            items(backups, key = { it.file.name }) { entry ->
                Card { Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(entry.label, style = MaterialTheme.typography.titleSmall)
                    Text("${entry.file.length() / 1024} KB · ${Date(entry.file.lastModified())}")
                    Button(enabled = valid && safe != null && !busy, onClick = {
                        busy = true
                        scope.launch {
                            status = runCatching { withContext(Dispatchers.IO + NonCancellable) { BackupEngine.copyToSafe(context, safe!!, folder!!, entry.file, false) } }
                                .fold({ "Verified copy of ${entry.label} saved to \"$it\"." }, { if (it is CancellationException) throw it; "SAFE COPY FAILED: ${it.message}" })
                            busy = false; refresh()
                        }
                    }) { Text("Copy to safe folder") }
                    Button(enabled = valid && !busy, onClick = { pending = "This replaces your current SketchBook brush library with ${entry.label}. SketchBook must be force-stopped. A recovery point of your current library is made first." to {
                        busy = true
                        scope.launch {
                            status = runCatching { withContext(Dispatchers.IO + NonCancellable) { BackupEngine.restore(context, folder!!, entry.file, backupDir) } }
                                .fold({ "Restore written and read-back verified. Reopen SketchBook and inspect the brush library." }, { if (it is CancellationException) throw it; "Restore failed or rolled back: ${it.message}" })
                            busy = false; refresh()
                        }
                    } }) { Text("Restore this point") }
                } }
            }
    }
}

/** Recovery implementation: stage and verify before touching the live file; never delete the live DB first. */
object BackupEngine {
    fun create(context: Context, folder: DocumentFile, backupDir: File): File {
        check(folder.findFile(DB_NAME)?.isFile == true) { "brushes.sqlite3 not found" }
        backupDir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
        val dbSize = folder.findFile(DB_NAME)?.length() ?: 0L
        check(dbSize in 1..MAX_DB_BYTES) { "Database size is unexpected ($dbSize bytes)" }
        check(context.cacheDir.usableSpace > dbSize * 4 + 16L * 1024 * 1024 && backupDir.usableSpace > dbSize * 2) { "Not enough free storage for a safe backup" }
        val work = File(context.cacheDir, "snapshot-$stamp").apply { mkdirs() }
        try {
            val before = fingerprintSet(context, folder)
            copyDocument(context, folder, DB_NAME, File(work, DB_NAME))
            SIDEcars.forEach { name -> folder.findFile(name)?.takeIf { it.isFile }?.let { copyUri(context, it.uri, File(work, name)) } }
            val after = fingerprintSet(context, folder)
            check(before == after) { "Database files changed during backup. Close SketchBook and retry." }
            // Providers often report lastModified=0, so also re-read each file and compare content hashes.
            (listOf(DB_NAME) + SIDEcars).forEach { name ->
                val copy = File(work, name)
                val doc = folder.findFile(name)
                if (copy.isFile && doc != null) {
                    check(sha256Uri(context, doc.uri) == sha256(copy)) { "$name changed during backup. Close SketchBook and retry." }
                }
            }

            val localDb = File(work, DB_NAME)
            val sql = SQLiteDatabase.openDatabase(localDb.absolutePath, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
            try {
                validateSketchBookSchema(sql)
                sql.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { c ->
                    check(c.moveToFirst() && c.getInt(0) == 0) { "SQLite could not checkpoint the copied WAL cleanly" }
                }
                sql.rawQuery("PRAGMA integrity_check", null).use { c -> check(c.moveToFirst() && c.getString(0) == "ok") { "SQLite integrity check failed" } }
            } finally { sql.close() }

            // Opening/checkpointing the local snapshot folds recoverable WAL content into the main DB.
            val out = File(backupDir, "SketchBook-$stamp.zip")
            val hash = sha256(localDb)
            ZipOutputStream(BufferedOutputStream(FileOutputStream(out))).use { zip ->
                zip.putNextEntry(ZipEntry(DB_NAME)); localDb.inputStream().buffered().use { it.copyTo(zip) }; zip.closeEntry()
                val metadata = "format=SBM-RESTORE-1\ncreated=$stamp\ndatabase=$DB_NAME\nsha256=$hash\n" +
                    "Brush=${tableCount(localDb, "Brush")}\nBrushFactoryDefaults=${tableCount(localDb, "BrushFactoryDefaults")}\n"
                zip.putNextEntry(ZipEntry("manifest.txt")); zip.write(metadata.toByteArray(Charsets.UTF_8)); zip.closeEntry()
            }
            verifyArchive(context, out)
            return out
        } finally { work.deleteRecursively() }
    }

    fun restore(context: Context, folder: DocumentFile, archive: File, backupDir: File) {
        verifyArchive(context, archive)
        val live = folder.findFile(DB_NAME) ?: error("Live database not found")
        // First make and verify a pre-restore recovery point. This remains available even if later writes fail.
        val emergency = create(context, folder, backupDir)
        val stage = File(context.cacheDir, "restore-stage-${System.nanoTime()}.sqlite3")
        val readback = File(context.cacheDir, "restore-readback-${System.nanoTime()}.sqlite3")
        try {
            extractDatabase(archive, stage)
            validateLocalDatabase(stage)
            // Fail closed: stale journal/WAL files must be gone BEFORE the live file changes,
            // otherwise SQLite could replay them onto the restored database.
            removeSidecars(folder)
            writeUri(context, live.uri, stage)
            copyUri(context, live.uri, readback)
            validateLocalDatabase(readback)
            check(sha256(stage) == sha256(readback)) { "Read-back differs from staged restore" }
            // Remove stale sidecars only after the verified main DB is in place; SketchBook must be closed.
            SIDEcars.forEach { name -> folder.findFile(name)?.let { check(it.delete()) { "Could not remove stale $name; restore is verified but sidecar cleanup needs attention" } } }
        } catch (failure: Throwable) {
            // Best-effort automatic rollback from the verified emergency archive.
            try {
                val rollback = File(context.cacheDir, "rollback-${System.nanoTime()}.sqlite3")
                extractDatabase(emergency, rollback)
                removeSidecars(folder)
                writeUri(context, live.uri, rollback)
                val verify = File(context.cacheDir, "rollback-check-${System.nanoTime()}.sqlite3")
                copyUri(context, live.uri, verify)
                validateLocalDatabase(verify)
                check(sha256(rollback) == sha256(verify)) { "Rollback read-back mismatch" }
                rollback.delete(); verify.delete()
            } catch (rollbackFailure: Throwable) {
                throw IllegalStateException("Restore failed (${failure.message}). AUTOMATIC ROLLBACK ALSO FAILED (${rollbackFailure.message}). Keep SketchBook closed. Emergency restore point: ${emergency.name}", rollbackFailure)
            }
            throw IllegalStateException("Restore failed; previous database was automatically restored. Recovery point: ${emergency.name}. Cause: ${failure.message}", failure)
        } finally { stage.delete(); readback.delete() }
    }

    /**
     * Experimental importer, first target: a brush named Z1. Clones the Pencils_Hard rows (active and factory-default
     * tables) under a new UUID, adds a distinctive thumbnail and one Basic-set mapping, then installs the patched
     * database through the normal verified restore path (emergency restore point, read-back check, automatic rollback).
     */
    fun installZ1(context: Context, folder: DocumentFile, backupDir: File): String {
        val untouched = create(context, folder, backupDir) // verified recovery point of the library before any change
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
        val patched = File(context.cacheDir, "z1-patch-$stamp.sqlite3")
        val archive = File(backupDir, "SketchBook-Z1-patched-$stamp.zip")
        try {
            extractDatabase(untouched, patched)
            val thumb = context.resources.openRawResource(R.raw.z1_thumb).use { it.readBytes() }
            val thumb2 = context.resources.openRawResource(R.raw.z1_thumb2x).use { it.readBytes() }
            val uuid = java.util.UUID.randomUUID().toString().replace("-", "").uppercase(Locale.US)
            val db = SQLiteDatabase.openDatabase(patched.absolutePath, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
            try {
                db.beginTransaction()
                try {
                    check(DatabaseUtils.longForQuery(db, "SELECT COUNT(*) FROM Brush WHERE internalName='Z1'", null) == 0L) { "Z1 is already installed" }
                    val brushBefore = DatabaseUtils.longForQuery(db, "SELECT COUNT(*) FROM Brush", null)
                    val factoryBefore = DatabaseUtils.longForQuery(db, "SELECT COUNT(*) FROM BrushFactoryDefaults", null)
                    val mapBefore = DatabaseUtils.longForQuery(db, "SELECT COUNT(*) FROM Brush_BrushSet_Map", null)
                    cloneBrushRow(db, "Brush", uuid, thumb, thumb2)
                    cloneBrushRow(db, "BrushFactoryDefaults", uuid, thumb, thumb2)
                    val setUuid = DatabaseUtils.stringForQuery(db, "SELECT uuid FROM BrushSet WHERE name='Basic'", null)
                    val nextIndex = DatabaseUtils.longForQuery(db, "SELECT COALESCE(MAX(setIndex),0)+1 FROM Brush_BrushSet_Map WHERE setUUID=?", arrayOf(setUuid))
                    db.execSQL("INSERT INTO Brush_BrushSet_Map (brushUUID, setUUID, setIndex) VALUES (?,?,?)", arrayOf<Any>(uuid, setUuid, nextIndex))
                    check(DatabaseUtils.longForQuery(db, "SELECT COUNT(*) FROM Brush", null) == brushBefore + 1) { "Brush row count wrong after insert" }
                    check(DatabaseUtils.longForQuery(db, "SELECT COUNT(*) FROM BrushFactoryDefaults", null) == factoryBefore + 1) { "Factory row count wrong after insert" }
                    check(DatabaseUtils.longForQuery(db, "SELECT COUNT(*) FROM Brush_BrushSet_Map", null) == mapBefore + 1) { "Mapping count wrong after insert" }
                    check(DatabaseUtils.longForQuery(db, "SELECT COUNT(*) FROM Brush WHERE uuid=?", arrayOf(uuid)) == 1L) { "Z1 uuid not unique" }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            } finally { db.close() }
            validateLocalDatabase(patched)
            packArchive(patched, archive, stamp)
            verifyArchive(context, archive)
            restore(context, folder, archive, backupDir)
            return "Z1 added and read-back verified. Reopen SketchBook and look at the end of the Basic brush set for a purple Z1 brush. Undo anytime by restoring \"${untouched.nameWithoutExtension}\"."
        } finally { patched.delete() }
    }

    private fun cloneBrushRow(db: SQLiteDatabase, table: String, uuid: String, thumb: ByteArray, thumb2: ByteArray) {
        val cols = mutableListOf<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { c -> while (c.moveToNext()) cols.add(c.getString(1)) }
        val skip = setOf("id", "uuid", "internalName", "thumbnail", "thumbnail2x")
        val list = cols.filter { it !in skip }.joinToString(",") { "`$it`" }
        check(DatabaseUtils.longForQuery(db, "SELECT COUNT(*) FROM $table WHERE internalName='Pencils_Hard'", null) == 1L) { "Template brush not found in $table" }
        db.execSQL(
            "INSERT INTO $table (uuid, internalName, thumbnail, thumbnail2x, $list) SELECT ?, 'Z1', ?, ?, $list FROM $table WHERE internalName='Pencils_Hard'",
            arrayOf<Any>(uuid, thumb, thumb2)
        )
    }

    private fun packArchive(localDb: File, out: File, stamp: String) {
        val hash = sha256(localDb)
        ZipOutputStream(BufferedOutputStream(FileOutputStream(out))).use { zip ->
            zip.putNextEntry(ZipEntry(DB_NAME)); localDb.inputStream().buffered().use { it.copyTo(zip) }; zip.closeEntry()
            val metadata = "format=SBM-RESTORE-1\ncreated=$stamp\ndatabase=$DB_NAME\nsha256=$hash\n" +
                "Brush=${tableCount(localDb, "Brush")}\nBrushFactoryDefaults=${tableCount(localDb, "BrushFactoryDefaults")}\n"
            zip.putNextEntry(ZipEntry("manifest.txt")); zip.write(metadata.toByteArray(Charsets.UTF_8)); zip.closeEntry()
        }
    }

    /** Copies a restore point (and optionally the exact raw brush files) to the user's safe folder and verifies by re-reading. */
    fun copyToSafe(context: Context, safeTree: DocumentFile, source: DocumentFile, zip: File, includeRaw: Boolean): String {
        check(safeTree.isDirectory && safeTree.canWrite()) { "Safe folder is not writable" }
        check(safeTree.uri != source.uri) { "Safe folder must not be the SketchBook .DATABASE folder" }
        val zipHash = sha256(zip)
        val zdoc = safeTree.createFile("application/zip", zip.name) ?: error("Could not create a file in the safe folder")
        try {
            writeUri(context, zdoc.uri, zip)
            check(sha256Uri(context, zdoc.uri) == zipHash) { "Safe copy of ${zip.name} did not verify" }
        } catch (e: Throwable) { zdoc.delete(); throw e }
        if (includeRaw) {
            val stamp = zip.nameWithoutExtension.removePrefix("SketchBook-")
            val dir = safeTree.createDirectory("raw-$stamp") ?: error("Could not create raw copy folder in the safe folder")
            (listOf(DB_NAME) + SIDEcars + "brushes.bin").forEach { name ->
                val src = source.findFile(name)?.takeIf { it.isFile } ?: return@forEach
                val want = sha256Uri(context, src.uri)
                val dst = dir.createFile("application/octet-stream", name) ?: error("Could not create $name in the safe folder")
                context.contentResolver.openInputStream(src.uri)?.use { input ->
                    context.contentResolver.openOutputStream(dst.uri, "wt")?.use { out -> input.copyTo(out); out.flush() }
                        ?: error("Cannot write $name to the safe folder")
                } ?: error("Cannot read $name")
                check(sha256Uri(context, dst.uri) == want) { "Raw copy of $name did not verify" }
            }
        }
        return safeTree.name ?: "safe folder"
    }

    private fun removeSidecars(folder: DocumentFile) {
        SIDEcars.forEach { name ->
            folder.findFile(name)?.let { check(it.delete()) { "Could not remove $name; refusing to write the database" } }
        }
        SIDEcars.forEach { name -> check(folder.findFile(name) == null) { "$name still present after delete; refusing to write the database" } }
    }

    private fun validateArchive(context: Context, archive: File) { verifyArchive(context, archive) }
    private fun verifyArchive(context: Context, archive: File) {
        check(archive.isFile && archive.length() > 1000) { "Restore point is missing or too small" }
        val payload = File(context.cacheDir, "archive-check-${System.nanoTime()}.sqlite3")
        try {
            val manifest = ZipFile(archive).use { zip ->
                val entry = zip.getEntry(DB_NAME) ?: error("Not a supported restore point")
                val mf = zip.getEntry("manifest.txt") ?: error("Restore point manifest missing")
                zip.getInputStream(entry).use { input -> payload.outputStream().use { copyBounded(input, it) } }
                zip.getInputStream(mf).bufferedReader().use { it.readText() }
            }
            check(manifest.contains("format=SBM-RESTORE-1")) { "Unsupported backup format" }
            check(manifest.contains("sha256=${sha256(payload)}")) { "Backup checksum mismatch" }
            validateLocalDatabase(payload)
        } finally { payload.delete() }
    }

    private fun extractDatabase(archive: File, output: File) {
        ZipFile(archive).use { zip ->
            val entry = zip.getEntry(DB_NAME) ?: error("Database payload missing")
            zip.getInputStream(entry).use { input -> output.outputStream().use { copyBounded(input, it) } }
        }
    }
    private fun validateLocalDatabase(file: File) {
        val db = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
        try {
            validateSketchBookSchema(db)
            db.rawQuery("PRAGMA integrity_check", null).use { c -> check(c.moveToFirst() && c.getString(0) == "ok") { "SQLite integrity check failed" } }
        } finally { db.close() }
    }
    private fun validateSketchBookSchema(db: SQLiteDatabase) {
        val required = setOf("Brush", "BrushFactoryDefaults", "BrushSet", "Brush_BrushSet_Map", "BrushFavorites")
        val found = mutableSetOf<String>()
        db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c -> while (c.moveToNext()) found.add(c.getString(0)) }
        check(found.containsAll(required)) { "This is not the expected SketchBook brush database (missing ${required - found})" }
        check(db.rawQuery("SELECT COUNT(*) FROM Brush", null).use { it.moveToFirst() && it.getInt(0) > 0 }) { "Brush table is empty" }
    }
    private fun tableCount(file: File, table: String): Int {
        val db = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
        return try { db.rawQuery("SELECT COUNT(*) FROM `$table`", null).use { it.moveToFirst(); it.getInt(0) } } finally { db.close() }
    }
    private fun fingerprintSet(context: Context, folder: DocumentFile): Map<String, String> {
        return (listOf(DB_NAME) + SIDEcars).associateWith { name ->
            val doc = folder.findFile(name) ?: return@associateWith "missing"
            "${doc.length()}:${doc.lastModified()}"
        }
    }
    private fun copyDocument(context: Context, folder: DocumentFile, name: String, target: File) {
        val doc = folder.findFile(name) ?: error("$name not found")
        copyUri(context, doc.uri, target)
    }
    private fun copyUri(context: Context, uri: Uri, target: File) {
        context.contentResolver.openInputStream(uri)?.use { input -> target.outputStream().buffered().use { input.copyTo(it) } }
            ?: error("Cannot read document: $uri")
    }
    private fun writeUri(context: Context, uri: Uri, source: File) {
        context.contentResolver.openOutputStream(uri, "wt")?.use { output -> source.inputStream().buffered().use { it.copyTo(output) }; output.flush() }
            ?: error("Cannot write document: $uri")
    }
    private fun copyBounded(input: InputStream, output: OutputStream) {
        val buf = ByteArray(64 * 1024); var total = 0L
        while (true) {
            val n = input.read(buf); if (n < 0) break
            total += n; check(total <= MAX_DB_BYTES) { "Archive payload is larger than the allowed maximum" }
            output.write(buf, 0, n)
        }
    }
    private fun sha256Uri(context: Context, uri: Uri): String {
        val digest = MessageDigest.getInstance("SHA-256")
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; digest.update(buf, 0, n) }
        } ?: error("Cannot read document: $uri")
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input -> val buf = ByteArray(64 * 1024); while (true) { val n = input.read(buf); if (n < 0) break; digest.update(buf, 0, n) } }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
