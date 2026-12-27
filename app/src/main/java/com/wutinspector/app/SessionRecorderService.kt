package com.wutinspector.app

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock

/** Explicitly user-started local session. No auto restart after kill/reboot. */
class SessionRecorderService : Service() {
    companion object {
        private const val CHANNEL="interactive_recording"
        private const val NOTICE=701
        internal const val START="com.wutinspector.session.START"
        internal const val PAUSE="com.wutinspector.session.PAUSE"
        internal const val RESUME="com.wutinspector.session.RESUME"
        internal const val STOP="com.wutinspector.session.STOP"
        internal const val MARK="com.wutinspector.session.MARK"
        internal const val CUSTOM_MARK="com.wutinspector.session.CUSTOM_MARK"
        internal const val TARGET="target"
        internal const val MARKER="marker"
        @Volatile internal var snapshot: SessionSnapshot? = null; private set
        @Volatile internal var lastError: String? = null; private set
        internal fun command(context:Context, action:String, target:String?=null, marker:SessionMarker?=null, customNumber:Int?=null, simpleFlow:Boolean=false) {
            val request=Intent(context,SessionRecorderService::class.java).setAction(action).putExtra("simpleFlow",simpleFlow)
            target?.let { request.putExtra(TARGET,it) }
            marker?.let { request.putExtra(MARKER,it.name) }
            customNumber?.let { request.putExtra("markerNumber",it) }
            if(action == START) context.startForegroundService(request)
            else if(snapshot!=null) context.startService(request)
        }
        internal fun storage(context:Context)=SessionStore(java.io.File(context.filesDir,"sessions"))
    }
    private val handler=Handler(Looper.getMainLooper())
    private var engine:SessionEngine?=null
    private var returnToMain=false
    private val store by lazy { storage(this) }
    private val sample=object:Runnable {
        override fun run() {
            val s=engine ?: return
            try {
                if(!notificationsVisible()) { end("permission_lost"); return }
                if(!s.checkDuration()) { end(); return }
                if(s.phase==SessionPhase.RECORDING) {
                    val mem=ActivityManager.MemoryInfo()
                    getSystemService(ActivityManager::class.java)?.getMemoryInfo(mem)
                    s.memory(mem.totalMem,mem.availMem,mem.lowMemory)
                    val cm=getSystemService(android.net.ConnectivityManager::class.java)
                    val caps=cm?.let{it.getNetworkCapabilities(it.activeNetwork)}
                    val transport=when{
                        caps==null->"none"
                        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)->"vpn"
                        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)->"wifi"
                        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)->"cellular"
                        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)->"ethernet"
                        else->"other"
                    }
                    s.connectivity(caps!=null,caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)==true,transport)
                }
                publish()
                if(s.isActive) handler.postDelayed(this,5000) else end()
            } catch(_:Exception) { failed() }
        }
    }
    override fun onBind(p0:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        try {
            when(intent?.action) {
                START -> if(engine==null) {returnToMain=intent.getBooleanExtra("simpleFlow",false);begin(intent.getStringExtra(TARGET))}
                PAUSE -> engine?.pause()
                RESUME -> engine?.resume()
                MARK -> intent.getStringExtra(MARKER)?.let { name ->
                    SessionMarker.entries.firstOrNull { it.name==name }?.let { engine?.mark(it) }
                }
                CUSTOM_MARK -> engine?.customMarker(intent.getIntExtra("markerNumber",0))
                STOP -> { end(); return START_NOT_STICKY }
                else -> if(engine==null) stopSelf()
            }
            publish()
            if(engine?.isActive==false) end()
        } catch(_:Exception) { failed() }
        return START_NOT_STICKY
    }
    private fun notificationsVisible():Boolean {
        val nm=requireNotNull(getSystemService(NotificationManager::class.java))
        return nm.areNotificationsEnabled() &&
            (nm.getNotificationChannel(CHANNEL)?.importance ?: NotificationManager.IMPORTANCE_DEFAULT) != NotificationManager.IMPORTANCE_NONE
    }
    private fun begin(target:String?) {
        lastError=null
        val nm=requireNotNull(getSystemService(NotificationManager::class.java))
        nm.createNotificationChannel(NotificationChannel(CHANNEL,"Interactive session • local",NotificationManager.IMPORTANCE_LOW))
        // Meet the FGS startup deadline even if configuration/authorization became invalid.
        val notification=notice("Preparing authorized session")
        if(Build.VERSION.SDK_INT>=34) startForeground(NOTICE,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTICE,notification)
        if(!notificationsVisible() || target==null || AndroidAnalyzer(this).apps().none { it.packageName==target }) {
            lastError="Target is no longer visible or notifications are disabled."
            end();return
        }
        store.recoverInterrupted(System.currentTimeMillis())
        engine=SessionEngine(target,System::currentTimeMillis,SystemClock::elapsedRealtime,store::append)
        publish()
        handler.post(sample)
    }
    private fun notice(text:String):Notification {
        val destination=if(returnToMain)Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            else SessionActivity.intent(this)
        val open=PendingIntent.getActivity(this,1,destination,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop=PendingIntent.getService(this,2,Intent(this,SessionRecorderService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val paused=engine?.phase==SessionPhase.PAUSED
        val toggle=PendingIntent.getService(this,3,Intent(this,SessionRecorderService::class.java).setAction(if(paused)RESUME else PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val marker=PendingIntent.getService(this,4,Intent(this,SessionRecorderService::class.java).setAction(MARK)
            .putExtra(MARKER,SessionMarker.ACTION.name),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentTitle("WutInspector • Interactive session").setContentText(text)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this,android.R.drawable.ic_menu_close_clear_cancel),"Stop",stop).build())
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this,android.R.drawable.ic_media_pause),if(paused)"Resume" else "Pause",toggle).build())
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this,android.R.drawable.ic_input_add),"Mark action",marker).build())
            .build()
    }
    @android.annotation.SuppressLint("MissingPermission") // FGS only starts with notifications visible; permission revocation stops sampling.
    private fun publish() {
        val s=engine ?: return
        snapshot=SessionSnapshot(s.id,s.target,s.phase,s.sequence,s.dropped)
        getSystemService(NotificationManager::class.java)?.notify(NOTICE,notice(
            "${s.phase.name} · ${s.sequence} events · target context only"))
    }
    private fun end(reason:String="user") {
        handler.removeCallbacks(sample)
        runCatching { engine?.stop(reason) }.onFailure { lastError="Local session write failed; gap recovery required." }
        engine=null
        snapshot=null
        stopForeground(STOP_FOREGROUND_REMOVE);stopSelf()
    }
    private fun failed() { lastError="Local recording failed; partial timeline retained.";end("storage_error") }
    override fun onDestroy() {
        handler.removeCallbacks(sample)
        runCatching { engine?.stop("service_destroyed") }
        engine=null;snapshot=null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
internal data class SessionSnapshot(val id:String,val target:String,val phase:SessionPhase,val events:Int,val dropped:Int)
