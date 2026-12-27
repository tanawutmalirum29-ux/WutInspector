package com.wutinspector.app

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Explicit manual screenshot review. Source images only live in bounded memory.
 * No screen capture, OCR, accessibility, app monitoring, or image attachment export.
 */
class ScreenshotReviewActivity: Activity() {
    companion object {
        const val EXTRA_ENGLISH = "english"
        const val EXTRA_RETURN_SUMMARY = "returnReviewedSummary"
        const val RESULT_SUMMARY = "reviewedVisualSummary"
        private const val MAX_BYTES = 12 * 1024 * 1024
    }
    private data class Loaded(val originalWidth:Int,val originalHeight:Int,
                              val selectedAt:Instant,val frame:VisualEvidence.Frame)
    private val executor=Executors.newSingleThreadExecutor()
    private val loaded=arrayOfNulls<Loaded>(2)
    private val surface=Color.rgb(28,40,52)
    private val mint=Color.rgb(99,226,213)
    private val muted=Color.rgb(166,187,199)
    private var english=false
    private var busy=false
    private var dead=false
    private var summary:String?=null
    private lateinit var root:LinearLayout
    private lateinit var status:TextView
    private lateinit var output:TextView
    private lateinit var compareButton:Button
    private lateinit var shareButton:Button
    private lateinit var attachButton:Button
    private lateinit var reviews:Array<CheckBox>
    private lateinit var previews:Array<RedactionPreview>
    private lateinit var metadata:Array<TextView>
    private lateinit var selectors:Array<Button>

    private fun tr(th:String,en:String)=if(english)en else th
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    private fun label(s:String,size:Float=14f,color:Int=Color.WHITE)=TextView(this).apply{
        text=s;textSize=size;setTextColor(color);setPadding(0,dp(4),0,dp(4))
    }
    private fun button(s:String,action:()->Unit)=Button(this).apply{
        text=s;isAllCaps=false;textSize=15f;setOnClickListener{action()}
        setTextColor(Color.rgb(12,42,42));backgroundTintList=android.content.res.ColorStateList.valueOf(mint)
        minHeight=dp(48)
    }
    private fun add(p:LinearLayout,v:View,gap:Int=8){p.addView(v,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(gap)})}

    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        english=intent.getBooleanExtra(EXTRA_ENGLISH,false)
        // Do not permit OS task thumbnails or screenshots of unreviewed previews.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(Color.rgb(16,23,32))}
        root.setOnApplyWindowInsetsListener{v,i->
            if(Build.VERSION.SDK_INT>=30){
                val b=i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(b.left,b.top,b.right,b.bottom)
            }else{
                @Suppress("DEPRECATION")
                v.setPadding(i.systemWindowInsetLeft,i.systemWindowInsetTop,i.systemWindowInsetRight,i.systemWindowInsetBottom)
            };i
        }
        val scroll=ScrollView(this).apply{isFillViewport=true}
        val body=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(12),dp(16),dp(16))}
        scroll.addView(body,ViewGroup.LayoutParams(-1,-2));root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        add(body,label("W / INSPECTOR",13f,mint))
        add(body,label(tr("เปรียบเทียบภาพหน้าจอ","Compare screenshots"),24f))
        add(body,label(tr("เลือกเฉพาะภาพของคุณหรือภาพทดสอบที่ได้รับอนุญาต 2 ภาพ ลากดำทึบบริเวณที่เป็นข้อมูลส่วนตัวก่อนยืนยัน ไม่มีการบันทึกภาพหรืออัปโหลดภาพจากหน้านี้",
            "Select two screenshots you own or are authorized to test. Drag opaque black boxes over private information before reviewing. Images are not saved or uploaded."),14f,muted))
        status=label(tr("เลือกภาพก่อนและหลัง","Choose before and after images"),13f,mint);add(body,status)
        selectors=Array(2){i->button(if(i==0)tr("เลือกภาพก่อน","Choose before")else tr("เลือกภาพหลัง","Choose after")){pick(i)}}
        reviews=Array(2){i->CheckBox(this).apply{
            text=tr("ตรวจภาพนี้แล้วและอนุญาตใช้เฉพาะผลเปรียบเทียบ","I reviewed this image and permit the comparison summary")
            setTextColor(Color.WHITE);isEnabled=false
            setOnCheckedChangeListener{_,_->invalidateSummary();refresh()}
        }}
        metadata=Array(2){label(tr("ยังไม่มีภาพ","No image selected"),12f,muted)}
        previews=Array(2){i->RedactionPreview(this){region->redact(i,region)}}
        for(i in 0..1){
            val card=LinearLayout(this).apply{
                orientation=LinearLayout.VERTICAL;setBackgroundColor(surface);setPadding(dp(12),dp(10),dp(12),dp(10))
            }
            add(card,label(if(i==0)tr("1. ภาพก่อน","1. Before")else tr("2. ภาพหลัง","2. After"),17f,mint))
            add(card,selectors[i]);add(card,metadata[i],3)
            card.addView(previews[i],LinearLayout.LayoutParams(-1,dp(290)).apply{bottomMargin=dp(4)})
            add(card,label(tr("ลากบนภาพเพื่อปิดทึบข้อมูลส่วนตัว เลือกภาพใหม่หากต้องการเริ่มต้นใหม่",
                "Drag across the image to redact. Select it again to start over."),12f,muted))
            add(card,reviews[i]);add(body,card)
        }
        compareButton=button(tr("เปรียบเทียบภาพที่ตรวจแล้ว","Compare reviewed screenshots")){compare()}
        shareButton=button(tr("แชร์ผลเปรียบเทียบ (ข้อความเท่านั้น)","Share comparison (text only)")){
            summary?.let{
                val send=Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,it)
                runCatching{startActivity(Intent.createChooser(send,tr("แชร์ผล","Share summary")))}
                    .onFailure{Toast.makeText(this,tr("ไม่พบแอปที่ใช้แชร์","No sharing app available"),Toast.LENGTH_SHORT).show()}
            }
        }
        attachButton=button(tr("ใช้สรุปที่ตรวจแล้ว","Use reviewed summary")){
            summary?.let { setResult(RESULT_OK,Intent().putExtra(RESULT_SUMMARY,it));finish() }
        }
        output=label("",14f)
        output.setTextIsSelectable(true)
        add(body,compareButton)
        add(body,output)
        add(body,shareButton)
        if(intent.getBooleanExtra(EXTRA_RETURN_SUMMARY,false))add(body,attachButton)
        add(body,button(tr("ล้างข้อมูลภาพในหน่วยความจำ","Clear images from memory")){clear()})
        add(body,button(tr("กลับ","Back")){finish()})
        setContentView(root);root.requestApplyInsets()
        refresh()
    }

    private fun invalidateSummary(){
        summary=null
        if(::output.isInitialized)output.text=""
    }

    private fun refresh(){
        // CheckBox listeners can run while controls are being constructed.
        if(!::compareButton.isInitialized)return
        selectors.forEach{it.isEnabled=!busy}
        reviews.forEachIndexed{i,view->view.isEnabled=!busy && loaded[i]!=null}
        previews.forEach{it.isEnabled=!busy}
        compareButton.isEnabled=!busy && loaded.all{it!=null} && reviews.all{it.isChecked}
        shareButton.isEnabled=!busy && summary!=null
        attachButton.isEnabled=!busy && summary!=null
    }

    @Suppress("DEPRECATION")
    private fun pick(i:Int){
        if(busy)return
        // A system document picker grants access only to the selected content URI.
        val request=Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching{startActivityForResult(request,520+i)}
            .onFailure{status.text=tr("ไม่พบตัวเลือกไฟล์ภาพ","Image picker unavailable")}
    }

    @Deprecated("Activity result keeps selected URIs transient and is compatible with API 26.")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        val i=requestCode-520
        if(i !in 0..1 || resultCode!=RESULT_OK || busy)return
        val uri=data?.data ?: return
        if(uri.scheme!="content"){
            status.text=tr("กรุณาเลือกภาพผ่านตัวเลือกไฟล์","Choose an image through the document picker");return
        }
        busy=true;reviews[i].isChecked=false;invalidateSummary();refresh()
        status.text=tr("กำลังอ่านภาพ…","Reading image…")
        executor.execute{
            val decoded=runCatching{decode(uri)}
            runOnUiThread{
                if(dead||isDestroyed){
                    decoded.getOrNull()?.frame?.erase();return@runOnUiThread
                }
                busy=false
                decoded.onSuccess{
                    loaded[i]?.frame?.erase()
                    loaded[i]=it
                    previews[i].show(it.frame)
                    updateMetadata(i)
                    status.text=tr("ตรวจภาพและปิดข้อมูลส่วนตัวก่อนยืนยัน","Review and redact private information before approval")
                }.onFailure{
                    status.text=tr("อ่านภาพไม่สำเร็จ รองรับภาพไม่เกิน 12 MB และขนาดต้นฉบับจำกัด",
                        "Could not read image: 12 MiB and source-dimension limits apply.")
                }
                refresh()
            }
        }
    }

    private fun decode(uri:Uri):Loaded {
        val bytes=contentResolver.openInputStream(uri)?.use{input->
            val out=ByteArrayOutputStream()
            val block=ByteArray(32*1024)
            try{
                while(true){
                    check(!Thread.currentThread().isInterrupted)
                    val n=input.read(block)
                    if(n<0)break
                    require(out.size()+n<=MAX_BYTES)
                    out.write(block,0,n)
                }
                out.toByteArray()
            }finally{block.fill(0)}
        }?:error("No selected image")
        try{
            val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
            val w=bounds.outWidth;val h=bounds.outHeight
            require(w in 1..8192&&h in 1..8192&&w.toLong()*h<=32_000_000L)
            var sample=1
            while((maxOf(w,h)+sample-1)/sample>VisualEvidence.MAX_SIDE)sample*=2
            val options=BitmapFactory.Options().apply{inSampleSize=sample;inPreferredConfig=Bitmap.Config.ARGB_8888}
            val bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)?:error("Image decode failed")
            try{
                require(bitmap.width in 1..VisualEvidence.MAX_SIDE&&bitmap.height in 1..VisualEvidence.MAX_SIDE)
                val pixels=IntArray(bitmap.width*bitmap.height)
                bitmap.getPixels(pixels,0,bitmap.width,0,0,bitmap.width,bitmap.height)
                for(j in pixels.indices)pixels[j]=VisualEvidence.opaque(pixels[j])
                return Loaded(w,h,Instant.now(),VisualEvidence.Frame(bitmap.width,bitmap.height,pixels))
            }finally{bitmap.recycle()}
        }finally{bytes.fill(0)}
    }

    private fun redact(i:Int,region:VisualEvidence.Region){
        val item=loaded[i]?:return
        if(busy)return
        if(item.frame.redact(region)){
            reviews[i].isChecked=false
            previews[i].show(item.frame)
            updateMetadata(i)
            invalidateSummary()
            refresh()
        }
    }

    private fun updateMetadata(i:Int){
        val a=loaded[i]?:return
        metadata[i].text=tr("ต้นฉบับ ","Source ")+a.originalWidth+"×"+a.originalHeight+
            tr(" · ตัวอย่าง "," · Sample ")+a.frame.width+"×"+a.frame.height+
            tr(" · พิกเซลปิดทึบ "," · Masked pixels ")+a.frame.redactedPixels
    }

    private fun compare(){
        if(busy||!reviews.all{it.isChecked})return
        val a=loaded[0]?:return;val b=loaded[1]?:return
        val r=VisualEvidence.compare(a.frame,b.frame)
        fun percent(p:Double?)=p?.let{String.format(Locale.ROOT,"%.2f%%",it)}?:"unavailable"
        summary=buildString{
            appendLine("WutInspector — manual reviewed screenshot comparison")
            appendLine("Scope: user-selected authorized screenshots only, reviewed explicitly; no image pixels or filenames exported.")
            appendLine("Before source: ${a.originalWidth}×${a.originalHeight}; sampled: ${a.frame.width}×${a.frame.height}; selected UTC: ${a.selectedAt}; masked: ${a.frame.redactedPixels}")
            appendLine("After source: ${b.originalWidth}×${b.originalHeight}; sampled: ${b.frame.width}×${b.frame.height}; selected UTC: ${b.selectedAt}; masked: ${b.frame.redactedPixels}")
            appendLine("Status: ${r.outcome.name}")
            if(r.resized)appendLine("Caveat: differing sample sizes aligned to a normalized smaller grid; resampling can introduce differences.")
            if(a.originalWidth!=b.originalWidth||a.originalHeight!=b.originalHeight)
                appendLine("Caveat: source sizes differ; compare alignment and scale manually.")
            if(r.outcome==VisualEvidence.Outcome.ASPECT_MISMATCH)appendLine("Aspect ratio difference exceeds 1%; no pixel comparison performed.")
            if(r.outcome==VisualEvidence.Outcome.NO_COMPARABLE_PIXELS)appendLine("All pixels excluded by redaction; no meaningful percentage.")
            appendLine("Grid: ${r.gridWidth}×${r.gridHeight}; compared: ${r.compared}; excluded by redaction: ${r.excluded}")
            appendLine("Exact RGB difference: ${percent(r.exactPercent)}")
            appendLine("RGB difference with max channel change > ${VisualEvidence.CHANGE_THRESHOLD}: ${percent(r.thresholdPercent)}")
            appendLine("Limitations: image comparison only; not a record of touches, application internals, OCR, causation, or capture time. JPEG compression, visual animations, orientation, scaling, and UI alignment may affect results.")
        }
        output.text=when(r.outcome){
            VisualEvidence.Outcome.COMPARED->tr("พิกเซลเปลี่ยน (ต่างเกิน 8 ระดับสี): ","Changed pixels (channel difference >8): ")+percent(r.thresholdPercent)+
                tr("\nต่างแบบตรงตัว: ","\nPixel-exact difference: ")+percent(r.exactPercent)+
                tr("\nเทียบได้ ","\nCompared: ")+r.compared+tr(" · ตัดออกเพราะปิดทึบ "," · Excluded: ")+r.excluded+
                if(r.resized||a.originalWidth!=b.originalWidth||a.originalHeight!=b.originalHeight)
                    tr("\nขนาดภาพต่างกัน ผลอาจได้รับผลจากการปรับขนาด","\nSizes differ; resampling may affect results.")else ""
            VisualEvidence.Outcome.ASPECT_MISMATCH->tr("อัตราส่วนภาพต่างกัน ไม่สามารถเปรียบเทียบพิกเซลอย่างเหมาะสม","Aspect ratios differ; no comparable pixel measurement.")
            VisualEvidence.Outcome.NO_COMPARABLE_PIXELS->tr("ไม่มีพิกเซลที่เทียบได้หลังปิดทึบ","No comparable pixels after redaction.")
        }
        refresh()
    }

    private fun clear(){
        if(busy)return
        for(i in 0..1){
            loaded[i]?.frame?.erase();loaded[i]=null
            previews[i].show(null);reviews[i].isChecked=false
            metadata[i].text=tr("ยังไม่มีภาพ","No image selected")
        }
        invalidateSummary();status.text=tr("ล้างข้อมูลแล้ว","Images cleared");refresh()
    }

    override fun onDestroy(){
        dead=true
        executor.shutdownNow()
        loaded.forEach{it?.frame?.erase()}
        if(::previews.isInitialized)previews.forEach{it.show(null)}
        summary=null
        super.onDestroy()
    }

    private class RedactionPreview(context:android.content.Context,
                                   val onRegion:(VisualEvidence.Region)->Unit):View(context){
        private var bitmap:Bitmap?=null
        private var frame:VisualEvidence.Frame?=null
        private val imageRect=RectF()
        private val dragPaint=Paint(Paint.ANTI_ALIAS_FLAG).apply{
            color=Color.BLACK;style=Paint.Style.FILL
        }
        private val outline=Paint(Paint.ANTI_ALIAS_FLAG).apply{
            color=Color.WHITE;style=Paint.Style.STROKE;strokeWidth=2f
        }
        private var dragging=false
        private var startX=0f;private var startY=0f;private var endX=0f;private var endY=0f
        init{isClickable=true;contentDescription="Screenshot preview. Drag to redact private areas."}
        fun show(newFrame:VisualEvidence.Frame?){
            // Overwrite the existing buffer where possible; never retain an original
            // preview bitmap after redaction.
            if(newFrame!=null&&frame===newFrame&&bitmap!=null){
                bitmap!!.setPixels(newFrame.pixels,0,newFrame.width,0,0,newFrame.width,newFrame.height)
            }else{
                bitmap?.eraseColor(Color.BLACK);bitmap?.recycle()
                bitmap=newFrame?.let {
                    Bitmap.createBitmap(it.width,it.height,Bitmap.Config.ARGB_8888).apply{
                        setPixels(it.pixels,0,it.width,0,0,it.width,it.height)
                    }
                }
            }
            frame=newFrame;dragging=false;invalidate()
        }
        override fun onDraw(canvas:Canvas){
            canvas.drawColor(Color.rgb(9,14,19))
            val b=bitmap?:return
            val scale=minOf(width.toFloat()/b.width,height.toFloat()/b.height)
            val w=b.width*scale;val h=b.height*scale
            imageRect.set((width-w)/2,(height-h)/2,(width+w)/2,(height+h)/2)
            canvas.drawBitmap(b,null,imageRect,null)
            if(dragging){
                val saved=canvas.save()
                canvas.clipRect(imageRect)
                val rect=RectF(minOf(startX,endX),minOf(startY,endY),maxOf(startX,endX),maxOf(startY,endY))
                canvas.drawRect(rect,dragPaint);canvas.drawRect(rect,outline)
                canvas.restoreToCount(saved)
            }
        }
        override fun onTouchEvent(e:MotionEvent):Boolean{
            val f=frame?:return false
            if(!isEnabled)return false
            when(e.actionMasked){
                MotionEvent.ACTION_DOWN->{
                    if(!imageRect.contains(e.x,e.y))return false
                    parent.requestDisallowInterceptTouchEvent(true)
                    startX=e.x;startY=e.y;endX=e.x;endY=e.y;dragging=true
                    invalidate();return true
                }
                MotionEvent.ACTION_MOVE->{
                    if(!dragging)return false
                    endX=e.x;endY=e.y;invalidate();return true
                }
                MotionEvent.ACTION_UP->{
                    if(!dragging)return false
                    dragging=false;parent.requestDisallowInterceptTouchEvent(false)
                    val region=VisualEvidence.dragRegion(startX,startY,e.x,e.y,imageRect.left,imageRect.top,
                        imageRect.width(),imageRect.height(),f.width,f.height)
                    region?.let(onRegion);performClick();invalidate();return true
                }
                MotionEvent.ACTION_CANCEL->{dragging=false;parent.requestDisallowInterceptTouchEvent(false);invalidate();return true}
            }
            return false
        }
        override fun performClick():Boolean{super.performClick();return true}
    }
}
