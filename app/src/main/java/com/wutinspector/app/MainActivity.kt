package com.wutinspector.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.*
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Linear primary flow. Reports and prepared exports are durable, not Activity fields alone. */
class MainActivity:Activity() {
    private val executor=Executors.newSingleThreadExecutor()
    private val handler=Handler(Looper.getMainLooper())
    private var work:Future<*>?=null
    private var generation=0
    private var activeReport:Report?=null
    private var rootObservation:RootCapability.Observation?=null
    private var english=false
    private var screen="loading"
    private var startingSession=false
    private var stoppingSession=false
    private var sessionKey=""
    private var pendingImport:android.net.Uri?=null
    private var requestedRecording=false
    private var comparisonForExport:JSONObject?=null
    private lateinit var root:LinearLayout
    private lateinit var content:LinearLayout
    private lateinit var status:TextView
    private lateinit var scroll:ScrollView
    private val surface=Color.rgb(28,40,52)
    private val mint=Color.rgb(99,226,213)
    private val white=Color.rgb(234,241,246)
    private val muted=Color.rgb(166,187,199)
    private val analyzer by lazy { AndroidAnalyzer(applicationContext) }
    private val reportStore by lazy { LocalReportStore(applicationContext) }
    private val exports by lazy { LocalReportExport(applicationContext) }
    private val prefs by lazy { getSharedPreferences("linear-workflow",MODE_PRIVATE) }
    private fun tr(th:String,en:String)=if(english)en else th
    private fun dp(value:Int)=(value*resources.displayMetrics.density+.5f).toInt()

    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        english=getPreferences(MODE_PRIVATE).getBoolean("english",false)
        requestedRecording=state?.getBoolean("requestedRecording")?:false
        root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(Color.rgb(16,23,32))}
        root.setOnApplyWindowInsetsListener{v,i ->
            @Suppress("DEPRECATION")
            v.setPadding(i.systemWindowInsetLeft,i.systemWindowInsetTop,i.systemWindowInsetRight,i.systemWindowInsetBottom);i
        }
        setContentView(root)
        if(Build.VERSION.SDK_INT>=33){
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT){
                if(!handleBack())finish()
            }
        }
        page(tr("กำลังเปิด WutInspector","Opening WutInspector"),"loading")
        work=executor.submit{
            // Recover only stopped/interrupted old sessions, never restart them.
            if(SessionRecorderService.snapshot==null)runCatching{SessionRecorderService.storage(this).recoverInterrupted(System.currentTimeMillis())}
            val restored=runCatching{reportStore.load()}.getOrNull()
            runOnUiThread{
                if(isDestroyed)return@runOnUiThread
                work=null;activeReport=restored
                val incoming=pendingImport;pendingImport=null
                if(incoming!=null){importApk(incoming)}
                else if(restored!=null&&(prefs.getBoolean("showReport",false)||SessionRecorderService.snapshot?.target==restored.target.optString("package")))showReport()
                else home()
            }
        }
    }
    override fun onSaveInstanceState(outState:Bundle){outState.putBoolean("requestedRecording",requestedRecording);super.onSaveInstanceState(outState)}
    private fun text(value:String,size:Float=15f,color:Int=white,bold:Boolean=false)=TextView(this).apply {
        text=value;textSize=size;setTextColor(color);setPadding(0,dp(4),0,dp(4));if(bold)setTypeface(typeface,Typeface.BOLD)
    }
    private fun panel()=LinearLayout(this).apply{
        orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(12),dp(16),dp(12))
        background=GradientDrawable().apply{setColor(surface);cornerRadius=dp(16).toFloat()}
    }
    private fun add(v:View,parent:LinearLayout=content){parent.addView(v,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(8)})}
    private fun button(label:String,parent:LinearLayout=content,primary:Boolean=true,action:()->Unit):Button{
        val v=Button(this).apply{
            text=label;isAllCaps=false;textSize=15f;minHeight=dp(48)
            setTextColor(if(primary)Color.rgb(13,42,42) else white)
            backgroundTintList=ColorStateList.valueOf(if(primary)mint else surface);setOnClickListener{action()}
        }
        add(v,parent);return v
    }
    private fun page(title:String,route:String){
        screen=route;root.removeAllViews()
        val header=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(8),dp(18),dp(2))}
        header.addView(text("W  /  INSPECTOR     v"+BuildConfig.VERSION_NAME,13f,mint,true))
        header.addView(text(title,24f,white,true));root.addView(header)
        status=text("",13f,muted).apply{setPadding(dp(18),0,dp(18),dp(2));visibility=View.GONE}
        root.addView(status)
        scroll=ScrollView(this).apply{isFillViewport=true;clipToPadding=false}
        content=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(8),dp(18),dp(16))}
        scroll.addView(content,ViewGroup.LayoutParams(-1,-2));root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
    }
    private fun message(value:String){status.text=value;status.visibility=if(value.isBlank())View.GONE else View.VISIBLE}
    private fun toast(value:String)=Toast.makeText(this,value,Toast.LENGTH_LONG).show()

    private fun home(){
        prefs.edit().putBoolean("showReport",false).apply()
        page(tr("เลือกแอปที่จะวิเคราะห์","Choose a target"),"home")
        add(text(tr("1 เลือกแอป  •  2 วิเคราะห์  •  3 ส่งออก","1 Choose  •  2 Analyze  •  3 Export"),15f,mint,true))
        button(tr("เลือกแอปในเครื่อง","Choose installed app")){picker()}
        button(tr("นำเข้า APK / XAPK / APKS","Import APK / XAPK / APKS"),primary=false){openApk()}
        activeReport?.let{report->
            val card=panel()
            add(text(tr("รายงานล่าสุด","Latest saved report"),14f,muted),card)
            add(text(report.target.optString("package"),16f,white,true),card)
            button(tr("เปิดผลตรวจล่าสุด","Open last report"),card){showReport()}
            add(card)
        }
        button(tr("เพิ่มเติม","More"),primary=false){more()}
        add(text(tr("วิเคราะห์เฉพาะแอปที่ได้รับอนุญาต • ไม่แก้ไขแอป • ไม่ส่งข้อมูลอัตโนมัติ",
            "Authorized targets only • No app modification • No automatic upload"),13f,muted))
    }
    private fun more(){
        page(tr("เพิ่มเติม","More"),"more")
        button(tr("โปรเจกต์วิเคราะห์","Analysis projects"),primary=false){startActivity(Intent(this,ProjectsActivity::class.java).putExtra("english",english))}
        button(tr("ความสามารถและ Root","Capabilities & Root"),primary=false){capabilityPage()}
        button(tr("อนุญาตข้อมูลการใช้งาน Android","Android usage observation"),primary=false){usageSettings()}
        button(tr("เซสชันและ Marker ขั้นสูง","Advanced session"),primary=false){startActivity(SessionActivity.intent(this))}
        button(tr("เปรียบเทียบภาพหน้าจอ","Compare screenshots"),primary=false){
            startActivity(Intent(this,ScreenshotReviewActivity::class.java).putExtra(ScreenshotReviewActivity.EXTRA_ENGLISH,english))
        }
        button(if(english)"ภาษาไทย" else "English",primary=false){english=!english;getPreferences(MODE_PRIVATE).edit().putBoolean("english",english).apply();home()}
        button(tr("กลับ","Back"),primary=false){home()}
    }
    private fun usageSettings(){
        page(tr("เก็บหลักฐานจาก Android","Android usage evidence"),"usage")
        val observer=AuthorizedUsageObservation(applicationContext)
        add(text(tr("เมื่อเปิดและอนุญาต Usage Access แอปจะเก็บเฉพาะประเภทเหตุการณ์ Lifecycle ของแอปที่เลือก และสถิติรวมตาม UID เมื่อ Android รองรับ ไม่บันทึกชื่อคลาส การแตะ รหัสผ่าน หรือปลายทางเครือข่าย",
            "With explicit Usage Access and opt-in, collect only selected-target lifecycle event types and UID aggregates where Android permits. No class names, touches, credentials or endpoints."),14f,muted))
        add(text(tr("สิทธิ์ Android: ","Android permission: ")+(if(observer.hasUsageAccess())tr("เปิดแล้ว","Granted") else tr("ยังไม่ได้อนุญาต","Not granted")),15f,mint,true))
        val opt=CheckBox(this).apply{
            text=tr("เปิดการเก็บหลักฐานในเซสชันใหม่","Enable observation for next recorded session")
            setTextColor(white);isChecked=prefs.getBoolean("usageOptIn",false)
            setOnCheckedChangeListener{_,checked->prefs.edit().putBoolean("usageOptIn",checked).apply()}
        }
        add(opt)
        button(tr("เปิดหน้าขอสิทธิ์ Android","Open Android Usage Access settings")){
            runCatching{startActivity(observer.settingsIntent())}.onFailure{toast(tr("ไม่พบเมนูสิทธิ์บนเครื่องนี้","Settings unavailable on this device"))}
        }
        button(tr("กลับ","Back"),primary=false){more()}
    }
    private fun capabilityPage(){
        page(tr("ความสามารถและ Root","Capabilities & Root"),"root")
        val last=runCatching{prefs.getString("rootObservation",null)?.let{JSONObject(it)}}.getOrNull()
        add(text(analyzer.capabilities().apply{rootObservation?.let{put("root",it.json())}?:last?.let{put("rootPreviousObservation",it)}}.toString(2),13f))
        add(text(tr("ตรวจ UID และสถานะ SELinux ด้วยคำสั่งคงที่ ไม่อ่านข้อมูลแอปอื่น","Fixed UID/SELinux capability probes; no other app data."),13f,muted))
        button(tr("ทดสอบสิทธิ์ Root","Probe root capability")){
            if(work?.isDone==false)return@button
            android.app.AlertDialog.Builder(this).setTitle(tr("ตรวจสิทธิ์ Root","Check root permission"))
                .setMessage(tr("ใช้ id -u และ getenforce เท่านั้น คุณปฏิเสธได้","Only fixed id -u and getenforce; you may decline."))
                .setNegativeButton(tr("ยกเลิก","Cancel"),null).setPositiveButton(tr("ตรวจสอบ","Probe")){_,_->
                    val token=++generation;message(tr("กำลังตรวจ Root…","Checking root…"))
                    work=executor.submit{
                        val result=RootCapability.diagnostics()
                        runOnUiThread{
                            if(isDestroyed||token!=generation)return@runOnUiThread
                            work=null;rootObservation=result;prefs.edit().putString("rootObservation",result.json().toString()).apply()
                            capabilityPage();message("Root: "+result.root.name+" • SELinux: "+result.selinux.name)
                        }
                    }
                }.show()
        }
        button(tr("ยกเลิกการตรวจ Root","Cancel root probe"),primary=false){
            if(work?.isDone==false){++generation;work?.cancel(true);work=null;message(tr("ยกเลิกแล้ว","Cancelled"))}
        }
        button(tr("กลับ","Back"),primary=false){if(work?.isDone==false){++generation;work?.cancel(true);work=null};more()}
    }
    private fun picker(){
        page(tr("แตะแอปเพื่อวิเคราะห์","Tap an app to analyze"),"picker")
        val search=EditText(this).apply{hint=tr("ค้นหาชื่อหรือ package","Search name or package");setSingleLine(true);setTextColor(white);setHintTextColor(muted)}
        add(search);button(tr("กลับ","Back"),primary=false){home()}
        val rows=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL};add(rows)
        // PackageManager enumeration is local and limited to visible launchers.
        val targets=analyzer.apps()
        fun populate(query:String){
            rows.removeAllViews()
            val matching=targets.filter{it.label.contains(query,true)||it.packageName.contains(query,true)}
            for(target in matching){
                val card=panel().apply{isClickable=true;isFocusable=true;contentDescription=tr("วิเคราะห์ ","Analyze ")+target.packageName}
                add(text(target.label,16f,white,true),card);add(text(target.packageName,12f,muted),card)
                card.setOnClickListener{analyse{analyzer.installed(target.packageName)}}
                add(card,rows)
            }
            if(matching.isEmpty())add(text(tr("ไม่พบแอป","No visible app matches")),rows)
        }
        populate("")
        search.addTextChangedListener(object:android.text.TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){populate(s?.toString().orEmpty())}
            override fun afterTextChanged(s:android.text.Editable?){}
        })
    }
    private fun openApk(){
        val intent=Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        try{@Suppress("DEPRECATION") startActivityForResult(intent,100)}
        catch(_:Exception){toast(tr("ไม่พบตัวเลือกไฟล์","No document picker"))}
    }
    private fun importApk(uri:android.net.Uri){
        analyse{
            val temp=File.createTempFile("inspection-",".apk",cacheDir)
            try{
                require(cacheDir.usableSpace>32*1024*1024){"Low storage"}
                requireNotNull(contentResolver.openInputStream(uri)).use{input->temp.outputStream().use{boundedCopy(input,it)}}
                analyzer.imported(temp)
            }finally{temp.delete()}
        }
    }
    private fun analyse(block:()->Report){
        if(work?.isDone==false||SessionRecorderService.snapshot!=null){
            toast(tr("กรุณาหยุดการบันทึกที่กำลังทำงานก่อน","Stop the active session before scanning another app"));return
        }
        val token=++generation
        page(tr("กำลังวิเคราะห์","Analyzing"),"working")
        add(ProgressBar(this));add(text(tr("ตรวจโครงสร้างแอปและบันทึกรายงานในเครื่อง","Inspecting structure and saving a local report"),14f,muted))
        button(tr("ยกเลิก","Cancel"),primary=false){++generation;work?.cancel(true);work=null;home()}
        work=executor.submit{
            val result=runCatching{
                val r=block()
                rootObservation?.let{r.capabilities.put("rootPreviousObservation",it.json())}
                    ?:runCatching{prefs.getString("rootObservation",null)?.let{r.capabilities.put("rootPreviousObservation",JSONObject(it))}}
                r.capabilities.put("rootUsedInStaticScan",false)
                checkCancelled()
                reportStore.save(r)
                r
            }
            runOnUiThread{
                if(isDestroyed||token!=generation)return@runOnUiThread
                work=null
                result.onSuccess{activeReport=it;comparisonForExport=null;prefs.edit().remove("sessionId").remove("sessionTarget").remove("sessionUsageOptIn").apply();showReport()}
                    .onFailure{
                        page(tr("วิเคราะห์ไม่สำเร็จ","Inspection failed"),"error")
                        add(text(tr("ไฟล์ไม่ถูกต้อง มีขนาดเกินขีดจำกัด พื้นที่ไม่พอ หรือ Android ไม่อนุญาต โปรดลองใหม่",
                            "Invalid or oversized APK, insufficient storage or Android denied access. Try again.")))
                        button(tr("กลับ","Back")){home()}
                    }
            }
        }
    }
    private fun reportSessionId(report:Report):String? =
        prefs.getString("sessionId",null)?.takeIf{prefs.getString("sessionTarget",null)==report.target.optString("package")}
    private fun showReport(){
        val report=activeReport?:run{home();return}
        prefs.edit().putBoolean("showReport",true).apply()
        page(tr("ผลวิเคราะห์พร้อมส่งออก","Report ready"),"report")
        val card=panel()
        add(text(report.target.optString("package"),18f,white,true),card)
        add(text(tr("เวอร์ชัน ","Version ")+report.target.optString("versionName")+"  ·  APK "+report.files.length(),14f,mint),card)
        add(text(tr("สิทธิ์ ","Permissions ")+(report.target.optJSONArray("permissions")?.length()?:0)+
            "  ·  Components "+(report.target.optJSONArray("components")?.length()?:0),13f,muted),card)
        add(text(tr("บันทึกรายงานใน WutInspector แล้ว","Report saved in WutInspector"),13f,muted),card);add(card)
        val active=SessionRecorderService.snapshot
        sessionKey=active?.id+":"+active?.phase
        val matching=active!=null&&active.target==report.target.optString("package")
        if(matching){
            if(reportSessionId(report)==null)prefs.edit().putString("sessionId",active.id).putString("sessionTarget",active.target).putBoolean("sessionUsageOptIn",false).apply()
            add(text(tr("กำลังบันทึกการทดลอง","Recording test session"),15f,mint,true))
            add(text(tr("บันทึก Marker และ RAM/สถานะเครือข่ายรวมเครื่อง ไม่อ่านการสัมผัสหรือข้อมูลลับของแอป",
                "Records markers and device-wide RAM/connectivity; not app touches or private data."),13f,muted))
            button(tr("บันทึกเหตุการณ์","Mark action"),primary=false){
                runCatching{SessionRecorderService.command(this,SessionRecorderService.MARK,marker=SessionMarker.ACTION)}.onFailure{toast(tr("บันทึกไม่ได้","Could not mark"))}
            }
            button(tr("หยุดและส่งออก ZIP","Stop and export ZIP")){stopAndExport()}
        }else{
            button(tr("ส่งออก ZIP","Export ZIP")){exportReport(ReportLevel.DEVELOPER)}
            button(tr("ส่งออก TXT สำหรับ ChatGPT","Export TXT for ChatGPT"),primary=false){exportReport(ReportLevel.DEVELOPER,asText=true)}
            if(report.target.optString("source")=="installed"&&active==null)
                button(tr("เริ่มบันทึกการทดลอง","Record a test"),primary=false){requestSession()}
            if(reportSessionId(report)!=null)add(text(tr("จะรวมเซสชันทดลองของรายงานนี้ใน ZIP","This report's test session is included in ZIP"),13f,muted))
        }
        button(tr("รายละเอียดและตัวเลือก","Details & options"),primary=false){details()}
        if(active==null)button(tr("เลือกแอปใหม่","Choose another app"),primary=false){home()}
        if(active!=null&&!matching)message(tr("มีเซสชันของแอปอื่นกำลังทำงาน","Another target has an active session"))
    }
    private fun requestSession(){
        if(startingSession||stoppingSession||SessionRecorderService.snapshot!=null)return
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            requestedRecording=true;requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),200);return
        }
        startSession()
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==200&&requestedRecording){
            requestedRecording=false
            if(grantResults.firstOrNull()==PackageManager.PERMISSION_GRANTED&&activeReport!=null)startSession()
            else toast(tr("ต้องเปิดการแจ้งเตือนก่อนบันทึกเบื้องหลัง","Notifications are needed for visible background recording"))
        }
    }
    private fun startSession(){
        val target=activeReport?.target?.optString("package")?:return
        if(startingSession||SessionRecorderService.snapshot!=null)return
        startingSession=true;message(tr("กำลังเริ่มบันทึก…","Starting recording…"))
        try{SessionRecorderService.command(this,SessionRecorderService.START,target,simpleFlow=true)}
        catch(_:Exception){startingSession=false;message(tr("เริ่มบันทึกไม่ได้","Could not start recording"));return}
        val deadline=android.os.SystemClock.elapsedRealtime()+6000
        fun waitStarted(){
            if(isDestroyed)return
            val s=SessionRecorderService.snapshot
            if(s?.target==target){
                startingSession=false
                prefs.edit().putString("sessionId",s.id).putString("sessionTarget",target).putBoolean("sessionUsageOptIn",prefs.getBoolean("usageOptIn",false)).apply();showReport()
                runCatching {
                    val launch=packageManager.getLaunchIntentForPackage(target)?:return@runCatching
                    SessionRecorderService.command(this,SessionRecorderService.MARK,marker=SessionMarker.OPEN_TARGET)
                    startActivity(launch)
                }.onFailure{message(tr("บันทึกแล้ว เปิดแอปเป้าหมายเองได้","Recording started; open target manually"))}
            }else if(android.os.SystemClock.elapsedRealtime()<deadline)handler.postDelayed({waitStarted()},200)
            else{startingSession=false;showReport();message(SessionRecorderService.lastError?:tr("เริ่มบันทึกไม่สำเร็จ","Recording did not start"))}
        }
        handler.postDelayed({waitStarted()},150)
    }
    private fun stopAndExport(){
        if(stoppingSession)return
        stoppingSession=true;message(tr("กำลังหยุดและบันทึกไฟล์…","Stopping and saving…"))
        runCatching{SessionRecorderService.command(this,SessionRecorderService.STOP)}.onFailure{stoppingSession=false;message(tr("หยุดไม่สำเร็จ","Could not stop"));return}
        val deadline=android.os.SystemClock.elapsedRealtime()+6000
        fun waitStopped(){
            if(isDestroyed)return
            if(SessionRecorderService.snapshot==null){stoppingSession=false;showReport();exportReport(ReportLevel.DEVELOPER)}
            else if(android.os.SystemClock.elapsedRealtime()<deadline)handler.postDelayed({waitStopped()},200)
            else{stoppingSession=false;message(tr("รอหยุดบันทึก โปรดลองใหม่","Still stopping; try again"))}
        }
        handler.postDelayed({waitStopped()},150)
    }

    private fun readSession(file:File):String{
        val out=java.io.ByteArrayOutputStream()
        SessionRecorderService.storage(this).export(file,out)
        return out.toString("UTF-8")
    }
    private fun collectEvidence(report:Report,timeline:String?,optedIn:Boolean):Report {
        val capabilities=JSONObject(report.capabilities.toString())
        val data=SessionEvidence.parse(timeline,report.target.optString("package"))
        if(data.rows.isNotEmpty()){
            val reason=when{
                !optedIn->"session_opt_in_required"
                data.rows.any{it.optString("category") in setOf("pause","resume","recording_gap")}->"paused_or_interrupted_session"
                data.start==null||data.end==null||data.end<data.start->"invalid_or_unbounded_session_window"
                else->null
            }
            val obs=JSONObject().put("sessionId",data.sessionId).put("target",data.target)
            if(reason!=null){
                val uncollected=JSONObject().put("status","unavailable").put("reason",reason).put("targetPackage",data.target).put("requestedStartWallMs",data.start).put("requestedEndWallMs",data.end)
                obs.put("lifecycle",uncollected).put("uidNetwork",JSONObject(uncollected.toString()))
            }else{
                val observer=AuthorizedUsageObservation(applicationContext)
                obs.put("lifecycle",observer.collectLifecycle(data.target!!,data.start!!,data.end!!,true).toJson())
                obs.put("uidNetwork",observer.collectNetwork(data.target!!,data.start!!,data.end!!,true).toJson())
            }
            capabilities.put("sessionObservations",obs)
        }
        comparisonForExport?.let{capabilities.put("selectedSessionComparison",it)}
        return report.copy(capabilities=capabilities)
    }
    private fun exportReport(level:ReportLevel,asText:Boolean=false){
        val report=activeReport?:return
        if(work?.isDone==false||stoppingSession)return
        val id=reportSessionId(report)
        page(if(asText)tr("กำลังสร้าง TXT","Preparing TXT") else tr("กำลังสร้าง ZIP","Preparing ZIP"),"export")
        add(ProgressBar(this));add(text(tr("สร้างไฟล์ในเครื่อง ตรวจความสมบูรณ์ และเปิดแชร์","Create and verify a local file, then share"),14f,muted))
        val token=++generation
        work=executor.submit{
            val result=runCatching{
                val timeline=if((level==ReportLevel.DEVELOPER||asText)&&id!=null){
                    val store=SessionRecorderService.storage(this)
                    val file=store.files().firstOrNull{it.name==id+".jsonl"}
                    if(file!=null){
                        readSession(file)
                    }else null
                }else null
                val evidenceReport=collectEvidence(report,timeline,prefs.getBoolean("sessionUsageOptIn",false))
                val prepared=if(asText)exports.prepareText(evidenceReport,timeline)else exports.prepare(evidenceReport,level,timeline)
                val downloaded=runCatching{exports.publish(prepared)}.getOrNull()
                Pair(prepared,downloaded)
            }
            runOnUiThread{
                if(isDestroyed||token!=generation)return@runOnUiThread
                work=null
                result.onSuccess{(prepared,downloaded)->
                    showReport()
                    message(if(downloaded!=null)tr("บันทึกแล้ว: Downloads/WutInspector","Saved: Downloads/WutInspector") else tr("บันทึกไฟล์ใน WutInspector แล้ว","Saved in WutInspector"))
                    try{startActivity(Intent.createChooser(exports.shareIntent(prepared),if(asText)tr("แชร์รายงาน TXT","Share TXT report")else tr("ส่งออกรายงาน ZIP","Share ZIP report")))}
                    catch(_:Exception){toast(tr("ไฟล์บันทึกแล้ว แต่ไม่พบแอปสำหรับแชร์","File saved, but no sharing app is available"))}
                }.onFailure{
                    showReport();message(tr("สร้างรายงานไม่สำเร็จ ข้อมูลยังอยู่ ลองส่งออกอีกครั้ง","Report creation failed; report retained. Try again."))
                }
            }
        }
    }
    private fun details(){
        val report=activeReport?:return
        page(tr("รายละเอียด","Details"),"details")
        button(tr("กลับรายงาน","Back to report"),primary=false){showReport()}
        button(tr("บันทึกในโปรเจกต์","Save to project"),primary=false){ProjectsActivity.openForReport(this,report,english)}
        button(tr("แผนผังสถาปัตยกรรม","Architecture"),primary=false){architecturePage()}
        button(tr("ค้นหา Class / Component","Search classes / components"),primary=false){searchInventory()}
        button(tr("เปรียบเทียบ 2 เซสชันล่าสุด","Compare 2 latest sessions"),primary=false){compareSessions()}
        button(tr("เปรียบเทียบภาพก่อน/หลังและแนบผล","Compare before/after screenshots"),primary=false){
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(this,ScreenshotReviewActivity::class.java)
                .putExtra(ScreenshotReviewActivity.EXTRA_ENGLISH,english)
                .putExtra(ScreenshotReviewActivity.EXTRA_RETURN_SUMMARY,true),301)
        }
        button(tr("ส่งออก Quick Report","Export Quick Report"),primary=false){exportReport(ReportLevel.QUICK)}
        button(tr("ส่งออก Full Analysis","Export Full Analysis"),primary=false){exportReport(ReportLevel.FULL)}
        add(text(tr("ตัวอย่างข้อมูลที่ตรวจพบ","Observed report preview"),16f,mint,true))
        add(text(report.preview().take(20000),13f))
    }
    private fun compareSessions(){
        val report=activeReport?:return
        if(work?.isDone==false)return
        page(tr("กำลังเปรียบเทียบ","Comparing sessions"),"details")
        val token=++generation
        work=executor.submit{
            val result=runCatching{
                val store=SessionRecorderService.storage(this)
                val valid=store.files().mapNotNull{file->
                    val terminal=runCatching{store.recent(file,1).lastOrNull()}.getOrNull()
                    if(terminal?.optString("targetPackage")==report.target.optString("package")&&terminal.optString("category") in setOf("session_end","recording_gap"))
                        runCatching{SessionEvidence.parse(readSession(file),report.target.optString("package"))}.getOrNull()
                    else null
                }.take(2)
                require(valid.size==2)
                SessionEvidence.compare(valid[1],valid[0])
            }
            runOnUiThread{
                if(isDestroyed||token!=generation)return@runOnUiThread
                work=null
                page(tr("เปรียบเทียบเซสชัน","Session comparison"),"details")
                result.onSuccess{comparison->comparisonForExport=comparison
                    add(text(comparison.toString(2),13f))
                    button(tr("ส่งออก TXT พร้อมผลเปรียบเทียบ","Export TXT with comparison")){exportReport(ReportLevel.DEVELOPER,asText=true)}
                }.onFailure{add(text(tr("ต้องมีเซสชันที่หยุดแล้วอย่างน้อย 2 ครั้งของแอปเดียวกัน","Two completed same-target sessions required")))}
                button(tr("กลับรายงาน","Back to report"),primary=false){showReport()}
            }
        }
    }
    private fun architecturePage(){
        val report=activeReport?:return
        page(tr("แผนผังสถาปัตยกรรม","Architecture map"),"details")
        button(tr("กลับรายงาน","Back"),primary=false){showReport()}
        add(text(ArchitectureMapper.markdown(ArchitectureMapper.build(report)).take(40000),13f))
    }
    private fun searchInventory(){
        val report=activeReport?:return
        page(tr("ค้นหาโครงสร้าง","Search structure"),"details")
        val field=EditText(this).apply{hint=tr("ชื่อ Class / Component","Class / component name");setTextColor(white);setHintTextColor(muted);setSingleLine(true)}
        add(field);val result=text("",14f)
        button(tr("ค้นหา","Search")){
            val q=field.text.toString().trim()
            val names=linkedSetOf<String>();val cs=report.target.optJSONArray("components")?:org.json.JSONArray()
            for(i in 0 until cs.length())cs.optJSONObject(i)?.optString("name")?.let{names.add(it)}
            for(i in 0 until report.files.length()){
                val ds=report.files.optJSONObject(i)?.optJSONObject("advancedStructure")?.optJSONArray("dex")?:continue
                for(j in 0 until ds.length()){
                    val classes=ds.optJSONObject(j)?.optJSONArray("classes")?:continue
                    for(k in 0 until classes.length())classes.optJSONObject(k)?.optString("name")?.let{names.add(it)}
                }
            }
            val matches=names.filter{it.contains(q,true)}
            result.text=tr("พบ ","Matches: ")+matches.size+"\n"+matches.take(80).joinToString("\n")
        }
        button(tr("กลับ","Back"),primary=false){showReport()};add(result)
    }
    @Deprecated("Activity result supports API 26")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==301&&resultCode==RESULT_OK){
            val summary=data?.getStringExtra(ScreenshotReviewActivity.RESULT_SUMMARY)
                ?.takeIf{it.length in 1..4096&&it.startsWith("WutInspector — manual reviewed screenshot comparison")}?:return
            val report=activeReport?:return
            val revised=report.copy(capabilities=JSONObject(report.capabilities.toString()).put("reviewedVisualEvidence",summary))
            if(work?.isDone==false)return
            work=executor.submit{
                val ok=runCatching{reportStore.save(revised)}.isSuccess
                runOnUiThread{if(!isDestroyed){work=null;if(ok){activeReport=revised;showReport();message(tr("แนบสรุปภาพที่ตรวจแล้ว","Reviewed visual summary attached"))}else toast(tr("บันทึกสรุปภาพไม่ได้","Could not save visual summary"))}}
            }
        }
        if(requestCode==100&&resultCode==RESULT_OK){
            val uri=data?.data?:return
            if(screen=="loading")pendingImport=uri else importApk(uri)
        }
    }
    private val refresh=object:Runnable{
        override fun run(){
            if(screen=="report"&&!startingSession&&!stoppingSession){
                val s=SessionRecorderService.snapshot
                val key=s?.id+":"+s?.phase
                if(key!=sessionKey)showReport()
            }
            handler.postDelayed(this,1500)
        }
    }
    override fun onResume(){super.onResume();handler.post(refresh);if(screen=="usage")usageSettings()}
    override fun onPause(){handler.removeCallbacks(refresh);super.onPause()}
    private fun handleBack():Boolean{
        if(screen=="report"&&SessionRecorderService.snapshot!=null)return false
        if(screen=="details"){showReport();return true}
        if(screen=="root"||screen=="usage"){more();return true}
        if(screen in setOf("working","export","loading")&&work?.isDone==false){toast(tr("กำลังทำงาน โปรดรอสักครู่","Working, please wait"));return true}
        if(screen!="home"){home();return true}
        return false
    }
    // API 33+ uses the platform OnBackInvokedDispatcher registered in onCreate.
    // Legacy Activity callback remains solely for Android 8–12.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Legacy back handling for APIs 26–32")
    override fun onBackPressed(){if(!handleBack())super.onBackPressed()}
    override fun onDestroy(){handler.removeCallbacksAndMessages(null);generation++;work?.cancel(true);executor.shutdownNow();super.onDestroy()}
}
