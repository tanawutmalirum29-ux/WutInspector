package com.wutinspector.app

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** Validate the selected locally captured session; do not infer causality from device-level changes. */
internal object SessionEvidence {
    data class Data(val rows:List<JSONObject>,val target:String?,val sessionId:String?,val start:Long?,val end:Long?){
        fun count(category:String)=rows.count{it.optString("category")==category}
        fun array(category:String)=JSONArray(rows.filter{it.optString("category")==category})
        fun summary(collector:JSONObject?):String{
            if(rows.isEmpty())return "Static scan only: no session or target runtime/network observations attached."
            val life=collector?.optJSONObject("lifecycle")
            val traffic=collector?.optJSONObject("uidNetwork")
            return buildString {
                append("Session attached: ${rows.size} recorded events; ${count("marker")} user-reported markers, ${count("device_memory")} device-wide RAM samples, ${count("device_connectivity")} device connectivity transitions. ")
                append("Selected-target lifecycle evidence: "+(life?.optString("status","unknown")?:"not collected")+". ")
                append("UID network aggregate: "+(traffic?.optString("status","unknown")?:"not collected")+". ")
                append("Device-wide RAM is not target memory; no endpoint, payload, method trace or private data was collected.")
            }
        }
        fun withinSession():JSONObject{
            val mem=rows.filter{it.optString("category")=="device_memory"}.mapNotNull{it.optJSONObject("details")}
            val first=mem.firstOrNull()?.optLong("availableBytes",-1)?.takeIf{it>=0}
            val last=mem.lastOrNull()?.optLong("availableBytes",-1)?.takeIf{it>=0}
            return JSONObject().put("status",if(rows.isEmpty())"unknown" else "observed within one session")
                .put("scope","device aggregate; no causal attribution to target")
                .put("durationMs",if(start!=null&&end!=null)rows.last().optLong("elapsedRealtimeMs")-rows.first().optLong("elapsedRealtimeMs") else JSONObject.NULL)
                .put("deviceRam",JSONObject().put("samples",mem.size).put("firstAvailableBytes",first?:JSONObject.NULL)
                    .put("lastAvailableBytes",last?:JSONObject.NULL).put("changeBytes",if(first!=null&&last!=null)last-first else JSONObject.NULL))
                .put("deviceConnectivityTransitions",count("device_connectivity"))
                .put("notes","Comparison within one session only. Cross-session/causal behavior remains unknown.")
        }
    }
    fun compare(before:Data,after:Data):JSONObject{
        require(before.target!=null&&before.target==after.target&&before.sessionId!=after.sessionId&&before.rows.isNotEmpty()&&after.rows.isNotEmpty()){"Comparable completed sessions required"}
        return JSONObject().put("status","observed comparison of two selected completed sessions")
            .put("scope","user markers and device RAM/connectivity; no target function attribution")
            .put("beforeSession",before.sessionId).put("afterSession",after.sessionId)
            .put("before",before.withinSession()).put("after",after.withinSession())
            .put("markerCountDelta",after.count("marker")-before.count("marker"))
            .put("connectivityTransitionDelta",after.count("device_connectivity")-before.count("device_connectivity"))
            .put("limitation","Differences do not establish causality, server dependency or internal function execution.")
    }
    fun parse(text:String?,target:String):Data{
        if(text.isNullOrBlank())return Data(emptyList(),null,null,null,null)
        require(text.toByteArray(Charsets.UTF_8).size<=4*1024*1024){"Session exceeds export limit"}
        val rows=text.lineSequence().filter{it.isNotBlank()}.map{JSONObject(it)}.toList()
        require(rows.size in 2..2049){"Invalid session length"}
        val id=rows.first().optString("sessionId")
        require(id.matches(Regex("[a-fA-F0-9-]{36}"))){"Invalid session ID"}
        var lastSeq=0;var lastElapsed=-1L
        val times=ArrayList<Long>(rows.size)
        for(row in rows){
            require(row.optString("targetPackage")==target&&row.optString("sessionId")==id){"Session target or ID mismatch"}
            val seq=row.optInt("sequence",-1);val elapsed=row.optLong("elapsedRealtimeMs",-1)
            require(seq>lastSeq&&elapsed>=lastElapsed&&elapsed>=0){"Invalid session order"}
            lastSeq=seq;lastElapsed=elapsed
            times+=Instant.parse(row.getString("utc")).toEpochMilli()
        }
        require(rows.first().optString("category")=="session_start"&&rows.last().optString("category") in setOf("session_end","recording_gap")){"Session not completed"}
        return Data(rows,target,id,times.first(),times.last())
    }
}
