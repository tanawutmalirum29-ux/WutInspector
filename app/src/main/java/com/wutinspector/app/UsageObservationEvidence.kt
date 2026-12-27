package com.wutinspector.app

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** OS usage evidence only. No selected target class names, process internals, raw logs or traffic contents. */
internal object UsageObservationBounds {
    const val MAX_WINDOW_MS = 30L * 60 * 1000
    const val MAX_LIFECYCLE_EVENTS = 256
    const val MAX_SCANNED_EVENTS = 4096
    const val MAX_NETWORK_BUCKETS = 512
    private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    fun validTarget(target:String):Boolean = target.length in 3..255 && packagePattern.matches(target)
    fun validWindow(start:Long,end:Long):Boolean =
        start > 0 && end > start && end-start <= MAX_WINDOW_MS
    fun during(timestamp:Long,start:Long,end:Long):Boolean = timestamp >= start && timestamp < end
}

internal enum class ObservedLifecycleType(val wire:String) {
    ACTIVITY_RESUMED("activity_resumed"),
    ACTIVITY_PAUSED("activity_paused"),
    ACTIVITY_STOPPED("activity_stopped"),
    FOREGROUND_SERVICE_STARTED("foreground_service_started"),
    FOREGROUND_SERVICE_STOPPED("foreground_service_stopped")
}

internal data class ObservedLifecycleEvent(val type:ObservedLifecycleType,val timestampMs:Long) {
    fun toJson()=JSONObject()
        .put("type",type.wire)
        .put("utc",Instant.ofEpochMilli(timestampMs).toString())
        .put("wallTimestampMs",timestampMs)
}

/** Selection filter intentionally discards even the package name from individual outputs. */
internal class LifecycleSelection(private val target:String,private val start:Long,private val end:Long) {
    private val accepted=mutableListOf<ObservedLifecycleEvent>()
    var truncated=false;private set
    val events:List<ObservedLifecycleEvent> get()=accepted.sortedBy{it.timestampMs}
    fun accept(packageName:String?,type:ObservedLifecycleType?,timestamp:Long) {
        if(packageName!=target || type==null || !UsageObservationBounds.during(timestamp,start,end)) return
        if(accepted.size >= UsageObservationBounds.MAX_LIFECYCLE_EVENTS) {truncated=true;return}
        accepted+=ObservedLifecycleEvent(type,timestamp)
    }
}

internal data class LifecycleObservation(
    val target:String,
    val startWallMs:Long,
    val endWallMs:Long,
    val status:String,
    val reason:String,
    val events:List<ObservedLifecycleEvent> = emptyList()
) {
    fun toJson()=JSONObject().put("schemaVersion",1)
        .put("source","android_usage_stats_manager")
        .put("scope","selected_package_lifecycle_only")
        .put("targetPackage",target.takeIf(UsageObservationBounds::validTarget) ?: JSONObject.NULL)
        .put("requestedStartWallMs",startWallMs).put("requestedEndWallMs",endWallMs)
        .put("status",status).put("reason",reason)
        .put("events",JSONArray(events.map{it.toJson()}))
        .put("limitations",JSONArray(listOf(
            "OS usage events only; class names, activity contents and internal method calls are not collected.",
            "System events can be delayed, missing or inaccessible; no events returned is not proof of inactivity.",
            "No raw logs, private app data or root access are used."
        )))
}

internal data class UidTransportObservation(
    val transport:String,val status:String,val reason:String,
    val rxBytes:Long?=null,val txBytes:Long?=null,val bucketCount:Int=0,
    val firstBucketStartWallMs:Long?=null,val lastBucketEndWallMs:Long?=null
) {
    fun toJson()=JSONObject()
        .put("transport",transport).put("status",status).put("reason",reason)
        .put("rxBytes",rxBytes ?: JSONObject.NULL).put("txBytes",txBytes ?: JSONObject.NULL)
        .put("bucketCount",bucketCount)
        .put("firstBucketStartWallMs",firstBucketStartWallMs ?: JSONObject.NULL)
        .put("lastBucketEndWallMs",lastBucketEndWallMs ?: JSONObject.NULL)
}

/** Never infer exact session bytes by extrapolating coarse OS buckets. */
internal class UidBucketAccumulator(private val start:Long,private val end:Long) {
    private var rx=0L
    private var tx=0L
    private var count=0
    private var first:Long?=null
    private var last:Long?=null
    private var invalid=false
    private var partial=false
    fun add(bucketStart:Long,bucketEnd:Long,rxBytes:Long,txBytes:Long) {
        if(count>=UsageObservationBounds.MAX_NETWORK_BUCKETS) { partial=true;return }
        if(bucketStart<start || bucketEnd>end || bucketEnd<=bucketStart ||
            rxBytes<0 || txBytes<0 || (last?.let{bucketStart<it}==true)) {
            invalid=true;return
        }
        if(Long.MAX_VALUE-rx<rxBytes || Long.MAX_VALUE-tx<txBytes) {invalid=true;return}
        rx+=rxBytes;tx+=txBytes;count++
        if(first==null)first=bucketStart
        last=bucketEnd
    }
    fun markTruncated(){partial=true}
    fun observation(transport:String):UidTransportObservation {
        if(invalid) return UidTransportObservation(transport,"unavailable","unusable_or_overlapping_os_buckets")
        if(count==0)return UidTransportObservation(transport,"unavailable","no_complete_os_buckets_in_window")
        return UidTransportObservation(transport,if(partial)"partial" else "observed",
            if(partial)"bounded_bucket_subset" else "complete_buckets_returned_by_os",
            rx,tx,count,first,last)
    }
}

internal data class UidNetworkObservation(
    val target:String,val startWallMs:Long,val endWallMs:Long,
    val status:String,val reason:String,
    val transports:List<UidTransportObservation> = emptyList()
) {
    fun toJson()=JSONObject()
        .put("schemaVersion",1).put("source","android_network_stats_manager")
        .put("scope","selected_package_uid_aggregate")
        .put("targetAttribution","unknown_shared_uid_or_uid_reuse")
        .put("targetPackage",target.takeIf(UsageObservationBounds::validTarget) ?: JSONObject.NULL)
        .put("requestedStartWallMs",startWallMs).put("requestedEndWallMs",endWallMs)
        .put("status",status).put("reason",reason)
        .put("transports",JSONArray(transports.map{it.toJson()}))
        .put("limitations",JSONArray(listOf(
            "UID-level aggregates only; possibly shared UID and not provable package-specific bytes.",
            "OS buckets are coarse and may be delayed. Short sessions may have no complete buckets.",
            "Unavailable totals are null, not zero. No fine-grained event correlation with network activity.",
            "No IP addresses, domains, ports, packets, payloads, recordings or subscriber identifiers collected."
        )))
}
