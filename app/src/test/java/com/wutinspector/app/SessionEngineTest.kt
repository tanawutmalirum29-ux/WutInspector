package com.wutinspector.app

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files

class SessionEngineTest {
    @Test fun markersOrderedPauseResumeAndMemoryAttribution() {
        var t=100L
        val rows=mutableListOf<SessionEvent>()
        val e=SessionEngine("com.example.fixture",{1000L+t},{t},rows::add)
        e.mark(SessionMarker.ACTION);t+=50;e.pause()
        e.mark(SessionMarker.ERROR);e.memory(1000,500,false)
        t+=100;e.resume();e.memory(1000,500,false);e.mark(SessionMarker.TEST_COMPLETE);e.stop()
        assertEquals(listOf("session_start","marker","pause","resume","device_memory","marker","session_end"),rows.map{it.type})
        assertEquals((1..7).toList(),rows.map{it.sequence})
        assertTrue(rows.zipWithNext().all{(a,b)->a.elapsedMs<=b.elapsedMs})
        assertEquals("unknown",rows[4].details.getString("targetAttribution"))
        assertEquals("device_aggregate",rows[4].details.getString("scope"))
        assertEquals(SessionPhase.COMPLETED,e.phase)
    }
    @Test fun customMarkerStoresOnlyBoundedNumber() {
        val rows=mutableListOf<SessionEvent>()
        val e=SessionEngine("com.example.fixture",{0L},{0L},rows::add)
        e.customMarker(-1);e.customMarker(100);e.customMarker(37)
        assertEquals(2,rows.size)
        assertEquals("CUSTOM",rows.last().details.getString("label"))
        assertEquals(37,rows.last().details.getInt("markerNumber"))
        assertEquals(2,rows.last().details.length())
    }
    @Test fun connectivityOnlyRecordsChangedDeviceState(){
        val rows=mutableListOf<SessionEvent>()
        val e=SessionEngine("com.example.fixture",{0L},{0L},rows::add)
        e.connectivity(true,true,"wifi");e.connectivity(true,true,"wifi")
        e.connectivity(false,false,"none");e.pause();e.connectivity(true,true,"cellular")
        assertEquals(2,rows.count{it.type=="device_connectivity"})
        assertEquals("unknown",rows.first{it.type=="device_connectivity"}.details.getString("targetAttribution"))
    }
    @Test fun durationEventLimitsReserveTerminalRecord() {
        var t=0L
        val rows=mutableListOf<SessionEvent>()
        val e=SessionEngine("com.example.fixture",{t},{t},rows::add,limit=3)
        e.mark(SessionMarker.ACTION);e.mark(SessionMarker.ACTION)
        assertEquals(3,rows.size);assertEquals("event_limit",rows.last().details.getString("reason"))
        assertEquals(1,e.dropped)
        val duration=SessionEngine("com.example.fixture",{t},{t},{},durationMs=10)
        t=11;assertFalse(duration.checkDuration())
        assertEquals(SessionPhase.COMPLETED,duration.phase)
    }
    @Test fun interruptedFileRecoveryAndExportDoNotInventGapDuration() {
        val dir=Files.createTempDirectory("session-test").toFile()
        try {
            val store=SessionStore(dir)
            val e=SessionEngine("com.example.fixture",{1000L},{100L},store::append)
            e.mark(SessionMarker.ACTION)
            val file=store.files().single()
            file.appendText("{broken")
            store.recoverInterrupted(5000L)
            store.recoverInterrupted(5001L)
            val rows=store.recent(file)
            assertEquals(3,rows.size)
            assertEquals("recording_gap",rows.last().getString("category"))
            assertEquals("unknown",rows.last().getJSONObject("details").getString("gapDuration"))
            assertEquals(100L,rows.last().getLong("elapsedRealtimeMs"))
            val out=ByteArrayOutputStream()
            store.export(file,out)
            assertFalse(out.toString("UTF-8").contains("{broken"))
        } finally {dir.deleteRecursively()}
    }
}
