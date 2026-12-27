package com.wutinspector.app

import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.util.UUID

internal enum class SessionPhase { RECORDING, PAUSED, COMPLETED, INTERRUPTED }
internal enum class SessionMarker { OPEN_TARGET, OPEN_MENU, FUNCTION_ACTION, OPEN_OVERLAY, OPEN_OTHER_APP, CHANGE_SETTINGS, LOGIN_SCREEN, ACTION, ERROR, OFFLINE, ONLINE, TEST_COMPLETE }
internal data class SessionEvent(
    val id: String, val sequence: Int, val wallMs: Long, val elapsedMs: Long,
    val target: String, val type: String, val source: String, val details: JSONObject
) {
    fun json() = JSONObject().put("schemaVersion",1).put("sessionId",id)
        .put("sequence",sequence).put("utc",Instant.ofEpochMilli(wallMs).toString())
        .put("elapsedRealtimeMs",elapsedMs).put("targetPackage",target)
        .put("category",type).put("source",source).put("status",if(type=="marker")"user-reported" else "observed")
        .put("details",details)
}

/** Reducer only accepts typed markers and official device aggregate counters.
 * No free text, app contents, network endpoints, or credentials are collected. */
internal class SessionEngine(
    val target: String,
    private val now: () -> Long,
    private val elapsed: () -> Long,
    private val sink: (SessionEvent) -> Unit,
    val id: String = UUID.randomUUID().toString(),
    private val limit: Int = 2048,
    private val durationMs: Long = 30 * 60 * 1000L
) {
    var phase = SessionPhase.RECORDING; private set
    var sequence = 0; private set
    var dropped = 0; private set
    private val begin = elapsed()
    private var lastElapsed = begin
    init {
        require(safeIdentifier(target) != null)
        require(limit >= 3 && durationMs > 0)
        emit("session_start","user",JSONObject()
            .put("attribution","selected target context only, not evidence of activity")
            .put("network","unknown").put("targetProcess","unknown").put("privateFiles","not collected"))
    }
    private fun emit(type:String, source:String, details:JSONObject) {
        val clock = maxOf(lastElapsed, elapsed())
        sink(SessionEvent(id,sequence+1,now(),clock,target,type,source,details))
        lastElapsed = clock
        sequence++
    }
    val isActive get() = phase == SessionPhase.RECORDING || phase == SessionPhase.PAUSED
    fun checkDuration(): Boolean {
        if (isActive && elapsed()-begin >= durationMs) stop("duration_limit")
        return isActive
    }
    private fun allow(): Boolean {
        if (!checkDuration()) return false
        if (sequence >= limit-1) {
            dropped++
            stop("event_limit")
            return false
        }
        return true
    }
    fun pause() {
        if(phase == SessionPhase.RECORDING && allow()) {
            emit("pause","user",JSONObject()); phase = SessionPhase.PAUSED
        }
    }
    fun resume() {
        if(phase == SessionPhase.PAUSED && allow()) {
            emit("resume","user",JSONObject()); phase = SessionPhase.RECORDING
        }
    }
    fun mark(marker:SessionMarker) {
        if(phase == SessionPhase.RECORDING && allow())
            emit("marker","user",JSONObject().put("label",marker.name))
    }
    /** User-defined correlation label without recording free text or secrets. */
    fun customMarker(number:Int) {
        if(number !in 1..99 || phase != SessionPhase.RECORDING || !allow()) return
        emit("marker","user",JSONObject().put("label","CUSTOM").put("markerNumber",number))
    }
    fun memory(totalBytes:Long, availableBytes:Long, lowMemory:Boolean) {
        if(phase != SessionPhase.RECORDING || !allow()) return
        if(totalBytes <= 0L || availableBytes !in 0..totalBytes) return
        emit("device_memory","android_activity_manager",JSONObject()
            .put("scope","device_aggregate").put("targetAttribution","unknown")
            .put("totalBytes",totalBytes).put("availableBytes",availableBytes).put("lowMemory",lowMemory))
    }
    private var lastConnectivity:Triple<Boolean,Boolean,String>?=null
    fun connectivity(connected:Boolean,validated:Boolean,transport:String){
        if(phase!=SessionPhase.RECORDING||transport !in setOf("wifi","cellular","ethernet","vpn","other","none")||!allow())return
        val value=Triple(connected,validated,transport)
        if(value==lastConnectivity)return
        emit("device_connectivity","android_connectivity_manager",JSONObject().put("connected",connected)
            .put("validated",validated).put("transport",transport).put("scope","device_aggregate").put("targetAttribution","unknown"))
        lastConnectivity=value
    }
    fun stop(reason:String = "user") {
        if(!isActive) return
        val allowed = setOf("user","duration_limit","event_limit","service_destroyed","permission_lost","storage_error")
        emit("session_end","recorder",JSONObject().put("reason",if(reason in allowed) reason else "user")
            .put("droppedEvents",dropped))
        phase = SessionPhase.COMPLETED
    }
}

/** Private bounded JSONL files. Recovery never restarts an interrupted session. */
internal class SessionStore(private val dir:File) {
    companion object {
        private const val MAX_BYTES = 4L*1024*1024
        private const val MAX_FILES = 10
        private val fileName = Regex("[a-f0-9-]{36}\\.jsonl")
    }
    init { require(dir.isDirectory || dir.mkdirs()) }
    fun files():List<File> = dir.listFiles()?.filter { it.isFile && fileName.matches(it.name) }
        ?.sortedByDescending { it.lastModified() }.orEmpty()
    fun append(event:SessionEvent) {
        val f = File(dir,event.id+".jsonl")
        require(fileName.matches(f.name))
        if(!f.exists()) files().drop(MAX_FILES-1).forEach { it.delete() }
        val row = (event.json().toString()+"\n").toByteArray(Charsets.UTF_8)
        require(row.size <= 2048 && f.length()+row.size <= MAX_BYTES)
        f.appendBytes(row)
    }
    fun recent(file:File? = files().firstOrNull(), count:Int=40):List<JSONObject> {
        if(file == null || !owns(file) || file.length()>MAX_BYTES) return emptyList()
        return file.useLines { rows -> rows.mapNotNull { runCatching{JSONObject(it)}.getOrNull() }
            .toList().takeLast(count) }
    }
    private fun owns(file:File) = fileName.matches(file.name) && file.isFile &&
        file.canonicalFile.parentFile == dir.canonicalFile
    fun recoverInterrupted(wall:Long) {
        files().forEach { f ->
            if(f.length()>MAX_BYTES) return@forEach
            // Only complete newline-terminated records survive an interrupted append.
            java.io.RandomAccessFile(f,"rw").use { raf ->
                var end=raf.length()
                if(end>0) {
                    raf.seek(end-1)
                    if(raf.read()!=10) {
                        while(end>0) {
                            raf.seek(end-1)
                            if(raf.read()==10) break
                            end--
                        }
                        raf.setLength(end)
                    }
                }
            }
            val last=recent(f,1).lastOrNull() ?: return@forEach
            if(last.optString("category") in setOf("session_end","recording_gap")) return@forEach
            val id = last.optString("sessionId"); val target=last.optString("targetPackage")
            if(id+".jsonl" != f.name || safeIdentifier(target)==null) return@forEach
            // Monotonic clock may reset on device reboot. Preserve last sample's
            // clock and explicitly mark the missing interval as unknown.
            append(SessionEvent(id,last.optInt("sequence")+1,wall,last.optLong("elapsedRealtimeMs"),
                target,"recording_gap","recorder",JSONObject().put("reason","process_interrupted")
                    .put("gapDuration","unknown").put("state","interrupted_not_resumed")))
        }
    }
    fun export(file:File,out:OutputStream) {
        require(owns(file) && file.length()<=MAX_BYTES)
        require(recent(file,1).lastOrNull()?.optString("category") in setOf("session_end","recording_gap"))
        file.inputStream().use { it.copyTo(out) }
    }
}
