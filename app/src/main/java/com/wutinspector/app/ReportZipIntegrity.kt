package com.wutinspector.app

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

internal const val MAX_REPORT_ZIP_BYTES = 52L * 1024 * 1024

internal object ReportZipIntegrity {
    private val digestPattern = Regex("([0-9a-f]{64})  ([A-Za-z0-9_./-]{1,128})")
    private fun safeName(name: String): Boolean = name.length <= 128 && name.matches(Regex("[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*")) &&
        name.split('/').none { it == "." || it == ".." }

    /** Check bounded entries, full payload digests, missing/duplicate files and manifest presence. */
    fun verify(file: File) {
        require(file.length() in 1..MAX_REPORT_ZIP_BYTES)
        ZipFile(file).use { zip ->
            require(zip.size() in 3..64) { "Unexpected report ZIP entries" }
            val entries = linkedMapOf<String, java.util.zip.ZipEntry>()
            val iter = zip.entries()
            while (iter.hasMoreElements()) {
                val e = iter.nextElement()
                require(!e.isDirectory && safeName(e.name) && entries.put(e.name, e) == null) { "Unsafe or duplicate ZIP entry" }
                require(e.size >= 0)
            }
            val checks = entries.remove("checksums.sha256") ?: error("Missing checksums")
            require(checks.size in 1..16384)
            val bytes = zip.getInputStream(checks).use { input ->
                java.io.ByteArrayOutputStream().also { copyLimited(input, it, 16384) }.toByteArray()
            }
            val expected = linkedMapOf<String, String>()
            bytes.toString(Charsets.UTF_8).lineSequence().filter { it.isNotEmpty() }.forEach { line ->
                val match = digestPattern.matchEntire(line) ?: error("Invalid checksums")
                val (digest, name) = match.destructured
                require(safeName(name) && expected.put(name, digest) == null)
            }
            require(entries.keys == expected.keys && "manifest.json" in entries) { "ZIP entry/checksum mismatch" }
            var total = 0L
            entries.forEach { (name, entry) ->
                checkCancelled()
                total += entry.size
                require(total <= 50L * 1024 * 1024) { "Report exceeds uncompressed limit" }
                val digest = zip.getInputStream(entry).use { hashLimited(it, entry.size) }
                check(digest == expected[name]) { "ZIP checksum mismatch: $name" }
            }
        }
    }
}

internal fun copyLimited(input: InputStream, out: OutputStream, max: Long): Long {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        checkCancelled()
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        require(total <= max) { "Report exceeds size limit" }
        out.write(buffer, 0, read)
    }
    return total
}

internal fun hashLimited(input: InputStream, max: Long): String {
    val digest = MessageDigest.getInstance("SHA-256")
    copyLimited(input, object : OutputStream() {
        override fun write(b: Int) = digest.update(b.toByte())
        override fun write(b: ByteArray, off: Int, len: Int) = digest.update(b, off, len)
    }, max)
    return digestHex(digest.digest())
}
