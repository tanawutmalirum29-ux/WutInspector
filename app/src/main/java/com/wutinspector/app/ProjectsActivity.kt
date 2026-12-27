package com.wutinspector.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.UUID
import java.util.concurrent.Executors

/** User-selected project library. Only the typed static snapshot is handed over. */
class ProjectsActivity:Activity(){
    private val surface=Color.rgb(28,40,52)
    private val mint=Color.rgb(99,226,213)
    private val white=Color.rgb(234,241,246)
    private val muted=Color.rgb(166,187,199)
    private val executor=Executors.newSingleThreadExecutor()
    private lateinit var store:ProjectStore
    private lateinit var root:LinearLayout
    private lateinit var content:LinearLayout
    private lateinit var statusView:TextView
    private var listing=ProjectListing(emptyList(),0)
    private var project:InspectionProject?=null
    private var beforeId:String?=null
    private var afterId:String?=null
    private var report:SavedVersion?=null
    private var comparison:StaticComparisonResult?=null
    private var pending:StaticSnapshot?=null
    private var token:String?=null
    private var english=false
    private var busy=false
    private var status=""
    private fun tr(th:String,en:String)=if(english)en else th
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    override fun onCreate(saved:Bundle?){
        super.onCreate(saved)
        english=intent.getBooleanExtra("english",false)
        token=saved?.getString("pendingToken")?:intent.getStringExtra("pendingToken")
        pending=PendingSnapshot.peek(token)
        store=ProjectStore(applicationContext)
        root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(Color.rgb(16,23,32))}
        root.setOnApplyWindowInsetsListener{v,i->
            if(Build.VERSION.SDK_INT>=30){val b=i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout());v.setPadding(b.left,b.top,b.right,b.bottom)}
            else {@Suppress("DEPRECATION") v.setPadding(i.systemWindowInsetLeft,i.systemWindowInsetTop,i.systemWindowInsetRight,i.systemWindowInsetBottom)}
            i
        }
        setContentView(root);root.requestApplyInsets()
        beforeId=saved?.getString("beforeId");afterId=saved?.getString("afterId")
        val projectId=saved?.getString("projectId")?:intent.getStringExtra("projectId")
        task { listing=store.list();project=projectId?.let{store.load(it)} }
    }
    override fun onSaveInstanceState(out:Bundle){
        out.putString("pendingToken",token);out.putString("projectId",project?.id);out.putString("beforeId",beforeId);out.putString("afterId",afterId)
        super.onSaveInstanceState(out)
    }
    override fun onDestroy(){
        if(isFinishing)PendingSnapshot.clear(token)
        executor.shutdown();super.onDestroy()
    }
    private fun label(s:String,size:Float=14f,color:Int=white,bold:Boolean=false)=TextView(this).apply{
        text=s;textSize=size;setTextColor(color);setPadding(0,dp(3),0,dp(3));if(bold)setTypeface(typeface,Typeface.BOLD)
    }
    private fun add(p:LinearLayout,v:View,gap:Int=8){p.addView(v,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(gap)})}
    private fun button(s:String,enabled:Boolean=true,onClick:()->Unit)=Button(this).apply{
        text=s;isAllCaps=false;minHeight=dp(48);minimumHeight=dp(48);textSize=14f
        minWidth=0;minimumWidth=0;setTextColor(Color.rgb(13,42,42));backgroundTintList=ColorStateList.valueOf(mint)
        isEnabled=enabled&&!busy;setOnClickListener{onClick()}
    }
    private fun controls(p:LinearLayout,vararg views:View){
        val r=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        views.forEachIndexed{i,v->r.addView(v,LinearLayout.LayoutParams(0,-2,1f).apply{if(i<views.lastIndex)marginEnd=dp(5)})};add(p,r)
    }
    private fun card(p:LinearLayout,title:String,body:LinearLayout.()->Unit){
        val c=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL;setPadding(dp(14),dp(12),dp(14),dp(12))
            background=GradientDrawable().apply{setColor(surface);cornerRadius=dp(16).toFloat()}
        }
        add(c,label(title,17f,mint,true));c.body();add(p,c)
    }
    private fun render(){
        root.removeAllViews()
        val header=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(10),dp(16),dp(5))}
        add(header,label("W / INSPECTOR",13f,mint,true),3)
        add(header,label(when{comparison!=null->tr("เปรียบเทียบรายงาน","Compare reports");report!=null->tr("รายงานที่บันทึก","Saved report")
            project!=null->project!!.name;else->tr("โปรเจกต์ในเครื่อง","Local projects")},25f,white,true),4)
        statusView=label(status.ifBlank{tr("จัดเก็บเฉพาะข้อมูลตรวจสอบแบบสถิต","Stores only static inspection metadata")},13f,muted)
        add(header,statusView,2)
        root.addView(header)
        val scroll=ScrollView(this).apply{isFillViewport=true}
        content=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(6),dp(16),dp(16))}
        scroll.addView(content,ViewGroup.LayoutParams(-1,-2));root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        when{
            comparison!=null->comparePage(comparison!!)
            report!=null->reportPage(report!!)
            project!=null->projectPage(project!!)
            else->library()
        }
        if(busy)add(content,label(tr("กำลังอ่าน/บันทึก…","Reading/saving…"),14f,mint,true))
    }
    private fun task(block:()->Unit){
        if(busy)return
        busy=true;status="";render()
        executor.execute{
            val outcome=runCatching(block)
            runOnUiThread{
                if(isDestroyed)return@runOnUiThread
                busy=false
                status=if(outcome.isSuccess)tr("พร้อม","Ready")else tr("ไม่สำเร็จ: โปรเจกต์ไม่ตรงแพ็กเกจ ข้อมูลเสียหาย หรือพื้นที่/จำนวนเกินขีดจำกัด",
                    "Operation failed: package mismatch, invalid data or storage/count limit.")
                render()
            }
        }
    }
    private fun library(){
        pending?.let{s->card(content,tr("บันทึกผลตรวจล่าสุด","Save current inspection")){
            add(this,label(s.packageName,16f,white,true))
            add(this,label(versionText(s),13f,muted))
            add(this,label(tr("เลือกโปรเจกต์ที่ตรงกันหรือสร้างใหม่ รายงานยังไม่ถูกบันทึกจนกว่าจะกดบันทึก","Choose a matching project or create a new one. The report is not saved until you request it."),13f,muted))
        }}
        add(content,button(if(pending!=null)tr("สร้างโปรเจกต์และบันทึกผล","New project and save report")else tr("สร้างโปรเจกต์","New project")){newProject()})
        if(listing.unreadable>0)add(content,label(tr("รายการอ่านไม่ได้: ","Unreadable projects: ")+listing.unreadable,13f,muted))
        listing.projects.forEach{p->
            card(content,p.name){
                add(this,label(p.packageName?:tr("ยังไม่ผูกแพ็กเกจ","Package not yet bound"),14f))
                add(this,label(tr("รายงาน ","Reports ")+p.reportCount+" · "+(p.lastObserved?:tr("ยังไม่มี","None")),13f,muted))
                add(this,button(tr("เปิดโปรเจกต์","Open project")){open(p.id)})
                pending?.let{s->add(this,button(tr("บันทึกรายงานที่นี่","Save report here"),p.packageName==null||p.packageName==s.packageName){save(p.id,s)})}
            }
        }
        if(listing.projects.isEmpty())add(content,label(tr("ยังไม่มีโปรเจกต์","No saved projects"),14f,muted))
        add(content,button(tr("กลับ","Back")){finish()})
    }
    private fun newProject(){
        val name=EditText(this).apply{setSingleLine(true);hint=tr("ชื่อโปรเจกต์","Project name");filters=arrayOf(android.text.InputFilter.LengthFilter(64))}
        val d=AlertDialog.Builder(this).setTitle(tr("สร้างโปรเจกต์","Create project")).setView(name)
            .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok,null).create()
        d.setOnShowListener{d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val n=name.text.toString().trim()
            if(!ProjectJson.validName(n)){name.error=tr("ชื่อไม่เกิน 64 ตัวอักษร","Enter 1–64 characters");return@setOnClickListener}
            d.dismiss();val snapshot=pending
            task{
                val created=store.create(n,snapshot?.packageName)
                try{
                    if(snapshot!=null)store.saveSnapshot(created.id,snapshot)
                }catch(e:Exception){store.deleteProject(created.id);throw e}
                if(snapshot!=null){pending=null;PendingSnapshot.clear(token)}
                listing=store.list();project=store.load(created.id);beforeId=null;afterId=null
            }
        }};d.show()
    }
    private fun save(id:String,snapshot:StaticSnapshot){
        task{store.saveSnapshot(id,snapshot);pending=null;PendingSnapshot.clear(token);listing=store.list();project=store.load(id);beforeId=null;afterId=null}
    }
    private fun open(id:String){task{project=store.load(id);report=null;comparison=null;beforeId=null;afterId=null}}
    private fun versionText(s:StaticSnapshot)=tr("รุ่น ","Version ")+(s.versionName?:"unknown")+" (#"+(s.versionCode?.toString()?:"?")+
        ") · "+(s.source?:"unknown")+" · "+s.timestamp
    private fun projectPage(p:InspectionProject){
        add(content,label(p.packageName?:tr("ยังไม่ผูกแพ็กเกจ","Package not yet bound"),15f,mint,true))
        pending?.let{s->add(content,button(tr("บันทึกรายงานล่าสุดที่นี่","Save current report here"),p.packageName==null||p.packageName==s.packageName){save(p.id,s)})}
        controls(content,button(tr("เปลี่ยนชื่อ","Rename")){rename(p)},button(tr("ลบโปรเจกต์","Delete project")){deleteProject(p)})
        if(p.reports.size>=2){
            if(p.reports.none{it.id==beforeId})beforeId=p.reports.first().id
            if(p.reports.none{it.id==afterId})afterId=p.reports.last().id
            card(content,tr("เปรียบเทียบรายงานสถิต","Static comparison")){
                val before=p.reports.firstOrNull{it.id==beforeId};val after=p.reports.firstOrNull{it.id==afterId}
                add(this,label(tr("ก่อน: ","Before: ")+(before?.snapshot?.let(::versionText)?:"—"),13f))
                add(this,label(tr("หลัง: ","After: ")+(after?.snapshot?.let(::versionText)?:"—"),13f))
                add(this,label(tr("เลือกก่อน/หลังจากรายการด้านล่าง • สิ่งที่ไม่พบในข้อมูลไม่ครบจะไม่ถูกอ้างว่าถูกลบ",
                    "Choose before/after below. Missing entries in incomplete evidence are not claimed removed."),12f,muted))
                add(this,button(tr("เปรียบเทียบ","Compare"),before!=null&&after!=null&&before.id!=after.id){
                    if(before!=null&&after!=null)task{comparison=StaticComparison.compare(before.snapshot,after.snapshot)}
                })
            }
        }
        if(p.reports.isEmpty())add(content,label(tr("ยังไม่มีรายงาน ตรวจแอปแล้วเลือกบันทึกในโปรเจกต์นี้","No reports yet. Inspect an app, then save it to this project."),14f,muted))
        p.reports.asReversed().forEach{v->
            card(content,versionText(v.snapshot)){
                add(this,label(tr("บันทึก ","Saved ")+v.savedUtc,12f,muted))
                controls(this,button(tr("เปิด","View")){report=v;render()},button(tr("ก่อน","Before")+(if(beforeId==v.id)" ✓"else "")){beforeId=v.id;render()},
                    button(tr("หลัง","After")+(if(afterId==v.id)" ✓"else "")){afterId=v.id;render()})
                add(this,button(tr("ลบรายงาน","Delete report")){deleteReport(p,v)})
            }
        }
        add(content,button(tr("กลับคลังโปรเจกต์","Back to project library")){task{project=null;beforeId=null;afterId=null;listing=store.list()}})
    }
    private fun rename(p:InspectionProject){
        val name=EditText(this).apply{setText(p.name);setSingleLine(true);filters=arrayOf(android.text.InputFilter.LengthFilter(64))}
        val d=AlertDialog.Builder(this).setTitle(tr("เปลี่ยนชื่อ","Rename")).setView(name).setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(android.R.string.ok,null).create()
        d.setOnShowListener{d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val n=name.text.toString().trim()
            if(!ProjectJson.validName(n))name.error=tr("ชื่อ 1–64 ตัว","1–64 characters")
            else{d.dismiss();task{project=store.rename(p.id,n);listing=store.list()}}
        }};d.show()
    }
    private fun deleteProject(p:InspectionProject){
        AlertDialog.Builder(this).setTitle(tr("ลบโปรเจกต์และรายงานทั้งหมดนี้?","Delete this project and every saved report?"))
            .setMessage(tr("แอปต้นทางและ APK จะไม่ถูกแก้ไข","Source app and APK are not changed"))
            .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok){_,_->task{
                check(store.deleteProject(p.id));project=null;report=null;comparison=null;listing=store.list()
            }}.show()
    }
    private fun deleteReport(p:InspectionProject,v:SavedVersion){
        AlertDialog.Builder(this).setTitle(tr("ลบรายงานรุ่นนี้?","Delete this saved report?"))
            .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok){_,_->task{
                check(store.deleteReport(p.id,v.id));project=store.load(p.id);listing=store.list()
            }}.show()
    }
    private fun boundedText(value:String)=if(value.length<=100_000)value else value.take(100_000)+"\n… "+tr("แสดงบางส่วน ส่งออกเพื่อดูครบ","Preview truncated; export for full contents")
    private fun reportPage(v:SavedVersion){
        add(content,label(v.snapshot.packageName,18f,mint,true))
        add(content,label(versionText(v.snapshot),13f,muted))
        add(content,button(tr("ส่งออกรายงาน ZIP","Export report ZIP")){chooseExport(false)})
        add(content,button(tr("กลับโปรเจกต์","Back to project")){report=null;render()})
        add(content,label(boundedText(v.snapshot.report().preview()),13f))
    }
    private fun comparePage(c:StaticComparisonResult){
        add(content,label(c.packageName,18f,mint,true))
        add(content,button(tr("ส่งออกผลเปรียบเทียบข้อความ","Export comparison text")){chooseExport(true)})
        add(content,button(tr("กลับโปรเจกต์","Back to project")){comparison=null;render()})
        add(content,label(boundedText(c.summary()),13f))
    }
    private fun chooseExport(diff:Boolean){
        val i=Intent(Intent.ACTION_CREATE_DOCUMENT).apply{
            addCategory(Intent.CATEGORY_OPENABLE);type=if(diff)"text/plain"else"application/zip"
            putExtra(Intent.EXTRA_TITLE,if(diff)"WutInspector-comparison.txt"else"WutInspector-report.zip")
        }
        @Suppress("DEPRECATION") startActivityForResult(i,if(diff)COMPARE_EXPORT else REPORT_EXPORT)
    }
    @Deprecated("Storage Access Framework on API 26+, no broad storage permission")
    override fun onActivityResult(code:Int,result:Int,data:Intent?){
        super.onActivityResult(code,result,data);if(result!=RESULT_OK)return
        val uri=data?.data?:return
        val v=report?.snapshot;val c=comparison
        if(code!=REPORT_EXPORT&&code!=COMPARE_EXPORT)return
        task{
            contentResolver.openOutputStream(uri,"w")?.use{out->
                if(code==REPORT_EXPORT)requireNotNull(v).report().writeZip(out)
                else out.write(requireNotNull(c).summary().toByteArray(Charsets.UTF_8))
            }?:error("Invalid export destination")
        }
    }
    private object PendingSnapshot{
        private data class Entry(val id:String,val snapshot:StaticSnapshot,val created:Long)
        private var entry:Entry?=null
        @Synchronized fun offer(s:StaticSnapshot):String=UUID.randomUUID().toString().also{entry=Entry(it,s,SystemClock.elapsedRealtime())}
        @Synchronized fun peek(id:String?):StaticSnapshot?=entry?.takeIf{it.id==id&&SystemClock.elapsedRealtime()-it.created<=300_000}?.snapshot
        @Synchronized fun clear(id:String?){if(entry?.id==id)entry=null}
    }
    companion object{
        private const val REPORT_EXPORT=7011
        private const val COMPARE_EXPORT=7012
        internal fun openForReport(activity:Activity,report:Report,english:Boolean){
            val snapshot=runCatching{StaticSnapshot.fromReport(report)}.getOrElse{
                Toast.makeText(activity,if(english)"Cannot prepare static report"else"เตรียมรายงานไม่สำเร็จ",Toast.LENGTH_LONG).show();return
            }
            val token=PendingSnapshot.offer(snapshot)
            activity.startActivity(Intent(activity,ProjectsActivity::class.java).putExtra("english",english).putExtra("pendingToken",token))
        }
    }
}
