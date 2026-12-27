package com.wutinspector.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.time.Instant

internal const val MAX_REPORT_TEXT_BYTES = 4L * 1024 * 1024

/**
 * Bounded plain-text evidence for clients which cannot attach ZIPs.
 * Only typed structural metadata and allowlisted session measurements are included;
 * arbitrary report strings, paths, raw logs, user free text and APK contents are not copied.
 */
internal object ReportTextExport {
    private const val MAX_RECORDS = 2049
    private const val MAX_PARTS = 128
    private const val FOOTER_RESERVE = 256L
    internal const val MAGIC = "WutInspector text evidence v1\n"
    internal const val FOOTER = "\nBody SHA-256: "
    private val hashPattern = Regex("[a-fA-F0-9]{64}")
    private val dexPattern = Regex("classes(?:[0-9]+)?\\.dex")
    private val nativePattern = Regex("lib/[A-Za-z0-9_-]{1,32}/[A-Za-z0-9_.+-]{1,160}\\.so")
    private val partPattern = Regex("(?:base|imported|split-[0-9]{1,3})")
    private val sessionIdPattern = Regex("[a-f0-9-]{36}")
    private val smallStatus = Regex("[a-z_]{1,64}")
    private val observationReasons = setOf(
        "session_opt_in_required","paused_or_interrupted_session","invalid_or_unbounded_session_window","selected_target_not_visible_or_installed",
        "usage_access_not_granted","usage_stats_service_missing","os_usage_events_unavailable","cancelled",
        "os_usage_events_read_error","usage_access_revoked","bounded_os_event_subset","no_matching_os_events_returned",
        "matching_os_events_returned","usage_access_denied","os_usage_query_failed","selected_target_uid_unavailable",
        "network_stats_service_missing","mobile_aggregate_without_subscriber_unavailable_before_android_10",
        "os_uid_buckets_unavailable","os_uid_buckets_read_error","uid_scope_mismatch","os_uid_query_failed",
        "selected_target_uid_changed","uid_buckets_are_not_exact_session_traffic","no_usable_uid_buckets",
        "unusable_or_overlapping_os_buckets","no_complete_os_buckets_in_window","bounded_bucket_subset",
        "complete_buckets_returned_by_os"
    )

    private class Writer(private val out: OutputStream, private val max: Long) {
        private val digest = MessageDigest.getInstance("SHA-256")
        private var bytes = 0L
        var truncated = false
            private set
        fun omit() { truncated = true }
        private fun body(data: ByteArray) {
            require(bytes + data.size <= max)
            out.write(data); digest.update(data); bytes += data.size
        }
        fun line(text: String) {
            checkCancelled()
            val encoded = (text + "\n").toByteArray(Charsets.UTF_8)
            if (bytes + encoded.size > max - FOOTER_RESERVE) { omit(); return }
            body(encoded)
        }
        fun finish() {
            body(("Report truncated or items omitted: " + if (truncated) "yes; use ZIP for full bounded evidence.\n" else "no.\n").toByteArray())
            val footer = (FOOTER + digestHex(digest.digest()) + "\n").toByteArray()
            require(bytes + footer.size <= max)
            out.write(footer); out.flush()
        }
    }

    private fun utc(value: String?): String = value?.takeIf { it.length <= 40 }
        ?.let { runCatching { Instant.parse(it).toString() }.getOrNull() } ?: "unknown"
    private fun value(o: JSONObject?, key: String, allowed: Set<String>): String =
        (o?.opt(key) as? String)?.takeIf { it in allowed } ?: "unknown"
    private fun id(o: JSONObject?, key: String): String = safeIdentifier(o?.opt(key) as? String) ?: "unknown"
    private fun count(o: JSONObject?, key: String): String =
        (o?.opt(key) as? Number)?.toLong()?.takeIf { it >= 0 }?.toString() ?: "unknown"
    private fun bool(o: JSONObject?, key: String): String = (o?.opt(key) as? Boolean)?.toString() ?: "unknown"
    private fun listSize(a: JSONArray?): String = a?.length()?.toString() ?: "unknown"
    private fun entry(o: JSONObject?, key: String, regex: Regex): String =
        (o?.opt(key) as? String)?.takeIf { it.length <= 256 && regex.matches(it) } ?: "unknown"

    fun write(report: Report, out: OutputStream, session: String? = null, maxBytes: Long = MAX_REPORT_TEXT_BYTES) {
        require(maxBytes in 1024..MAX_REPORT_TEXT_BYTES)
        val w = Writer(out, maxBytes)
        val target = report.target
        val pkg = safeIdentifier(target.optString("package")) ?: error("Invalid package")
        w.line(MAGIC.trimEnd())
        w.line("Target package: $pkg")
        w.line("Observed at: ${utc(report.timestamp)}")
        w.line("Source: ${value(target,"source",setOf("installed","imported-apk","imported-apk-set"))}")
        w.line("Version: ${id(target,"versionName")} / code ${count(target,"versionCode")}")
        w.line("SDK min / target / device: ${count(target,"minSdk")} / ${count(target,"targetSdk")} / ${count(report.capabilities,"androidApi")}")
        w.line("APK parts: ${report.files.length()}; declared permission rows: ${listSize(target.optJSONArray("permissions"))}; component rows: ${listSize(target.optJSONArray("components"))}")
        w.line("This is selected-target static metadata plus optional explicitly recorded observations; neither declarations nor markers prove internal function execution.")
        w.line("")

        w.line("[Capabilities]")
        val currentRoot = report.capabilities.optJSONObject("root")
        val priorRoot = report.capabilities.optJSONObject("rootPreviousObservation")
        val root = currentRoot ?: priorRoot
        w.line("Root capability scope: " + when { currentRoot != null -> "recorded capability probe"; priorRoot != null -> "previous observation; not current scan"; else -> "unknown" })
        w.line("Root capability probe: ${value(root,"status",setOf("granted","not_root","denied_or_unavailable","timeout","cancelled"))}")
        w.line("SELinux probe: ${value(root,"selinuxMode",setOf("enforcing","permissive","disabled","unknown"))}; observed: ${utc(root?.optString("utc"))}")
        w.line("Root capability only; no claim that root was used for target analysis.")
        w.line("Private files, memory dumps, method bodies/call graph, credentials, payloads, raw logs and server endpoints are not collected in this text report.")
        w.line("Signer certificates are not a trust or malware verdict.")
        val signers = target.optJSONArray("signerSha256")
        if (signers == null || signers.length() == 0) w.line("Signer SHA-256: unknown")
        else {
            for (i in 0 until minOf(signers.length(), 64)) {
                val digest = (signers.opt(i) as? String)?.takeIf { it.matches(hashPattern) }
                if (digest != null) w.line("Signer SHA-256: ${digest.lowercase()}") else w.omit()
            }
            if (signers.length() > 64) w.omit()
        }

        w.line("")
        w.line("[Declared permissions] (grant state at scan time only)")
        w.line("Source inventory truncated: ${bool(target,"permissionsInventoryTruncated")}")
        target.optJSONArray("permissions")?.let { permissions ->
            for (i in 0 until minOf(permissions.length(), MAX_NAMES)) {
                val p = permissions.optJSONObject(i)
                val name = safeIdentifier(p?.optString("name"))
                if (name == null) w.omit() else w.line("- $name | grant=${value(p,"grant",setOf("granted","not-granted","not-applicable","unknown"))}")
            }
            if (permissions.length() > MAX_NAMES) w.omit()
        } ?: w.line("Unknown; no permission array.")

        w.line("")
        w.line("[Declared manifest components] (not observed lifecycle)")
        w.line("Source inventory truncated: ${bool(target,"componentInventoryTruncated")}")
        target.optJSONArray("components")?.let { components ->
            for (i in 0 until minOf(components.length(),MAX_NAMES)) {
                val c = components.optJSONObject(i)
                val name = safeIdentifier(c?.optString("name"))
                if (name == null) w.omit() else w.line("- ${value(c,"kind",setOf("activity","service","receiver","provider"))} $name | exported=${bool(c,"exported")} enabled=${bool(c,"enabled")}")
            }
            if (components.length() > MAX_NAMES) w.omit()
        } ?: w.line("Unknown; no component array.")

        w.line("")
        w.line("[APK structure and native headers]")
        for (i in 0 until minOf(report.files.length(),MAX_PARTS)) {
            val f = report.files.optJSONObject(i)
            if (f == null) { w.omit(); continue }
            val part = entry(f,"part",partPattern)
            val hash = entry(f,"sha256",hashPattern)
            w.line("- APK $part | bytes=${count(f,"bytes")} entries=${count(f,"zipEntries")} SHA-256=$hash manifest=${bool(f,"androidManifestPresent")} truncated=${bool(f,"inventoryTruncated")}")
            val structure = f.optJSONObject("advancedStructure")
            if (structure == null) {
                w.line("  Advanced structure: unknown")
                continue
            }
            w.line("  Coverage: ${value(structure,"status",setOf("completed","partial"))}; DEX observed/skipped-or-too-short=${count(structure,"dexEntriesObserved")}/${count(structure,"dexEntriesSkippedOrTooShort")}; native observed/skipped=${count(structure,"nativeEntriesObserved")}/${count(structure,"nativeEntriesSkipped")}")
            structure.optJSONArray("dex")?.let { dex ->
                for (j in 0 until minOf(dex.length(),300)) {
                    val d = dex.optJSONObject(j) ?: continue
                    val dexStatus = entry(d,"status",smallStatus)
                    w.line("  DEX ${entry(d,"entry",dexPattern)} | status=$dexStatus version=${id(d,"dexVersion")} declared classes=${count(d,"declaredClasses")} methods=${count(d,"declaredMethods")} fields=${count(d,"declaredFields")} referenced method IDs not declared here=${count(d,"methodIdsNotDeclaredInThisDex")}")
                    if (dexStatus != "observed") w.line("    reason=${entry(d,"reason",smallStatus)}")
                    w.line("    package count=${count(d,"knownPackages")} class list truncated=${bool(d,"classesTruncated")} package list truncated=${bool(d,"packagesTruncated")}")
                }
                if (dex.length() > 300) w.omit()
            }
            structure.optJSONArray("native")?.let { libs ->
                for (j in 0 until minOf(libs.length(),300)) {
                    val lib = libs.optJSONObject(j) ?: continue
                    w.line("  Native ${entry(lib,"entry",nativePattern)} | status=${entry(lib,"status",smallStatus)} ELF=${id(lib,"elfClass")} architecture=${id(lib,"architecture")} ABI agreement=${bool(lib,"abiHeaderAgreement")}; section/program headers=${count(lib,"sectionHeaderCount")}/${count(lib,"programHeaderCount")}")
                }
                if (libs.length() > 300) w.omit()
            }
        }
        if (report.files.length() > MAX_PARTS) w.omit()
        w.line("Individual class names and method bodies are intentionally omitted; use the full bounded ZIP for additional structural inventory.")

        w.line("")
        w.line("[Recorded observations]")
        if (!sessionValid(session,pkg)) {
            w.line(if (session.isNullOrBlank()) "No session attached (timeline); see separate OS observations below if available." else "Session omitted: invalid, oversized, or target mismatch; see separate OS observations below if available.")
            if (!session.isNullOrBlank()) w.omit()
        } else {
            val rows = session!!.lineSequence().filter { it.isNotBlank() }
            var count = 0
            for (line in rows) {
                checkCancelled()
                val row = JSONObject(line)
                count++
                val category = (row.optString("category")).takeIf { smallStatus.matches(it) } ?: "unknown"
                val details = row.optJSONObject("details")
                val observed = when(category) {
                    "marker" -> "user-reported"
                    "device_memory","device_connectivity" -> "observed device aggregate; target attribution unknown"
                    "session_start","session_end","pause","resume","recording_gap" -> "recorder state"
                    else -> "additional observation; details omitted by text allowlist"
                }
                val prefix = "- seq=${count(row,"sequence")} utc=${utc(row.optString("utc"))} elapsedMs=${count(row,"elapsedRealtimeMs")} category=$category | $observed"
                val suffix = when(category) {
                    "marker" -> " label=${value(details,"label",SessionMarker.entries.map{it.name}.toSet()+setOf("CUSTOM"))} number=${count(details,"markerNumber")}"
                    "device_memory" -> " RAM totalBytes=${count(details,"totalBytes")} availableBytes=${count(details,"availableBytes")} lowMemory=${bool(details,"lowMemory")}"
                    "device_connectivity" -> " connected=${bool(details,"connected")} validated=${bool(details,"validated")} transport=${value(details,"transport",setOf("wifi","cellular","ethernet","vpn","other","none"))}"
                    "session_end" -> " droppedEvents=${count(details,"droppedEvents")} reason=${value(details,"reason",setOf("user","duration_limit","event_limit","service_destroyed","permission_lost","storage_error"))}"
                    "recording_gap" -> " gap duration unknown; recorder interrupted"
                    else -> ""
                }
                w.line(prefix+suffix)
            }
            w.line("Attached session events: $count; device aggregate measurements are not per-app traffic. User markers are not automated target traces. Per-app traffic and internal behavior remain unknown unless explicitly evidenced.")
        }
        w.line("")
        w.line("[OS observations] (optional, separate from marker timeline)")
        val observations = report.capabilities.optJSONObject("sessionObservations")
        val statuses = setOf("observed","partial","unavailable","not_requested")
        val life = observations?.optJSONObject("lifecycle")
        if (life == null || ((life.optString("status") in setOf("observed","partial") || !life.isNull("targetPackage")) && life.optString("targetPackage") != pkg)) {
            w.line("Selected-package lifecycle: unknown (not attached or target mismatch).")
            if (life != null) w.omit()
        } else {
            val status = value(life,"status",statuses)
            w.line("Selected-package lifecycle status=$status reason=${value(life,"reason",observationReasons)} | requested wall time ms=${count(life,"requestedStartWallMs")}..${count(life,"requestedEndWallMs")}")
            val events = life.optJSONArray("events")
            if (status in setOf("observed","partial") && events != null) {
                for (i in 0 until minOf(events.length(),MAX_RECORDS)) {
                    val event = events.optJSONObject(i) ?: continue
                    w.line("- type=${value(event,"type",setOf("activity_resumed","activity_paused","activity_stopped","foreground_service_started","foreground_service_stopped"))} utc=${utc(event.optString("utc"))} wallTimestampMs=${count(event,"wallTimestampMs")}")
                }
                if (events.length() > MAX_RECORDS) w.omit()
                w.line("Lifecycle event count: ${events.length()} (package and timestamps only; no class or internal calls).")
            } else w.line("Lifecycle events: unknown; unavailable does not mean no activity.")
        }
        val uidNetwork = observations?.optJSONObject("uidNetwork")
        if (uidNetwork == null || ((uidNetwork.optString("status") in setOf("observed","partial") || !uidNetwork.isNull("targetPackage")) && uidNetwork.optString("targetPackage") != pkg)) {
            w.line("Selected-package UID aggregate traffic: unknown (not attached or target mismatch).")
            if (uidNetwork != null) w.omit()
        } else {
            val status = value(uidNetwork,"status",statuses)
            w.line("UID aggregate traffic status=$status reason=${value(uidNetwork,"reason",observationReasons)} | requested wall time ms=${count(uidNetwork,"requestedStartWallMs")}..${count(uidNetwork,"requestedEndWallMs")}")
            w.line("Target attribution unknown: shared UID/UID reuse possible. No endpoints or payloads.")
            val transports = uidNetwork.optJSONArray("transports")
            if (status in setOf("observed","partial") && transports != null) {
                for (i in 0 until minOf(transports.length(),2)) {
                    val t = transports.optJSONObject(i) ?: continue
                    val transportStatus = value(t,"status",setOf("observed","partial","unavailable"))
                    val rx = if (transportStatus in setOf("observed","partial")) count(t,"rxBytes") else "unknown"
                    val tx = if (transportStatus in setOf("observed","partial")) count(t,"txBytes") else "unknown"
                    w.line("- transport=${value(t,"transport",setOf("wifi","mobile"))} status=$transportStatus rxBytes=$rx txBytes=$tx reason=${value(t,"reason",observationReasons)} bucketCount=${count(t,"bucketCount")} firstBucketStartWallMs=${count(t,"firstBucketStartWallMs")} lastBucketEndWallMs=${count(t,"lastBucketEndWallMs")}")
                }
                if (transports.length() > 2) w.omit()
            } else w.line("Traffic bytes: unknown; unavailable does not mean zero.")
        }

        val comparison=report.capabilities.optJSONObject("selectedSessionComparison")
        if(comparison!=null){
            w.line("[Selected session comparison]")
            w.line("Before session: "+entry(comparison,"beforeSession",sessionIdPattern)+" / after: "+entry(comparison,"afterSession",sessionIdPattern))
            val delta=comparison.opt("markerCountDelta") as? Number
            w.line("User-reported marker count delta: "+(delta?.toInt()?.toString()?:"unknown")+"; no causal inference.")
        }
        val visual=report.capabilities.optString("reviewedVisualEvidence")
        if(visual.length in 1..4096&&visual.startsWith("WutInspector — manual reviewed screenshot comparison")){
            w.line("[Explicitly reviewed visual comparison; no images or filenames]")
            // Only generated fixed-format numeric/status lines, never free text from image contents.
            val allowedPrefixes=listOf("Status: ","Grid: ","Exact RGB difference: ","RGB difference with max channel change > ")
            visual.lines().filter{line->allowedPrefixes.any{line.startsWith(it)}&&line.length<180&&line.matches(Regex("[A-Za-z0-9 .:;%_>×=-]+"))}.forEach(w::line)
            w.line("Pixel changes are visual observations, not touches, internal calls or causation.")
        }
        w.line("")
        w.line("Text contains no raw APK, arbitrary strings, arbitrary file paths, passwords, tokens, screenshots or payloads; it is a compact, allowlisted companion to the full ZIP.")
        w.finish()
    }

    private fun sessionValid(session: String?, pkg: String): Boolean {
        if (session.isNullOrBlank() || session.length > MAX_REPORT_TEXT_BYTES || session.toByteArray(Charsets.UTF_8).size > MAX_REPORT_TEXT_BYTES) return false
        var count = 0
        var sessionId: String? = null
        for (line in session.lineSequence().filter { it.isNotBlank() }) {
            checkCancelled()
            if (++count > MAX_RECORDS || line.length > 4096) return false
            val row = runCatching { JSONObject(line) }.getOrNull() ?: return false
            val current = row.optString("sessionId")
            if (row.optString("targetPackage") != pkg || !sessionIdPattern.matches(current) || (sessionId != null && sessionId != current)) return false
            sessionId = current
        }
        return count > 0
    }
}

internal object ReportTextIntegrity {
    /** Verify strict UTF-8, file size, format and the exact preceding bytes' SHA-256. */
    fun verify(file: File) {
        require(file.length() in 1..MAX_REPORT_TEXT_BYTES)
        val bytes = file.inputStream().use { input ->
            java.io.ByteArrayOutputStream().also { copyLimited(input,it,MAX_REPORT_TEXT_BYTES) }.toByteArray()
        }
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        require(text.startsWith(ReportTextExport.MAGIC))
        val index = text.lastIndexOf(ReportTextExport.FOOTER)
        require(index > 0)
        val footer = text.substring(index+ReportTextExport.FOOTER.length)
        require(footer.matches(Regex("[a-f0-9]{64}\\n")))
        val body = text.substring(0,index).toByteArray(Charsets.UTF_8)
        check(sha256(body) == footer.trimEnd()) { "Text report checksum mismatch" }
    }
}
