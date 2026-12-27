package com.wutinspector.app

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.*
import java.io.File

/** Standalone session screen: choose authorized target, explicitly start,
 * add fixed safe markers and export a completed timeline using SAF. */
class SessionActivity:Activity() {
    companion object {
        fun intent(context:Context,target:String?=null)=Intent(context,SessionActivity::class.java).apply {
            target?.let { putExtra("initialTarget",it) }
        }
        private const val EXPORT=71
    }
    private val handler=Handler(Looper.getMainLooper())
    private lateinit var body:LinearLayout
    private lateinit var choice:Spinner
    private lateinit var consent:CheckBox
    private lateinit var status:TextView
    private lateinit var timeline:TextView
    private lateinit var picks:List<AndroidAnalyzer.Target>
    private lateinit var start:Button
    private lateinit var pause:Button
    private lateinit var resume:Button
    private lateinit var stop:Button
    private lateinit var launch:Button
    private lateinit var mark:Button
    private lateinit var customMark:Button
    private lateinit var customNumber:Spinner
    private lateinit var export:Button
    private lateinit var marker:Spinner
    private var exportId:String?=null
    private var lastRendered:String?=null
    private val store by lazy { SessionRecorderService.storage(this) }
    private val refresh=object:Runnable {
        override fun run(){ update();handler.postDelayed(this,1000) }
    }
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    private fun text(t:String,size:Float=14f)=TextView(this).apply{
        text=t;textSize=size;setTextColor(Color.rgb(226,239,241));setPadding(0,dp(5),0,dp(5))
    }
    private fun button(t:String, action:()->Unit)=Button(this).apply{
        text=t;isAllCaps=false;minHeight=dp(48);setOnClickListener{action()}
        backgroundTintList=ColorStateList.valueOf(Color.rgb(99,226,213))
        setTextColor(Color.rgb(13,42,42))
    }.also { body.addView(it) }
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        exportId=state?.getString("exportId")
        val scroll=ScrollView(this).apply{isFillViewport=true;setBackgroundColor(Color.rgb(16,23,32))}
        body=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(16),dp(18),dp(24))}
        scroll.addView(body,ViewGroup.LayoutParams(-1,-2));setContentView(scroll)
        scroll.setOnApplyWindowInsetsListener { v,i ->
            @Suppress("DEPRECATION")
            v.setPadding(i.systemWindowInsetLeft,i.systemWindowInsetTop,i.systemWindowInsetRight,i.systemWindowInsetBottom)
            i
        }
        body.addView(text("W / INSPECTOR • บันทึกเซสชัน",23f))
        body.addView(text("เลือกแอปที่มีสิทธิ์ตรวจสอบ • เปิดเองและหยุดเอง\nบันทึกเวลา/หมายเหตุที่เลือก และ RAM/สถานะการเชื่อมต่อรวมทั้งเครื่องเท่านั้น ไม่ใช่ข้อมูลแอปเป้าหมาย\nไม่อ่านหน้าจอ รหัสผ่าน การสัมผัส process หรือข้อมูลเครือข่ายของแอปอื่น"))
        picks=AndroidAnalyzer(this).apps()
        choice=Spinner(this).apply{
            adapter=ArrayAdapter(this@SessionActivity,android.R.layout.simple_spinner_dropdown_item,
                picks.map{"${it.label} · ${it.packageName}"})
        }
        val initial=intent.getStringExtra("initialTarget")
        picks.indexOfFirst { it.packageName==initial }.takeIf { it>=0 }?.let{ choice.setSelection(it) }
        body.addView(choice)
        consent=CheckBox(this).apply{
            text="ฉันได้รับอนุญาตให้ตรวจสอบแอปนี้";setTextColor(Color.WHITE)
        }
        body.addView(consent)
        start=button("เริ่มบันทึก / Start"){startRecording()}
        pause=button("พัก / Pause"){send(SessionRecorderService.PAUSE)}
        resume=button("ทำต่อ / Resume"){send(SessionRecorderService.RESUME)}
        stop=button("หยุด / Stop"){send(SessionRecorderService.STOP)}
        launch=button("เปิดแอปที่เลือก / Open target"){
            val target=SessionRecorderService.snapshot?.target ?: return@button
            try {
                val launchIntent=packageManager.getLaunchIntentForPackage(target) ?: error("unavailable")
                if(SessionRecorderService.snapshot?.phase==SessionPhase.RECORDING)
                    send(SessionRecorderService.MARK,SessionMarker.OPEN_TARGET)
                startActivity(launchIntent)
            } catch(_:Exception){toast("เปิดแอปไม่ได้ / Target unavailable")}
        }
        marker=Spinner(this).apply{
            adapter=ArrayAdapter(this@SessionActivity,android.R.layout.simple_spinner_dropdown_item,
                SessionMarker.entries.map { it.name })
        };body.addView(marker)
        mark=button("บันทึกเหตุการณ์ / Mark"){send(SessionRecorderService.MARK,SessionMarker.entries[marker.selectedItemPosition.coerceAtLeast(0)])}
        body.addView(text("กำหนดหมายเลข Marker เอง (1–99) / Custom marker ID; ไม่เก็บข้อความอิสระ"))
        customNumber=Spinner(this).apply {
            adapter=ArrayAdapter(this@SessionActivity,android.R.layout.simple_spinner_dropdown_item,(1..99).map{it.toString()})
        };body.addView(customNumber)
        customMark=button("บันทึก Marker หมายเลข / Mark ID") {
            runCatching { SessionRecorderService.command(this,SessionRecorderService.CUSTOM_MARK,
                customNumber=customNumber.selectedItemPosition+1) }.onFailure { toast("ส่งคำสั่งไม่ได้") }
        }
        body.addView(text("ภาพหน้าจอ: ยังไม่รองรับในรุ่นนี้ • ต้องมีหน้าตรวจสอบและลบข้อมูลสำคัญก่อนบันทึก"))
        status=text("",16f);body.addView(status)
        export=button("ส่งออก JSONL ล่าสุด / Export latest"){
            val f=store.files().firstOrNull() ?: return@button
            exportId=f.name
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/x-ndjson")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"WutInspector-"+f.name),EXPORT)
        }
        button("กลับ / Back"){finish()}
        body.addView(text("Timeline · 40 ล่าสุด",18f))
        timeline=text("");timeline.setTextIsSelectable(true);body.addView(timeline)
    }
    private fun startRecording() {
        if(!consent.isChecked) {toast("ต้องยืนยันสิทธิ์ก่อน");return}
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),72)
            toast("อนุญาตการแจ้งเตือน แล้วกดเริ่มอีกครั้ง")
            return
        }
        if(getSystemService(NotificationManager::class.java)?.areNotificationsEnabled()!=true) {
            toast("เปิดการแจ้งเตือนก่อน");return
        }
        val target=picks.getOrNull(choice.selectedItemPosition)?.packageName ?: return
        try {SessionRecorderService.command(this,SessionRecorderService.START,target);start.isEnabled=false}
        catch(_:Exception){toast("เริ่มเซสชันไม่ได้")}
    }
    private fun send(action:String,mark:SessionMarker?=null) {
        try{SessionRecorderService.command(this,action,marker=mark)}catch(_:Exception){toast("ส่งคำสั่งไม่ได้")}
    }
    private fun update() {
        val s=SessionRecorderService.snapshot
        choice.isEnabled=s==null;consent.isEnabled=s==null;start.isEnabled=s==null
        pause.isEnabled=s?.phase==SessionPhase.RECORDING
        resume.isEnabled=s?.phase==SessionPhase.PAUSED;stop.isEnabled=s!=null
        mark.isEnabled=s?.phase==SessionPhase.RECORDING;launch.isEnabled=s!=null
        customMark.isEnabled=mark.isEnabled;customNumber.isEnabled=mark.isEnabled
        val latest=store.files().let { files -> if(s!=null) files.firstOrNull { it.name==s.id+".jsonl" } else files.firstOrNull() }
        export.isEnabled=s==null && latest!=null
        status.text=if(s!=null) "${s.phase} · ${s.target}\n${s.events} events · ${s.dropped} dropped"
            else SessionRecorderService.lastError ?: "หยุด / No active session"
        val key="${latest?.name}:${latest?.length()}:${s?.phase}"
        if(key!=lastRendered) {
            lastRendered=key
            timeline.text=runCatching{store.recent(latest).joinToString("\n\n"){
                "${it.optInt("sequence")} · ${it.optString("utc")}\n${it.optString("category")}  + ${it.optLong("elapsedRealtimeMs")} ms\n${it.optJSONObject("details") ?: ""}"
            }}.getOrDefault("อ่านไทม์ไลน์ไม่ได้")
        }
    }
    override fun onResume(){super.onResume()
        if(SessionRecorderService.snapshot==null)runCatching{store.recoverInterrupted(System.currentTimeMillis())}
        handler.post(refresh)
    }
    override fun onPause(){handler.removeCallbacks(refresh);super.onPause()}
    override fun onSaveInstanceState(outState:Bundle){outState.putString("exportId",exportId);super.onSaveInstanceState(outState)}
    @Deprecated("SAF Activity result supports API 26")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=EXPORT || resultCode!=RESULT_OK) return
        val uri=data?.data ?: return
        val f=store.files().firstOrNull{it.name==exportId} ?: return
        val context=applicationContext
        Thread {
            val ok=runCatching { requireNotNull(context.contentResolver.openOutputStream(uri,"w")).use{store.export(f,it)} }.isSuccess
            handler.post{toast(if(ok)"ส่งออกแล้ว / Exported" else "ส่งออกไม่สำเร็จ")}
        }.start()
    }
    private fun toast(t:String){Toast.makeText(this,t,Toast.LENGTH_SHORT).show()}
}
