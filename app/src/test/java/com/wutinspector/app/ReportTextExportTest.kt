package com.wutinspector.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.ByteArrayOutputStream

class ReportTextExportTest {
    private val id = "aaaa0000-0000-0000-0000-000000000000"
    private val pkg = "com.wutinspector.fixture"
    private fun report() = Report(
        JSONObject().put("package",pkg).put("source","installed").put("versionName","1.2.3")
            .put("versionCode",123).put("permissions",JSONArray().put(JSONObject().put("name","android.permission.INTERNET").put("grant","granted")))
            .put("components",JSONArray().put(JSONObject().put("name","com.wutinspector.fixture.MainActivity").put("kind","activity").put("enabled",true).put("exported",true)))
            .put("arbitrary","secret-canary-not-exported"),
        JSONArray().put(JSONObject().put("part","base").put("bytes",1000L).put("zipEntries",15)
            .put("advancedStructure",JSONObject().put("status","completed")
                .put("dex",JSONArray().put(JSONObject().put("entry","classes.dex").put("status","observed").put("declaredClasses",2).put("declaredMethods",3)))
                .put("native",JSONArray().put(JSONObject().put("entry","lib/arm64-v8a/libfixture.so").put("status","observed").put("elfClass","ELF64"))))),
        JSONObject().put("androidApi",35).put("arbitrary","secret-canary-not-exported"),
        listOf("secret-canary-not-exported"),
        "2026-12-27T00:00:00Z"
    )
    private fun row(target: String = pkg, category: String = "device_memory") = JSONObject()
        .put("sessionId",id).put("sequence",1).put("targetPackage",target)
        .put("utc","2026-12-27T00:00:01Z").put("elapsedRealtimeMs",100).put("category",category)
        .put("details",JSONObject().put("totalBytes",4096L).put("availableBytes",2048L).put("secret","secret-canary-not-exported"))
        .toString()
    @Test fun validUtf8ReportAndSafeEvidence() {
        val file = File.createTempFile("fixture-report-", ".txt")
        try {
            file.outputStream().use { ReportTextExport.write(report(),it,row()) }
            ReportTextIntegrity.verify(file)
            val text = file.readText(Charsets.UTF_8)
            assertTrue(text.contains("Target package: $pkg"))
            assertTrue(text.contains("declared classes=2 methods=3"))
            assertTrue(text.contains("device aggregate; target attribution unknown"))
            assertTrue(text.contains("RAM totalBytes=4096 availableBytes=2048"))
            assertTrue(text.contains("Attached session events: 1"))
            assertFalse(text.contains("secret-canary-not-exported"))
            assertTrue(file.length() <= MAX_REPORT_TEXT_BYTES)

            val original = file.readText()
            file.writeText(original.replace("totalBytes=4096","totalBytes=5096"))
            assertTrue(runCatching { ReportTextIntegrity.verify(file) }.isFailure)
        } finally { file.delete() }
    }
    @Test fun sessionWithoutMatchingTargetOrNullIsExplicitlyUnknown() {
        val output = ByteArrayOutputStream()
        ReportTextExport.write(report(),output,row("com.other.package"))
        val text = output.toString(Charsets.UTF_8.name())
        assertTrue(text.contains("Session omitted"))
        assertFalse(text.contains("com.other.package"))
        assertFalse(text.contains("RAM totalBytes=4096"))
        output.reset()
        ReportTextExport.write(report(),output)
        assertTrue(output.toString(Charsets.UTF_8.name()).contains("No session attached"))
    }
    @Test fun osObservationsAreTypedScopedAndUnavailableIsNotZero() {
        val report = report()
        report.capabilities.put("rootPreviousObservation",JSONObject().put("status","granted").put("utc","2026-12-27T00:00:00Z"))
        report.capabilities.put("sessionObservations",JSONObject()
            .put("lifecycle", JSONObject().put("targetPackage",pkg).put("status","observed")
                .put("events",JSONArray().put(JSONObject().put("type","activity_resumed")
                    .put("utc","2026-12-27T00:00:01Z").put("wallTimestampMs",1).put("unknown","secret-canary-not-exported"))))
            .put("uidNetwork",JSONObject().put("targetPackage",pkg).put("status","partial")
                .put("transports",JSONArray().put(JSONObject().put("transport","wifi").put("status","unavailable").put("rxBytes",0).put("txBytes",0))
                    .put(JSONObject().put("transport","mobile").put("status","observed").put("rxBytes",10).put("txBytes",20)))))
        val output = ByteArrayOutputStream()
        ReportTextExport.write(report,output)
        val text = output.toString(Charsets.UTF_8.name())
        assertTrue(text.contains("previous observation; not current scan"))
        assertTrue(text.contains("Selected-package lifecycle status=observed"))
        assertTrue(text.contains("type=activity_resumed"))
        assertTrue(text.contains("transport=wifi status=unavailable rxBytes=unknown txBytes=unknown"))
        assertTrue(text.contains("transport=mobile status=observed rxBytes=10 txBytes=20"))
        assertFalse(text.contains("secret-canary-not-exported"))
    }
    @Test fun smallBudgetTruncatesWholeLinesAndKeepsIntegrity() {
        val file = File.createTempFile("bounded-report-", ".txt")
        try {
            file.outputStream().use { ReportTextExport.write(report(),it,row(),1024L) }
            assertTrue(file.length() <= 1024)
            ReportTextIntegrity.verify(file)
            assertTrue(file.readText().contains("Report truncated or items omitted: yes"))
        } finally { file.delete() }
    }
    @Test fun textIntegrityRejectsInvalidUtf8AndLargerFile() {
        val file = File.createTempFile("invalid-report-", ".txt")
        try {
            file.writeBytes(byteArrayOf(-1, -2, -3))
            assertTrue(runCatching { ReportTextIntegrity.verify(file) }.isFailure)
            java.io.RandomAccessFile(file,"rw").use { it.setLength(MAX_REPORT_TEXT_BYTES+1) }
            assertTrue(runCatching { ReportTextIntegrity.verify(file) }.isFailure)
        } finally { file.delete() }
    }
}
