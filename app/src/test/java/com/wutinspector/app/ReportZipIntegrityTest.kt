package com.wutinspector.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ReportZipIntegrityTest {
    private fun report(): Report = Report(
        JSONObject().put("package", "com.wutinspector.fixture").put("source", "installed"),
        JSONArray().put(JSONObject().put("part", "base")).put(JSONObject().put("part", "split")),
        JSONObject().put("androidApi", 35),
        listOf("Static evidence only")
    )
    @Test fun acceptsAllActualReportLevels() {
        for (level in ReportLevel.entries) {
            val output = File.createTempFile("inspector-", ".zip")
            try {
                output.outputStream().use { StudioExport.write(report(), level, it) }
                ReportZipIntegrity.verify(output)
            } finally { output.delete() }
        }
    }
    @Test fun rejectsTamperOrUnlistedFiles() {
        for ((contents, extra) in listOf("changed" to false, "original" to true)) {
            val output = File.createTempFile("tampered-", ".zip")
            try {
                val checks = sha256("original".toByteArray()) + "  manifest.json\n" +
                    sha256("summary".toByteArray()) + "  summary.md\n"
                ZipOutputStream(output.outputStream()).use { zip ->
                    fun add(name: String, content: String) {
                        zip.putNextEntry(ZipEntry(name)); zip.write(content.toByteArray()); zip.closeEntry()
                    }
                    add("manifest.json", contents); add("summary.md", "summary")
                    if (extra) add("unexpected.txt", "arbitrary extra")
                    add("checksums.sha256", checks)
                }
                assertTrue(runCatching { ReportZipIntegrity.verify(output) }.isFailure)
            } finally { output.delete() }
        }
    }
}
