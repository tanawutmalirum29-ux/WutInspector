package com.wutinspector.fixture

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

/** Fixed-schema, in-memory diagnostics of actions actually performed inside our owned fixture. */
internal class OwnedTelemetry(
    private val clock: () -> Long,
    private val utcClock: () -> Long,
    private val maxEvents: Int = 3000,
) {
    private var sessionId: String? = null
    private var startedElapsed = 0L
    private var startedUtc = 0L
    private var events = JSONArray()
    private var dropped = 0
    private var firstCpuMs: Long? = null
    private var lastElapsed = 0L
    val active get() = sessionId != null

    fun start(): Boolean {
        if (active) return false
        sessionId = UUID.randomUUID().toString()
        startedElapsed = clock()
        lastElapsed = 0
        startedUtc = utcClock()
        events = JSONArray()
        firstCpuMs = null
        dropped = 0
        append("session_start", JSONObject())
        return true
    }

    fun lifecycle(event: Lifecycle) = append("activity_lifecycle", JSONObject().put("event", event.name.lowercase()))
    fun increment(counter: Int) = append("counter_increment", JSONObject().put("counter", counter))
    fun testFileWrite(beforeBytes: Long, afterBytes: Long, succeeded: Boolean) =
        append("fixture_file_write", JSONObject().put("fixtureFile", "diagnostic_sample")
            .put("beforeBytes", beforeBytes).put("afterBytes", afterBytes).put("success", succeeded))

    fun sample(cpuMs: Long?, pssKiB: Int?, threadCount: Int?) {
        if (!active) return
        val validCpu = cpuMs?.takeIf { it >= 0 }
        if (firstCpuMs == null && validCpu != null) firstCpuMs = validCpu
        val delta = validCpu?.let { now -> firstCpuMs?.let { base -> (now - base).takeIf { it >= 0 } } }
        append("own_process_sample", JSONObject()
            .put("cpuTotalMs", validCpu ?: JSONObject.NULL)
            .put("cpuSinceFirstSampleMs", delta ?: JSONObject.NULL)
            .put("pssKiB", pssKiB?.takeIf { it >= 0 } ?: JSONObject.NULL)
            .put("nativeThreadCount", threadCount?.takeIf { it > 0 } ?: JSONObject.NULL))
    }

    fun expired(): Boolean = active && clock() - startedElapsed >= 30 * 60 * 1000L

    fun stop(reason: StopReason): JSONObject? {
        val id = sessionId ?: return null
        append("session_end", JSONObject().put("reason", reason.name.lowercase()), terminal = true)
        val report = JSONObject()
            .put("schema", "wutinspector.owned_fixture.telemetry.v1")
            .put("targetPackage", "com.wutinspector.fixture")
            .put("sessionId", id)
            .put("source", "owned_app_explicit_instrumentation")
            .put("startUtc", Instant.ofEpochMilli(startedUtc).toString())
            .put("endUtc", Instant.ofEpochMilli(utcClock()).toString())
            .put("scope", "fixture process only; samples while fixture activity resumed")
            .put("cpuDefinition", "android.os.Process.getElapsedCpuTime(): cumulative process CPU milliseconds, all threads")
            .put("pssDefinition", "android.os.Debug.getMemoryInfo().totalPss: proportional set size in KiB for current process")
            .put("threadDefinition", "/proc/self/task directory count of numeric TIDs, own process only; null when unavailable")
            .put("limits", JSONArray(listOf("30 minute elapsed session cap", "3000 event default cap", "one-second requested sample interval only while resumed", "no other app data or raw file contents", "process death before stop loses active session")))
            .put("droppedEvents", dropped)
            .put("events", events)
        sessionId = null
        return report
    }

    private fun append(type: String, details: JSONObject, terminal: Boolean = false) {
        if (!active) return
        if (!terminal && events.length() >= maxEvents - 1) { dropped++; return }
        val elapsed = (clock() - startedElapsed).coerceAtLeast(lastElapsed)
        lastElapsed = elapsed
        events.put(JSONObject().put("sequence", events.length() + 1)
            .put("elapsedMs", elapsed)
            .put("utc", Instant.ofEpochMilli(utcClock()).toString())
            .put("type", type).put("details", details))
    }

    enum class Lifecycle { RESUME, PAUSE, STOP, DESTROY }
    enum class StopReason { USER, TIME_LIMIT, ACTIVITY_DESTROYED }
}
