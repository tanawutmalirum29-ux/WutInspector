package com.wutinspector.app

import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.time.Instant
import java.util.UUID

/** App-private, bounded, restart-safe last report. No APK bytes or unsanitized extra data. */
internal class LocalReportStore(context: Context) {
    private val directory = File(context.applicationContext.filesDir, "report_state")
    private val atomic = AtomicFile(File(directory, "last.json"))

    fun save(report: Report) = synchronized(reportLock) {
        require(safeIdentifier(report.target.optString("package")) != null) { "Invalid package" }
        Instant.parse(report.timestamp)
        val json = JSONObject()
            .put("schemaVersion", 1)
            .put("timestamp", report.timestamp)
            .put("target", report.target)
            .put("files", report.files)
            .put("capabilities", report.capabilities)
            .put("limitations", org.json.JSONArray(report.limitations))
        val data = json.toString().toByteArray(Charsets.UTF_8)
        require(data.size <= MAX_STATE_BYTES) { "Report is too large to keep locally" }
        checkCancelled()
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create report directory" }
        val stream = atomic.startWrite()
        try {
            stream.write(data)
            checkCancelled()
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            throw e
        }
        // AtomicFile may log a failed rename rather than throwing on some Android
        // versions; confirm the committed bytes match before claiming success.
        check(atomic.openRead().use { hashLimited(it, MAX_STATE_BYTES.toLong()) } == sha256(data)) {
            "Could not commit report locally"
        }
    }

    fun load(): Report? = synchronized(reportLock) {
        runCatching {
            val bytes = atomic.openRead().use { input ->
                val output = java.io.ByteArrayOutputStream()
                copyLimited(input, output, MAX_STATE_BYTES.toLong())
                output.toByteArray()
            }
            val json = JSONObject(bytes.toString(Charsets.UTF_8))
            require(json.getInt("schemaVersion") == 1)
            val target = json.getJSONObject("target")
            require(safeIdentifier(target.optString("package")) != null)
            val timestamp = json.getString("timestamp")
            Instant.parse(timestamp)
            val limits = json.getJSONArray("limitations")
            require(limits.length() <= 1000)
            Report(target, json.getJSONArray("files"), json.getJSONObject("capabilities"),
                (0 until limits.length()).map { limits.getString(it) }, timestamp)
        }.getOrNull()
    }

    fun clear() = synchronized(reportLock) { atomic.delete() }

    companion object {
        private val reportLock = Any()
        private const val MAX_STATE_BYTES = 32 * 1024 * 1024
    }
}

/** Durable prepared ZIP or text report. A file is only visible after writing and validation succeed. */
internal data class PreparedReport internal constructor(val file: File) {
    val name: String get() = file.name
    val displayName: String get() = name
    val size: Long get() = file.length()
    val mimeType: String get() = LocalReportExport.mimeType(file)
}

internal class LocalReportExport(context: Context) {
    private val appContext = context.applicationContext
    private val directory = exportDirectory(appContext)

    fun prepare(
        report: Report, level: ReportLevel = ReportLevel.DEVELOPER, session: String? = null
    ): PreparedReport = prepareFile("zip") { stream ->
        // StudioExport closes its ZipOutputStream; keep the file stream alive for fd.sync.
        val sink = object : OutputStream() {
            override fun write(b: Int) = stream.write(b)
            override fun write(b: ByteArray, off: Int, len: Int) = stream.write(b, off, len)
            override fun flush() = stream.flush()
            override fun close() = stream.flush()
        }
        StudioExport.write(report, level, sink, session)
    }

    /** Compact bounded UTF-8 report for upload to text-only chat clients. */
    fun prepareText(report: Report, session: String? = null): PreparedReport =
        prepareFile("txt") { stream -> ReportTextExport.write(report, stream, session) }

    private fun prepareFile(extension: String, write: (FileOutputStream) -> Unit): PreparedReport = synchronized(exportLock) {
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create export directory" }
        // There is exactly one writer in this app process; an incomplete temp from
        // a previously terminated process must not consume storage indefinitely.
        directory.listFiles()?.filter { it.name.startsWith("prepare-") && it.name.endsWith(".tmp") }
            ?.forEach { it.delete() }
        val filename = "WutInspector-${System.currentTimeMillis()}-${UUID.randomUUID().toString().replace("-", "")}.$extension"
        val target = File(directory, filename)
        val temp = File.createTempFile("prepare-", ".tmp", directory)
        try {
            FileOutputStream(temp).use { stream ->
                write(stream)
                stream.fd.sync()
            }
            checkCancelled()
            verify(temp, extension)
            check(temp.renameTo(target)) { "Cannot publish verified report" }
            prune(target)
            PreparedReport(target)
        } finally { temp.delete() }
    }

    /** Latest integrity-checked ZIP (existing API). Call from a background thread. */
    fun latest(): PreparedReport? = latestOf("zip")

    /** Latest integrity-checked text report. Call from a background thread. */
    fun latestText(): PreparedReport? = latestOf("txt")

    private fun latestOf(extension: String): PreparedReport? = synchronized(exportLock) {
        files().filter { it.extension == extension }.sortedByDescending { it.lastModified() }.firstOrNull {
            checkCancelled()
            try { verify(it, extension); true }
            catch (e: InterruptedException) { throw e }
            catch (_: Exception) { false }
        }?.let { PreparedReport(it) }
    }

    /**
     * Copy to Android Downloads/WutInspector without SAF or storage permission on API 29+.
     * Returns null on older Android; callers should use shareIntent or an explicit SAF save.
     * Throws on failure (the prepared internal ZIP remains available for sharing/retry).
     */
    fun publish(prepared: PreparedReport): Uri? {
        val file = checkedFile(prepared)
        if (Build.VERSION.SDK_INT < 29) return null
        val resolver = appContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType(file))
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/WutInspector")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("Cannot create Downloads entry")
        var complete = false
        try {
            val expected = file.inputStream().use { hashLimited(it, maxBytes(file)) }
            val count = file.inputStream().use { from ->
                requireNotNull(resolver.openOutputStream(uri, "w")).use { to -> copyLimited(from, to, maxBytes(file)) }
            }
            check(count == file.length()) { "Incomplete Downloads copy" }
            val actual = requireNotNull(resolver.openInputStream(uri)).use { hashLimited(it, maxBytes(file)) }
            check(expected == actual) { "Downloads copy failed verification" }
            val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            check(resolver.update(uri, ready, null, null) == 1) { "Cannot finalize Downloads entry" }
            complete = true
            return uri
        } finally {
            if (!complete) runCatching { resolver.delete(uri, null, null) }
        }
    }

    /** Optional SAF fallback: copy the already-completed, verified archive to a selected destination. */
    fun copyTo(prepared: PreparedReport, uri: Uri) {
        val file = checkedFile(prepared)
        require(uri.scheme == "content") { "Invalid destination" }
        val count = file.inputStream().use { from ->
            requireNotNull(appContext.contentResolver.openOutputStream(uri, "wt")).use { to -> copyLimited(from, to, maxBytes(file)) }
        }
        check(count == file.length()) { "Incomplete report copy" }
    }

    fun uri(prepared: PreparedReport): Uri = Uri.Builder()
        .scheme("content").authority(appContext.packageName + ".reports")
        .appendPath("report").appendPath(checkedFile(prepared).name).build()

    fun shareIntent(prepared: PreparedReport): Intent {
        val uri = uri(prepared)
        return Intent(Intent.ACTION_SEND).apply {
            type = prepared.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(appContext.contentResolver, "WutInspector report", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun checkedFile(prepared: PreparedReport): File {
        val actual = safeFile(appContext, prepared.file.name)
        require(actual.canonicalFile == prepared.file.canonicalFile) { "Invalid prepared report" }
        return actual
    }

    private fun files(): List<File> = directory.listFiles()?.mapNotNull { file ->
        runCatching { safeFile(appContext, file.name) }.getOrNull()
    }.orEmpty()

    private fun prune(keep: File) {
        // Preserve several recent archives so existing share grants remain usable.
        var retained = 1
        var bytes = keep.length()
        files().filter { it.canonicalFile != keep.canonicalFile }.sortedByDescending { it.lastModified() }.forEach { file ->
            if (retained >= 8 || bytes + file.length() > 160L * 1024 * 1024) file.delete()
            else { retained++; bytes += file.length() }
        }
        directory.listFiles()?.filter {
            it.name.startsWith("prepare-") && it.name.endsWith(".tmp") &&
                System.currentTimeMillis() - it.lastModified() > 24L * 60 * 60 * 1000
        }?.forEach { it.delete() }
    }

    companion object {
        internal const val MIME_TYPE = "application/zip"
        private val exportLock = Any()
        internal const val MAX_ZIP_BYTES = MAX_REPORT_ZIP_BYTES
        private val filenamePattern = Regex("WutInspector-[0-9]{13}-[a-f0-9]{32}\\.(?:zip|txt)")
        internal fun mimeType(file: File) = when (file.extension) {
            "zip" -> MIME_TYPE
            "txt" -> "text/plain"
            else -> error("Unknown report type")
        }
        private fun maxBytes(file: File) = when (file.extension) {
            "zip" -> MAX_ZIP_BYTES
            "txt" -> MAX_REPORT_TEXT_BYTES
            else -> error("Unknown report type")
        }
        private fun verify(file: File, extension: String) = when (extension) {
            "zip" -> ReportZipIntegrity.verify(file)
            "txt" -> ReportTextIntegrity.verify(file)
            else -> error("Unknown report type")
        }
        internal fun exportDirectory(context: Context) = File(context.filesDir, "report_exports")
        internal fun safeFile(context: Context, filename: String): File {
            require(filenamePattern.matches(filename)) { "Invalid report filename" }
            val folder = exportDirectory(context).canonicalFile
            val file = File(folder, filename)
            require(file.canonicalFile.parentFile == folder && file.canonicalFile == file.absoluteFile)
            require(file.isFile && file.length() in 1..maxBytes(file)) { "Report unavailable" }
            return file
        }
    }
}

/** Read-only provider: exposes only one named, prepared report per explicitly granted URI. */
class ReportExportProvider : ContentProvider() {
    override fun onCreate() = true
    private fun resolve(uri: Uri): File {
        val ctx = requireNotNull(context)
        require(uri.scheme == "content" && uri.authority == ctx.packageName + ".reports")
        require(uri.query == null && uri.fragment == null)
        val parts = uri.pathSegments
        require(parts.size == 2 && parts[0] == "report")
        return LocalReportExport.safeFile(ctx, parts[1])
    }

    override fun getType(uri: Uri): String {
        return LocalReportExport.mimeType(resolve(uri))
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val file = resolve(uri)
        val columns = projection?.toList()?.filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
            ?: listOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns.toTypedArray(), 1).apply {
            addRow(columns.map { if (it == OpenableColumns.DISPLAY_NAME) file.name else file.length() })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        require(mode == "r") { "Read-only reports" }
        return ParcelFileDescriptor.open(resolve(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
}
