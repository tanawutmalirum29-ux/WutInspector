package com.wutinspector.fixture
import org.junit.Assert.*
import org.junit.Test
class OwnedTelemetryTest {
    @Test fun recordsOnlyExplicitSessionAndRealTypedEventFields(){
        var t=100L
        val model=OwnedTelemetry({t},{1700000000000L+t})
        model.increment(99)
        assertNull(model.stop(OwnedTelemetry.StopReason.USER))
        assertTrue(model.start())
        assertFalse(model.start())
        model.lifecycle(OwnedTelemetry.Lifecycle.RESUME)
        model.sample(1000,2000,10)
        t+=1000
        model.increment(1)
        model.testFileWrite(0,1024,true)
        model.sample(1010,1990,null)
        val output=model.stop(OwnedTelemetry.StopReason.USER)!!
        val rows=output.getJSONArray("events")
        assertEquals(7,rows.length())
        assertEquals("com.wutinspector.fixture",output.getString("targetPackage"))
        assertEquals("counter_increment",rows.getJSONObject(3).getString("type"))
        assertEquals(10L,rows.getJSONObject(5).getJSONObject("details").getLong("cpuSinceFirstSampleMs"))
        assertTrue(rows.getJSONObject(5).getJSONObject("details").isNull("nativeThreadCount"))
        assertFalse(model.active)
    }
    @Test fun boundsEventsAndReservesTerminal(){
        var t=0L
        val model=OwnedTelemetry({t},{1700000000000L+t},4)
        model.start()
        repeat(9){t++;model.increment(it)}
        val output=model.stop(OwnedTelemetry.StopReason.USER)!!
        val rows=output.getJSONArray("events")
        assertEquals(4,rows.length())
        assertEquals(7,output.getInt("droppedEvents"))
        assertEquals("session_end",rows.getJSONObject(3).getString("type"))
    }
}
