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
        try {
            store.save(report)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.recreate()
                val loaded = requireNotNull(LocalReportStore(context).load())
                assertEquals(report.target.toString(), loaded.target.toString())
                assertEquals(report.files.toString(), loaded.files.toString())
                assertEquals(report.timestamp, loaded.timestamp)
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
        } finally {
            published?.let { runCatching { context.contentResolver.delete(it, null, null) } }
            prepared?.file?.delete()
            store.clear()
        }
    }
}
