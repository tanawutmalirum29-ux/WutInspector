package com.wutinspector.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class ReportExportDeviceTest {
    @Test fun durableExportOnDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val report = AndroidAnalyzer(context).installed("com.wutinspector.fixture")
        val store = LocalReportStore(context)
        val exporter = LocalReportExport(context)
        var prepared: PreparedReport? = null
        var published: Uri? = null
        var textReport: PreparedReport? = null
        var publishedText: Uri? = null
        var safDestination: Uri? = null
        try {
            store.save(report)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.recreate()
                val loaded = requireNotNull(LocalReportStore(context).load())
                assertEquals(report.target.toString(), loaded.target.toString())
                assertEquals(report.files.toString(), loaded.files.toString())
                assertEquals(report.timestamp, loaded.timestamp)
            }

            ActivityScenario.launch(ScreenshotReviewActivity::class.java).use {
                val device=androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
                assertTrue("Manual UI evidence screen launches",device.wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.text("เลือกภาพก่อน")),8_000))
            }
            val archive = exporter.prepare(requireNotNull(LocalReportStore(context).load()))
            prepared = archive
            assertTrue(archive.size > 0)
            ReportZipIntegrity.verify(archive.file)
            ZipFile(archive.file).use { zip ->
                assertNotNull(zip.getEntry("target_app.json"))
                assertNotNull(zip.getEntry("checksums.sha256"))
                assertTrue(zip.size() > 3)
            }
            assertEquals(archive.name, LocalReportExport(context).latest()?.name)
            val uri = exporter.uri(archive)
            val intent = exporter.shareIntent(archive)
            assertEquals(Intent.ACTION_SEND, intent.action)
            assertEquals(uri, intent.clipData?.getItemAt(0)?.uri)
            assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)

            val resolver = context.contentResolver
            assertEquals("application/zip", resolver.getType(uri))
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)!!.use {
                assertTrue(it.moveToFirst())
                assertEquals(archive.name, it.getString(0))
                assertEquals(archive.size, it.getLong(1))
            }
            val source = archive.file.readBytes()
            assertArrayEquals(source, resolver.openInputStream(uri)!!.use { it.readBytes() })
            assertTrue(runCatching { resolver.openFileDescriptor(uri, "w")?.close() }.isFailure)
            val traversal = uri.buildUpon().path(null).appendPath("report").appendPath("../report_state/last.json").build()
            assertTrue(runCatching { resolver.openInputStream(traversal)?.close() }.isFailure)

            if (Build.VERSION.SDK_INT >= 29) {
                val download = requireNotNull(exporter.publish(archive))
                published = download
                assertNotEquals(uri, download)
                assertArrayEquals(source, resolver.openInputStream(download)!!.use { it.readBytes() })
                resolver.query(download, arrayOf(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                    android.provider.MediaStore.MediaColumns.IS_PENDING), null, null, null)!!.use {
                    assertTrue(it.moveToFirst())
                    assertTrue(it.getString(0).trimEnd('/').endsWith("/WutInspector"))
                    assertEquals(0, it.getInt(1))
                }
            } else {
                assertNull(exporter.publish(archive))
            }
            // Plain-text companion is independently verified and does not replace the latest ZIP.
            val text = exporter.prepareText(report)
            textReport = text
            assertTrue(text.name.endsWith(".txt"))
            assertTrue(text.size in 1..MAX_REPORT_TEXT_BYTES)
            ReportTextIntegrity.verify(text.file)
            assertEquals(text.name, exporter.latestText()?.name)
            assertEquals(archive.name, exporter.latest()?.name)
            val textUri = exporter.uri(text)
            val textShare = exporter.shareIntent(text)
            assertEquals("text/plain", textShare.type)
            assertEquals("text/plain", resolver.getType(textUri))
            assertEquals(textUri, textShare.clipData?.getItemAt(0)?.uri)
            assertTrue(textShare.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertTrue(textShare.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION == 0)
            val textBytes = text.file.readBytes()
            assertArrayEquals(textBytes, resolver.openInputStream(textUri)!!.use { it.readBytes() })
            assertTrue(runCatching { resolver.openFileDescriptor(textUri, "w")?.close() }.isFailure)
            assertTrue(text.file.readText().contains("Target package: com.wutinspector.fixture"))
            if (Build.VERSION.SDK_INT >= 29) {
                val downloaded = requireNotNull(exporter.publish(text))
                publishedText = downloaded
                assertArrayEquals(textBytes, resolver.openInputStream(downloaded)!!.use { it.readBytes() })
                resolver.query(downloaded,arrayOf(android.provider.MediaStore.MediaColumns.IS_PENDING),null,null,null)!!.use {
                    assertTrue(it.moveToFirst())
                    assertEquals(0,it.getInt(0))
                }
                // Exercise the real fallback copy API against a writable Android content URI.
                val dest = requireNotNull(resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    android.content.ContentValues().apply {
                        put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME,"fixture-report-copy.txt")
                        put(android.provider.MediaStore.MediaColumns.MIME_TYPE,"text/plain")
                        put(android.provider.MediaStore.MediaColumns.IS_PENDING,1)
                    }))
                safDestination = dest
                exporter.copyTo(text,dest)
                assertArrayEquals(textBytes,resolver.openInputStream(dest)!!.use { it.readBytes() })
            } else assertNull(exporter.publish(text))
        } finally {
            published?.let { runCatching { context.contentResolver.delete(it, null, null) } }
            publishedText?.let { runCatching { context.contentResolver.delete(it,null,null) } }
            safDestination?.let { runCatching { context.contentResolver.delete(it,null,null) } }
            textReport?.file?.delete()
            prepared?.file?.delete()
            store.clear()
        }
    }
}
