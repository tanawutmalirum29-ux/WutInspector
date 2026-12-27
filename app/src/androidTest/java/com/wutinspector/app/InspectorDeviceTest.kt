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
    @Test fun interactiveSessionOnDevice(){
        val inst=InstrumentationRegistry.getInstrumentation()
        val context=inst.targetContext
        val device=UiDevice.getInstance(inst)
        context.startActivity(SessionActivity.intent(context,"com.wutinspector.fixture").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val consent=By.text("ฉันได้รับอนุญาตให้ตรวจสอบแอปนี้")
        assertTrue(device.wait(Until.hasObject(consent),8_000))
        device.findObject(consent).click()
        device.findObject(By.text("เริ่มบันทึก / Start")).click()
        fun waitFor(test:()->Boolean):Boolean{
            repeat(50){if(test())return true;Thread.sleep(200)}
            return false
        }
        try {
            assertTrue("Foreground recording begins",waitFor{SessionRecorderService.snapshot?.target=="com.wutinspector.fixture"})
            val id=SessionRecorderService.snapshot!!.id
            SessionRecorderService.command(context,SessionRecorderService.MARK,marker=SessionMarker.OPEN_MENU)
            assertTrue(waitFor{SessionRecorderService.snapshot!!.events>=2})
            SessionRecorderService.command(context,SessionRecorderService.PAUSE)
            assertTrue(waitFor{SessionRecorderService.snapshot?.phase==SessionPhase.PAUSED})
            SessionRecorderService.command(context,SessionRecorderService.RESUME)
            assertTrue(waitFor{SessionRecorderService.snapshot?.phase==SessionPhase.RECORDING})
            SessionRecorderService.command(context,SessionRecorderService.CUSTOM_MARK,customNumber=37)
            SessionRecorderService.command(context,SessionRecorderService.STOP)
            assertTrue(waitFor{SessionRecorderService.snapshot==null})
            val store=SessionRecorderService.storage(context)
            val file=store.files().single{it.name==id+".jsonl"}
            val rows=store.recent(file)
            assertTrue(rows.any{it.optJSONObject("details")?.optString("label")=="OPEN_MENU"})
            assertTrue(rows.any{it.optJSONObject("details")?.optInt("markerNumber")==37})
            assertEquals("session_end",rows.last().optString("category"))
            val out=ByteArrayOutputStream();store.export(file,out)
            assertTrue(out.size()>0)
        }finally{SessionRecorderService.command(context,SessionRecorderService.STOP)}
    }
    @Test fun staticInspectionAndUi(){
        val inst=InstrumentationRegistry.getInstrumentation()
        val context=inst.targetContext
        val analyzer=AndroidAnalyzer(context)
        assertTrue(analyzer.apps().any{it.packageName==context.packageName})
        val started=android.os.SystemClock.elapsedRealtime()
        val root=RootCapability.probe()
        assertTrue("Fixed root probe returned within its timeout",android.os.SystemClock.elapsedRealtime()-started<20_000)
        assertNotNull(root)
        val fixture=analyzer.installed("com.wutinspector.fixture")
        assertEquals("com.wutinspector.fixture",fixture.target.getString("package"))
        val fixtureComponents=fixture.target.getJSONArray("components")
        assertTrue((0 until fixtureComponents.length()).any{fixtureComponents.getJSONObject(it).optString("name").endsWith("FixtureService")&&!fixtureComponents.getJSONObject(it).optBoolean("exported")})
        assertTrue((0 until fixture.target.getJSONArray("permissions").length()).any{fixture.target.getJSONArray("permissions").getJSONObject(it).optString("name")=="android.permission.VIBRATE"})
        val installed=analyzer.installed(context.packageName)
        assertEquals(context.packageName,installed.target.getString("package"))
        assertTrue(installed.files.getJSONObject(0).getJSONArray("dex").length()>0)
        val dex=fixture.files.getJSONObject(0).getJSONObject("advancedStructure").getJSONArray("dex")
        assertTrue("Real fixture DEX structural declarations", (0 until dex.length()).any{dex.getJSONObject(it).optString("status")=="observed" && dex.getJSONObject(it).optInt("declaredClasses")>0})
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
