package com.wutinspector.app

import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageEventsQuery
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
import android.provider.Settings

/**
 * Explicit user-authorized, selected target and bounded session-time observation.
 * Call collectors on a worker thread. No background monitoring or privilege elevation.
 */
internal class AuthorizedUsageObservation(context:Context) {
    private val app=context.applicationContext
    fun settingsIntent()=Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
    fun hasUsageAccess():Boolean=runCatching{
        val ops=app.getSystemService(AppOpsManager::class.java) ?: return false
        @Suppress("DEPRECATION")
        val mode=if(Build.VERSION.SDK_INT>=29)ops.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,app.applicationInfo.uid,app.packageName
        )else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,app.applicationInfo.uid,app.packageName)
        mode==AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    private fun validTarget(target:String):Boolean=
        UsageObservationBounds.validTarget(target) && runCatching{
            @Suppress("DEPRECATION")
            app.packageManager.getApplicationInfo(target,0)
            true
        }.getOrDefault(false)

    private fun gate(target:String,start:Long,end:Long,optedIn:Boolean):Pair<String,String>?=when{
        !optedIn -> "not_requested" to "session_opt_in_required"
        !UsageObservationBounds.validWindow(start,end) || end>System.currentTimeMillis()+1000L -> "unavailable" to "invalid_or_unbounded_session_window"
        !validTarget(target) -> "unavailable" to "selected_target_not_visible_or_installed"
        !hasUsageAccess() -> "unavailable" to "usage_access_not_granted"
        else -> null
    }

    @Suppress("DEPRECATION")
    private fun type(raw:Int):ObservedLifecycleType?=when(raw){
        UsageEvents.Event.MOVE_TO_FOREGROUND -> ObservedLifecycleType.ACTIVITY_RESUMED
        UsageEvents.Event.MOVE_TO_BACKGROUND -> ObservedLifecycleType.ACTIVITY_PAUSED
        UsageEvents.Event.ACTIVITY_STOPPED -> if(Build.VERSION.SDK_INT>=29)ObservedLifecycleType.ACTIVITY_STOPPED else null
        UsageEvents.Event.FOREGROUND_SERVICE_START -> if(Build.VERSION.SDK_INT>=28)ObservedLifecycleType.FOREGROUND_SERVICE_STARTED else null
        UsageEvents.Event.FOREGROUND_SERVICE_STOP -> if(Build.VERSION.SDK_INT>=28)ObservedLifecycleType.FOREGROUND_SERVICE_STOPPED else null
        else -> null
    }

    fun collectLifecycle(target:String,startWallMs:Long,endWallMs:Long,optedIn:Boolean):LifecycleObservation{
        fun result(status:String,reason:String,events:List<ObservedLifecycleEvent> = emptyList())=
            LifecycleObservation(target,startWallMs,endWallMs,status,reason,events)
        gate(target,startWallMs,endWallMs,optedIn)?.let{return result(it.first,it.second)}
        try {
            val manager=app.getSystemService(UsageStatsManager::class.java)
                ?:return result("unavailable","usage_stats_service_missing")
            val rows=if(Build.VERSION.SDK_INT>=35){
                // Android 15+ query restricts package and event types at the OS boundary.
                manager.queryEvents(UsageEventsQuery.Builder(startWallMs,endWallMs)
                    .setPackageNames(target).setEventTypes(
                        UsageEvents.Event.ACTIVITY_RESUMED,UsageEvents.Event.ACTIVITY_PAUSED,
                        UsageEvents.Event.ACTIVITY_STOPPED,UsageEvents.Event.FOREGROUND_SERVICE_START,
                        UsageEvents.Event.FOREGROUND_SERVICE_STOP).build())
            }else manager.queryEvents(startWallMs,endWallMs)
            if(rows==null)return result("unavailable","os_usage_events_unavailable")
            val selected=LifecycleSelection(target,startWallMs,endWallMs)
            val row=UsageEvents.Event()
            var scanned=0
            while(rows.hasNextEvent() && scanned<UsageObservationBounds.MAX_SCANNED_EVENTS){
                if(Thread.currentThread().isInterrupted)return result("unavailable","cancelled")
                if(!rows.getNextEvent(row))return result("unavailable","os_usage_events_read_error")
                scanned++
                // For Android 8–14 the system query has no package filter. Drop
                // unrelated package records immediately; don't examine their fields.
                if(row.packageName!=target)continue
                selected.accept(target,type(row.eventType),row.timeStamp)
                if(selected.truncated)break
            }
            if(!hasUsageAccess())return result("unavailable","usage_access_revoked")
            val truncated=selected.truncated || rows.hasNextEvent()
            return when{
                truncated -> result("partial","bounded_os_event_subset",selected.events)
                selected.events.isEmpty() -> result("unavailable","no_matching_os_events_returned")
                else -> result("observed","matching_os_events_returned",selected.events)
            }
        }catch(_:SecurityException){return result("unavailable","usage_access_denied")}
        catch(_:Exception){return result("unavailable","os_usage_query_failed")}
    }

    @Suppress("DEPRECATION")
    fun collectNetwork(target:String,startWallMs:Long,endWallMs:Long,optedIn:Boolean):UidNetworkObservation{
        fun result(status:String,reason:String,transports:List<UidTransportObservation> = emptyList())=
            UidNetworkObservation(target,startWallMs,endWallMs,status,reason,transports)
        gate(target,startWallMs,endWallMs,optedIn)?.let{return result(it.first,it.second)}
        val uid=runCatching{app.packageManager.getApplicationInfo(target,0).uid}.getOrNull()
            ?:return result("unavailable","selected_target_uid_unavailable")
        if(uid<0)return result("unavailable","selected_target_uid_unavailable")
        val manager=app.getSystemService(NetworkStatsManager::class.java)
            ?:return result("unavailable","network_stats_service_missing")
        fun one(transport:String,networkType:Int):UidTransportObservation {
            fun unavailable(reason:String)=UidTransportObservation(transport,"unavailable",reason)
            if(!hasUsageAccess())return unavailable("usage_access_revoked")
            if(Thread.currentThread().isInterrupted)return unavailable("cancelled")
            // Prior to Android 10 the mobile query can require subscriber ID;
            // never obtain such an identifier merely to perform this inspection.
            if(networkType==ConnectivityManager.TYPE_MOBILE && Build.VERSION.SDK_INT<29)
                return unavailable("mobile_aggregate_without_subscriber_unavailable_before_android_10")
            try {
                val stats=manager.queryDetailsForUid(networkType,null,startWallMs,endWallMs,uid)
                    ?:return unavailable("os_uid_buckets_unavailable")
                try {
                    val sum=UidBucketAccumulator(startWallMs,endWallMs)
                    val bucket=NetworkStats.Bucket()
                    var read=0
                    while(stats.hasNextBucket() && read<UsageObservationBounds.MAX_NETWORK_BUCKETS){
                        if(Thread.currentThread().isInterrupted)return unavailable("cancelled")
                        if(!stats.getNextBucket(bucket))return unavailable("os_uid_buckets_read_error")
                        if(bucket.uid!=uid)return unavailable("uid_scope_mismatch")
                        read++
                        sum.add(bucket.startTimeStamp,bucket.endTimeStamp,bucket.rxBytes,bucket.txBytes)
                    }
                    if(stats.hasNextBucket())sum.markTruncated()
                    return sum.observation(transport)
                }finally{stats.close()}
            }catch(_:SecurityException){return unavailable("usage_access_denied")}
            catch(_:Exception){return unavailable("os_uid_query_failed")}
        }
        val parts=listOf(one("wifi",ConnectivityManager.TYPE_WIFI),one("mobile",ConnectivityManager.TYPE_MOBILE))
        if(!hasUsageAccess())return result("unavailable","usage_access_revoked")
        val stillUid=runCatching{app.packageManager.getApplicationInfo(target,0).uid}.getOrNull()
        if(stillUid!=uid)return result("unavailable","selected_target_uid_changed")
        val contributed=parts.any{it.status=="observed"||it.status=="partial"}
        val status=when{
            !contributed->"unavailable"
            parts.all{it.status=="observed"}->"observed"
            else->"partial"
        }
        return result(status,if(contributed)"uid_buckets_are_not_exact_session_traffic" else "no_usable_uid_buckets",parts)
    }
}
