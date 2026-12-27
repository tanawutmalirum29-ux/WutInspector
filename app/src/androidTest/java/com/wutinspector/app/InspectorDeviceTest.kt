package com.wutinspector.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import android.content.Intent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class InspectorDeviceTest {
    @Test fun staticInspectionAndUi(){
        val inst=InstrumentationRegistry.getInstrumentation()
        val context=inst.targetContext
        val analyzer=AndroidAnalyzer(context)
        assertTrue(analyzer.apps().any{it.packageName==context.packageName})
        val installed=analyzer.installed(context.packageName)
        assertEquals(context.packageName,installed.target.getString("package"))
        assertTrue(installed.files.getJSONObject(0).getJSONArray("dex").length()>0)
        assertTrue(installed.target.getJSONArray("signerSha256").length()>0)
        val f=File.createTempFile("fixture-",".apk",context.cacheDir)
        try {
            File(context.applicationInfo.sourceDir).copyTo(f,overwrite=true)
            val imported=analyzer.imported(f)
            assertEquals("imported-apk",imported.target.getString("source"))
            assertEquals(installed.files.getJSONObject(0).getString("sha256"),imported.files.getJSONObject(0).getString("sha256"))
            assertEquals(installed.target.getJSONArray("signerSha256").toString(),imported.target.getJSONArray("signerSha256").toString())
            val out=ByteArrayOutputStream();imported.writeZip(out);assertTrue(out.size()>0)
        }finally{f.delete()}
        val device=UiDevice.getInstance(inst)
        context.startActivity(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        assertTrue(device.wait(Until.hasObject(By.text("เลือกแอปในเครื่อง")),8_000))
        device.findObject(By.text("เลือกแอปในเครื่อง")).click()
        assertTrue(device.wait(Until.hasObject(By.clazz("android.widget.EditText")),8_000))
        device.findObject(By.clazz("android.widget.EditText")).text=context.packageName
        assertTrue(device.wait(Until.hasObject(By.text("ตรวจสอบ")),8_000))
        device.findObject(By.text("ตรวจสอบ")).click()
        assertTrue(device.wait(Until.hasObject(By.text("บันทึกรายงาน ZIP")),25_000))
        assertTrue(device.hasObject(By.text(context.packageName)))
    }
}
