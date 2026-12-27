package com.wutinspector.app

import android.content.Intent
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Only the repository's owned fixture, with Usage Access explicitly granted by the CI appop. */
@RunWith(AndroidJUnit4::class)
class UsageObservationDeviceTest {
    @Test fun selectedLifecycleAndPermission(){
        val inst=InstrumentationRegistry.getInstrumentation()
        val context=inst.targetContext
        val device=UiDevice.getInstance(inst)
        val target="com.wutinspector.fixture"
        val observer=AuthorizedUsageObservation(context)
        val initial=System.currentTimeMillis()
        assertEquals(Settings.ACTION_USAGE_ACCESS_SETTINGS,observer.settingsIntent().action)
        assertEquals("not_requested",observer.collectLifecycle(target,initial-1000,initial,false).status)
        assertEquals("not_requested",observer.collectNetwork(target,initial-1000,initial,false).status)
        assertTrue("CI must explicitly grant GET_USAGE_STATS to WutInspector",observer.hasUsageAccess())
        // Include real foreground/background transitions of our owned fixture.
        val launch=requireNotNull(context.packageManager.getLaunchIntentForPackage(target))
        val start=System.currentTimeMillis()
        context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        assertTrue("Fixture actually opened",device.wait(Until.hasObject(By.text("Inspector test fixture")),12_000))
        // Source-level diagnostic evidence from our owned fixture itself.
        fun button(label:String)=By.text(java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(label),java.util.regex.Pattern.CASE_INSENSITIVE))
        for(label in listOf("Start diagnostics","Increment","Write fixture sample")){
            assertTrue("Owned fixture control "+label,device.wait(Until.hasObject(button(label)),8_000))
            device.findObject(button(label)).click()
        }
        Thread.sleep(1400)
        assertTrue(device.wait(Until.hasObject(button("Stop diagnostics")),8_000))
        device.findObject(button("Stop diagnostics")).click()
        assertTrue("Fixture independently saved diagnostics",device.wait(Until.hasObject(By.text("Diagnostics stopped: report ready")),8_000))
        device.pressBack()
        context.startActivity(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        val deadline=System.currentTimeMillis()+20_000
        var result=observer.collectLifecycle(target,start,System.currentTimeMillis(),true)
        while(result.events.none{it.type==ObservedLifecycleType.ACTIVITY_RESUMED} && System.currentTimeMillis()<deadline){
            Thread.sleep(500)
            result=observer.collectLifecycle(target,start,System.currentTimeMillis(),true)
        }
        assertEquals("observed",result.status)
        assertTrue(result.events.any{it.type==ObservedLifecycleType.ACTIVITY_RESUMED})
        assertTrue(result.events.all{it.timestampMs in start until result.endWallMs})
        val events=result.toJson().getJSONArray("events")
        for(i in 0 until events.length())assertEquals(3,events.getJSONObject(i).length())
        assertFalse(events.toString().contains("FixtureActivity"))

        // The fixture intentionally has no network permission. Short coarse
        // buckets are usually absent; absence must never be represented as zero.
        val network=observer.collectNetwork(target,start,System.currentTimeMillis(),true)
        val json=network.toJson()
        assertEquals("selected_package_uid_aggregate",json.getString("scope"))
        assertEquals("unknown_shared_uid_or_uid_reuse",json.getString("targetAttribution"))
        val transports=json.getJSONArray("transports")
        for(i in 0 until transports.length()){
            val row=transports.getJSONObject(i)
            if(row.getString("status")=="unavailable"){
                assertTrue(row.isNull("rxBytes"))
                assertTrue(row.isNull("txBytes"))
            }else {
                assertTrue(row.getInt("bucketCount")>0)
                assertTrue(row.getLong("rxBytes")>=0)
                assertTrue(row.getLong("txBytes")>=0)
            }
        }
        if(network.status=="unavailable")
            assertTrue((0 until transports.length()).all{transports.getJSONObject(it).isNull("rxBytes")})
    }
}
