package com.wutinspector.app

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future

class MainActivity:Activity() {
    private val executor=Executors.newSingleThreadExecutor()
    private var work:Future<*>?=null
    private var generation=0
    private var activeReport:Report?=null
    private var savedUri:android.net.Uri?=null
    private var selectedLevel=ReportLevel.FULL
    private var selectedSession:File?=null
    private var rootObservation:RootCapability.Observation?=null
    private var english=false
    private lateinit var root:LinearLayout
    private lateinit var content:LinearLayout
    private lateinit var status:TextView
    private lateinit var scroll:ScrollView
    private val surface=Color.rgb(28,40,52)
    private val mint=Color.rgb(99,226,213)
    private val white=Color.rgb(234,241,246)
    private val muted=Color.rgb(166,187,199)
    private val analyzer by lazy { AndroidAnalyzer(applicationContext) }
    private fun tr(th:String,en:String)=if(english)en else th
    private fun dp(value:Int)=(value*resources.displayMetrics.density+.5f).toInt()
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        english=getPreferences(MODE_PRIVATE).getBoolean("english",false)
        // An interrupted import is private and never retained.
        cacheDir.listFiles()?.filter{it.name.startsWith("inspection-") && (it.name.endsWith(".apk")||it.name.startsWith("inspection-bundle-"))}?.forEach{it.deleteRecursively()}
        root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(Color.rgb(16,23,32))}
        root.setOnApplyWindowInsetsListener{v,i ->
            @Suppress("DEPRECATION")
            v.setPadding(i.systemWindowInsetLeft,i.systemWindowInsetTop,i.systemWindowInsetRight,i.systemWindowInsetBottom)
            i
        }
        setContentView(root);home()
    }
    private fun text(value:String,size:Float=15f,color:Int=white,bold:Boolean=false)=TextView(this).apply {
        text=value;textSize=size;setTextColor(color);setPadding(0,dp(4),0,dp(4))
        if(bold)setTypeface(typeface,Typeface.BOLD)
    }
    private fun panel()=LinearLayout(this).apply{
        orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(12),dp(16),dp(12))
        background=GradientDrawable().apply{setColor(surface);cornerRadius=dp(16).toFloat()}
    }
    private fun add(v:View, parent:LinearLayout=content) {
        parent.addView(v,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(10)})
    }
    private fun button(label:String, parent:LinearLayout=content, action:()->Unit) {
        val v=Button(this).apply {
            text=label;isAllCaps=false;textSize=15f;minHeight=dp(48);setTextColor(Color.rgb(13,42,42))
            backgroundTintList=ColorStateList.valueOf(mint);setOnClickListener{action()}
        }
        add(v,parent)
    }
    private fun page(title:String) {
        root.removeAllViews()
        val header=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(12),dp(18),dp(5))}
        header.addView(text("W  /  INSPECTOR     v"+BuildConfig.VERSION_NAME,13f,mint,true))
        header.addView(text(title,25f,white,true))
        root.addView(header)
        status=text("",13f,muted)
        status.setPadding(dp(18),0,dp(18),dp(6));root.addView(status)
        scroll=ScrollView(this).apply{isFillViewport=true;clipToPadding=false}
        content=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(8),dp(18),dp(22))}
        scroll.addView(content,ViewGroup.LayoutParams(-1,-2));root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
    }
    private fun home() {
        page(tr("วิเคราะห์แอป Android","Android app inspection"))
        val card=panel()
        add(text(tr("เครื่องมือตรวจสอบในเครื่อง","Local-first security inspector"),18f,white,true),card)
        add(text(tr("ตรวจเฉพาะแอปที่คุณเลือก ไม่ติดตั้งหรือแก้ไข APK ไม่ส่งข้อมูลออกจากเครื่อง",
            "Inspect only apps you select. No APK execution, modification or automatic upload."),14f,muted),card)
        add(text(tr("Android API "+android.os.Build.VERSION.SDK_INT+" • ไม่ขอ Root • ไม่มีสิทธิ์อินเทอร์เน็ต",
            "Android API "+android.os.Build.VERSION.SDK_INT+" • No root access • No Internet permission"),14f,mint),card)
        add(card)
        button(tr("เลือกแอปในเครื่อง","Choose installed app")){picker()}
        button(tr("นำเข้า APK / XAPK / APKS","Import APK / XAPK / APKS")){openApk()}
        if(activeReport!=null)button(tr("เปิดผลตรวจล่าสุด","View last report")){showReport()}
        button(tr("โปรเจกต์วิเคราะห์","Analysis projects")){startActivity(Intent(this,ProjectsActivity::class.java).putExtra("english",english))}
        button(tr("บันทึกเซสชัน / Marker","Interactive session")){startActivity(SessionActivity.intent(this))}
        button(tr("ความสามารถและข้อจำกัด","Capabilities & limitations")){capabilityPage()}
        button(if(english)"ภาษาไทย" else "English"){
            english=!english;getPreferences(MODE_PRIVATE).edit().putBoolean("english",english).apply();home()
        }
        add(text(tr("Studio: Static, Marker และ RAM รวมเครื่อง · ยังไม่เก็บ Network/Root/Runtime ของแอป",
            "Studio: Static inventory, markers and device-wide RAM. No network/root/app runtime collection."),14f,muted))
    }
    private fun capabilityPage(){
        page(tr("ความสามารถ","Capabilities"))
        add(text(analyzer.capabilities().apply{rootObservation?.let{put("root",it.json())}}.toString(2),14f))
        add(text(tr("ตรวจ Root: ขออนุญาตอ่าน UID ของกระบวนการทดสอบและสถานะ SELinux เท่านั้น ไม่อ่านไฟล์แอปอื่น",
            "Root probe: check process UID and SELinux mode only; no other app files are read."),14f,muted))
        button(tr("ทดสอบสิทธิ์ Root (เลือกได้)","Probe root capability (optional)")){
            if(work?.isDone==false)return@button
            android.app.AlertDialog.Builder(this)
                .setTitle(tr("ตรวจสิทธิ์ Root","Check root permission"))
                .setMessage(tr("ใช้คำสั่งคงที่ id -u และ getenforce เท่านั้น ยกเลิกหรือปฏิเสธได้ ไม่มีการอ่านแอปเป้าหมาย",
                    "Runs only fixed id -u and getenforce. Decline or cancel anytime. No target app is read."))
                .setNegativeButton(tr("ยกเลิก","Cancel"),null)
                .setPositiveButton(tr("ตรวจสอบ","Probe")){_,_->
                    val token=++generation
                    status.text=tr("กำลังตรวจ Root…","Checking root…")
                    work=executor.submit{
                        val result=RootCapability.diagnostics()
                        runOnUiThread {
                            if(isDestroyed||token!=generation)return@runOnUiThread
                            work=null
                            rootObservation=result;capabilityPage();status.text="Root: "+result.root.name+" • SELinux: "+result.selinux.name
                        }
                    }
                }.show()
        }
        button(tr("ยกเลิกการตรวจ Root","Cancel root probe")){
            if(work?.isDone==false){++generation;work?.cancel(true);work=null;status.text=tr("ยกเลิกแล้ว","Cancelled")}
        }
        button(tr("ล้างผล Root","Clear root observation")){rootObservation=null;capabilityPage()}
        button(tr("กลับ","Back")){if(work?.isDone==false){++generation;work?.cancel(true);work=null};home()}
    }
    private fun picker() {
        page(tr("เลือกแอปเป้าหมาย","Select a target"))
        add(text(tr("เลือกเฉพาะแอปที่คุณได้รับอนุญาตให้ตรวจสอบ","Select only an app you are authorized to inspect."),14f,muted))
        val search=EditText(this).apply{hint=tr("ค้นหาชื่อหรือ package","Search name or package");setSingleLine(true);setTextColor(white);setHintTextColor(muted)}
        add(search)
        button(tr("กลับ","Back")){home()}
        val list=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        add(list)
        val targets=analyzer.apps()
        fun populate(query:String){
            list.removeAllViews()
            val matching=targets.filter{it.label.contains(query,true)||it.packageName.contains(query,true)}
            for (target in matching) {
                val card=panel()
                add(text(target.label,16f,white,true),card);add(text(target.packageName,13f,muted),card)
                button(tr("ตรวจสอบ","Inspect"),card){analyse{analyzer.installed(target.packageName)}}
                add(card,list)
            }
            if(matching.isEmpty())add(text(tr("ไม่พบแอปที่มองเห็น","No visible app matches")),list)
        }
        populate("")
        search.addTextChangedListener(object:android.text.TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){populate(s?.toString().orEmpty())}
            override fun afterTextChanged(s:android.text.Editable?){}
        })
    }
    private fun openApk(){
        val i=Intent(Intent.ACTION_OPEN_DOCUMENT).apply{addCategory(Intent.CATEGORY_OPENABLE);type="*/*"
            putExtra(Intent.EXTRA_MIME_TYPES,arrayOf("application/vnd.android.package-archive","application/octet-stream","application/zip","application/x-zip-compressed","application/xapk"))}
        try{ @Suppress("DEPRECATION") startActivityForResult(i,100) }
        catch(_:Exception){Toast.makeText(this,tr("ไม่พบตัวเลือกไฟล์","No document picker available"),Toast.LENGTH_LONG).show()}
    }
    private fun analyse(block:()->Report){
        if(work?.isDone==false)return
        val token=++generation
        page(tr("กำลังตรวจสอบ","Inspecting"))
        status.text=tr("กำลังอ่านข้อมูลแบบ read-only • สามารถยกเลิกได้","Reading metadata only • Cancel anytime")
        button(tr("ยกเลิก","Cancel")){++generation;work?.cancel(true);work=null;home()}
        work=executor.submit{
            val result=runCatching(block)
            runOnUiThread{
                if(isDestroyed||token!=generation)return@runOnUiThread
                work=null
                result.onSuccess{r->rootObservation?.let{r.capabilities.put("root",it.json())};activeReport=r;savedUri=null;showReport()}
                    .onFailure{page(tr("ตรวจสอบไม่สำเร็จ","Inspection failed"))
                        add(text(tr("APK ไม่ถูกต้อง ขนาดเกินขีดจำกัด หรือ Android ไม่อนุญาตให้อ่าน โปรดตรวจไฟล์หรือเลือกแอปใหม่",
                            "APK is invalid, exceeds limits, or Android denied access. Check the file or select another app.")))
                        button(tr("กลับ","Back")){home()}
                    }
            }
        }
    }
    private fun showReport(){
        val report=activeReport?:run{home();return}
        page(tr("ผลการตรวจสอบ","Inspection report"))
        val card=panel()
        add(text(report.target.optString("package"),20f,white,true),card)
        add(text(tr("เวอร์ชัน ","Version ")+report.target.optString("versionName")+" • APK "+report.files.length(),15f,mint),card)
        add(text(tr("ข้อมูลที่สังเกตได้ ไม่ใช่คำตัดสินว่าแอปปลอดภัยหรือเป็นมัลแวร์","Observed metadata, not a malware or safety verdict."),14f,muted),card)
        add(card)
        button(tr("บันทึกรายงาน ZIP","Save report ZIP")){exportOptions()}
        button(tr("แผนผังสถาปัตยกรรม","Architecture map")){architecturePage()}
        button(tr("บันทึกในโปรเจกต์","Save to project")){ProjectsActivity.openForReport(this,report,english)}
        button(tr("ค้นหาชื่อ Class / Component","Search class / component")){searchInventory()}
        if(report.target.optString("source")=="installed") button(tr("เริ่มทดสอบแอปนี้","Record this target")){startActivity(SessionActivity.intent(this,report.target.optString("package")))}
        savedUri?.let{uri->button(tr("แชร์ ZIP ที่บันทึกแล้ว","Share saved ZIP")){
            val share=Intent(Intent.ACTION_SEND).apply {type="application/zip";putExtra(Intent.EXTRA_STREAM,uri)
                clipData=android.content.ClipData.newUri(contentResolver,"WutInspector report",uri);addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)}
            startActivity(Intent.createChooser(share,tr("แชร์รายงาน","Share report")))
        }}
        button(tr("กลับหน้าหลัก","Home")){home()}
        add(text(tr("ตัวอย่างรายงาน • ตรวจข้อมูลก่อนส่ง","Report preview • Review before sharing"),17f,mint,true))
        // Limit on-screen text, but the full sanitized report is in the ZIP.
        val preview=report.preview()
        add(text(preview.take(80000)+if(preview.length>80000) "\n[Preview truncated; ZIP contains full bounded report]" else "",13f))
    }
    private fun searchInventory(){
        val report=activeReport?:return
        page(tr("ค้นหาโครงสร้าง","Search structure"))
        val field=EditText(this).apply{hint=tr("ชื่อ Class / Component","Class / component name");setTextColor(white);setHintTextColor(muted);setSingleLine(true)}
        add(field)
        val result=text("",14f)
        button(tr("ค้นหา","Search")){
            val q=field.text.toString().trim()
            val names=linkedSetOf<String>()
            val components=report.target.optJSONArray("components")?:org.json.JSONArray()
            for(i in 0 until components.length())components.optJSONObject(i)?.optString("name")?.let{names.add(it)}
            for(i in 0 until report.files.length()){
                val ds=report.files.optJSONObject(i)?.optJSONObject("advancedStructure")?.optJSONArray("dex")?:continue
                for(j in 0 until ds.length()){
                    val cs=ds.optJSONObject(j)?.optJSONArray("classes")?:continue
                    for(k in 0 until cs.length())cs.optJSONObject(k)?.optString("name")?.let{names.add(it)}
                }
            }
            val matches=names.filter{it.contains(q,true)}
            result.text=tr("พบในรายการที่ตรวจได้ ","Matches in observed inventory: ")+matches.size+"\n"+matches.take(80).joinToString("\n")
        }
        button(tr("กลับ","Back")){showReport()};add(result)
    }
    private fun architecturePage(){
        val report=activeReport?:return
        page(tr("แผนผังสถาปัตยกรรม","Architecture map"))
        add(text(tr("ข้อมูลจริง / ข้อสันนิษฐาน / ยังไม่ทราบ — ไม่ใช่ Call Graph ของโค้ด",
            "Observed / Inferred / Unknown — not a code call graph"),14f,muted))
        add(text(ArchitectureMapper.markdown(ArchitectureMapper.build(report)),13f))
        button(tr("กลับรายงาน","Back to report")){showReport()}
    }
    private fun exportOptions(){
        val report=activeReport?:return
        page(tr("เลือกระดับรายงาน ZIP","Choose ZIP report level"))
        selectedSession=null
        val sessions=SessionRecorderService.storage(this)
        val available=sessions.files().filter { file->
            runCatching {
                val rows=sessions.recent(file,1)
                rows.lastOrNull()?.let{it.optString("targetPackage")==report.target.optString("package") &&
                    it.optString("category") in setOf("session_end","recording_gap")} ?: false
            }.getOrDefault(false)
        }
        if(available.isNotEmpty()){
            add(text(tr("แนบเซสชันสำหรับ Developer Package (ไม่แนบโดยอัตโนมัติ)","Optional completed session for Developer Package"),14f,muted))
            val options=android.widget.Spinner(this).apply {
                adapter=android.widget.ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,
                    listOf(tr("ไม่แนบเซสชัน","No session"))+available.map{it.name.removeSuffix(".jsonl")})
                onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener{
                    override fun onNothingSelected(parent:android.widget.AdapterView<*>?){selectedSession=null}
                    override fun onItemSelected(parent:android.widget.AdapterView<*>?,view:View?,position:Int,id:Long){selectedSession=available.getOrNull(position-1)}
                }
            }
            add(options)
        }
        for(level in ReportLevel.entries){
            val card=panel()
            add(text(level.label,18f,white,true),card)
            val explanation=when(level){
                ReportLevel.QUICK->tr("สรุปขนาดเล็กและขอบเขต","Small summary and limitations")
                ReportLevel.FULL->tr("ข้อมูลที่ตรวจพบและแผนผังพร้อมหลักฐาน","Observed metadata, architecture and evidence")
                ReportLevel.DEVELOPER->tr("ไฟล์สำหรับนักพัฒนา แยกส่วนที่ยังไม่ทราบอย่างชัดเจน","Developer package; unknown fields explicitly labeled")
            }
            add(text(explanation,14f,muted),card)
            button(tr("เลือกระดับนี้","Choose this level"),card){selectedLevel=level;saveReport()}
            add(card)
        }
        add(text(tr("โปรดตรวจสอบรายงานก่อนแชร์; ไม่มีการอัปโหลดอัตโนมัติ","Review the report before sharing; no automatic uploads"),13f,muted))
        button(tr("กลับ","Back")){showReport()}
    }
    private fun saveReport(){
        val report=activeReport?:return
        val intent=Intent(Intent.ACTION_CREATE_DOCUMENT).apply{
            addCategory(Intent.CATEGORY_OPENABLE);type="application/zip"
            putExtra(Intent.EXTRA_TITLE,"WutInspector-"+report.target.optString("package")+"-"+selectedLevel.name.lowercase()+"-report.zip")
        }
        try{ @Suppress("DEPRECATION") startActivityForResult(intent,101) }
        catch(_:Exception){Toast.makeText(this,tr("ไม่พบตัวเลือกไฟล์","No document picker available"),Toast.LENGTH_LONG).show()}
    }
    @Deprecated("Activity result supports API 26 without additional dependencies")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(resultCode!=RESULT_OK)return
        val uri=data?.data?:return
        when(requestCode){
            100->analyse{
                val file=File.createTempFile("inspection-",".apk",cacheDir)
                try{
                    require(cacheDir.usableSpace>32*1024*1024) {"Low storage"}
                    requireNotNull(contentResolver.openInputStream(uri)).use{input->file.outputStream().use{out->boundedCopy(input,out)}}
                    analyzer.imported(file)
                }finally{file.delete()}
            }
            101->{
                val report=activeReport?:return
                if(work?.isDone==false)return
                status.text=tr("กำลังบันทึก ZIP","Saving ZIP")
                work=executor.submit{
                    val level=selectedLevel
                    val picked=selectedSession
                    val ok=runCatching{
                        val timeline=if(level==ReportLevel.DEVELOPER&&picked!=null){
                            val buffer=java.io.ByteArrayOutputStream()
                            SessionRecorderService.storage(this).export(picked,buffer)
                            buffer.toString("UTF-8")
                        }else null
                        requireNotNull(contentResolver.openOutputStream(uri,"wt")).use{StudioExport.write(report,level,it,timeline)}
                    }.isSuccess
                    runOnUiThread{
                        if(isDestroyed)return@runOnUiThread
                        work=null
                        if(ok){savedUri=uri;showReport();status.text=tr("บันทึก ZIP แล้ว","ZIP saved")}
                        else status.text=tr("บันทึกไม่สำเร็จ","Could not save report")
                    }
                }
            }
        }
    }
    override fun onDestroy(){generation++;work?.cancel(true);executor.shutdownNow();super.onDestroy()}
}
