package com.wutinspector.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*
import java.io.ByteArrayOutputStream
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

class ArchitectureTest {
    private val report=Report(JSONObject().put("package","com.fixture.app")
        .put("components",JSONArray().put(JSONObject().put("kind","activity").put("name","com.fixture.Main")))
        .put("permissions",JSONArray().put(JSONObject().put("name","android.permission.INTERNET"))),
        JSONArray().put(JSONObject().put("nativeLibraries",JSONArray().put("lib/arm64-v8a/libtest.so"))),
        JSONObject().put("androidApi",35),listOf("static only"))
    @Test fun observedDeclarationsAndInferredNetworkAreDistinct(){
        val map=ArchitectureMapper.build(report)
        val edges=map.getJSONArray("edges")
        assertEquals("observed",edges.getJSONObject(0).getString("status"))
        assertTrue((0 until edges.length()).any{edges.getJSONObject(it).getString("status")=="inferred"})
        val evidence=map.getJSONArray("evidence")
        val known=(0 until evidence.length()).map{evidence.getJSONObject(it).getString("id")}.toSet()
        for(i in 0 until edges.length()){
            val refs=edges.getJSONObject(i).getJSONArray("evidenceIds")
            for(j in 0 until refs.length())assertTrue(refs.getString(j) in known)
        }
    }
    @Test fun selectedSessionIsAttributedAndMarkersAreNotFunctionTraces(){
        val rows=mutableListOf<SessionEvent>()
        val engine=SessionEngine("com.fixture.app",{1000L},{100L},rows::add)
        engine.mark(SessionMarker.OPEN_MENU);engine.connectivity(true,true,"wifi");engine.stop()
        val session=rows.joinToString("\n"){it.json().toString()}
        val docs=StudioExport.documents(report,ReportLevel.DEVELOPER,session)
        assertTrue(docs.getValue("runtime_timeline.jsonl").contains("OPEN_MENU"))
        assertTrue(docs.getValue("feature_catalog.json").contains("user-reported"))
        assertTrue(docs.getValue("summary.md").contains("Session attached:"))
        assertFalse(docs.getValue("summary.md").contains("No runtime or network evidence was collected"))
        assertFalse(docs.getValue("native_inventory.json").contains("class_inventory"))
        assertEquals("inspection-with-session",JSONObject(docs.getValue("manifest.json")).getString("type"))
        assertTrue(JSONObject(docs.getValue("network_summary.json")).getString("targetTraffic").contains("not measured"))
        assertThrows(IllegalArgumentException::class.java){StudioExport.documents(report,ReportLevel.DEVELOPER,session.replace("com.fixture.app","com.other.app"))}
    }
    @Test fun developerPackageHasRequiredEntriesAndDoesNotInventUnknownEvents(){
        val docs=StudioExport.documents(report,ReportLevel.DEVELOPER)
        for(n in listOf("manifest.json","device_info.json","app_structure.json","package_inventory.json","class_inventory.json","method_inventory.json","native_inventory.json","component_map.json","call_graph.json","permissions.json","feature_catalog.json","runtime_timeline.jsonl","network_summary.json","filesystem_changes.jsonl","session_comparison.json","architecture.md","feature_specifications.md","implementation_plan.md","evidence_index.json","limitations.md"))assertTrue(n,docs.containsKey(n))
        assertEquals("",docs["runtime_timeline.jsonl"])
        assertEquals("unknown",JSONObject(docs.getValue("call_graph.json")).getString("status"))
        assertTrue(StudioExport.documents(report,ReportLevel.QUICK).size<docs.size)
        val out=ByteArrayOutputStream();StudioExport.write(report,ReportLevel.DEVELOPER,out)
        val zipEntries=linkedMapOf<String,ByteArray>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { z -> while(true){val e=z.nextEntry?:break;zipEntries[e.name]=z.readBytes()} }
        String(zipEntries.getValue("checksums.sha256")).trim().lines().forEach { s ->
            val parts=s.split("  ");assertEquals(parts[0],sha256(zipEntries.getValue(parts[1])))
        }
    }
}
