package com.wutinspector.fixture

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.AtomicFile
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.IOException

/** Owned test fixture: explicit diagnostics of this process only, never other apps. */
class FixtureActivity:Activity(){
    private val telemetry = OwnedTelemetry(SystemClock::elapsedRealtime, System::currentTimeMillis)
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var start: Button
    private lateinit var stop: Button
    private lateinit var export: Button
    private lateinit var savedReport: AtomicFile
    private var resumed = false

    private val sampler = object : Runnable {
        override fun run() {
            if (!resumed || !telemetry.active) return
            if (telemetry.expired()) {
                stopDiagnostics(OwnedTelemetry.StopReason.TIME_LIMIT)
                return
            }
            sampleNow()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        savedReport = AtomicFile(File(filesDir, "owned-telemetry-last.json"))
        val layout=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        val title=TextView(this).apply{text="Inspector test fixture";textSize=24f}
        var count=0
        val result=TextView(this).apply{text="Counter: 0"}
        val button=Button(this).apply{text="Increment";setOnClickListener{
            result.text="Counter: "+(++count)
            telemetry.increment(count)
        }}
        val description=TextView(this).apply{text="Optional owned-app diagnostics (this fixture only). Samples CPU, PSS and native thread count while resumed; records visible counter and lifecycle actions. Nothing uploaded."}
        status=TextView(this)
        start=Button(this).apply{text="Start diagnostics";setOnClickListener{
            if (telemetry.start()) {
                telemetry.lifecycle(OwnedTelemetry.Lifecycle.RESUME)
                status.text="Recording this fixture"
                updateControls()
                handler.removeCallbacks(sampler);handler.post(sampler)
            }
        }}
        stop=Button(this).apply{text="Stop diagnostics";setOnClickListener{stopDiagnostics(OwnedTelemetry.StopReason.USER)}}
        val write=Button(this).apply{text="Write fixture sample";setOnClickListener{writeSample()}}
        export=Button(this).apply{text="Export diagnostics JSON";setOnClickListener{
            if (savedReport.baseFile.isFile && !telemetry.active) {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
                    .putExtra(Intent.EXTRA_TITLE, "wut-owned-fixture-telemetry.json"), EXPORT)
            }
        }}
        val outer=ScrollView(this).apply{addView(layout)}
        listOf(title,result,button,description,status,start,stop,write,export).forEach{layout.addView(it)}
        setContentView(outer)
        status.text=if(savedReport.baseFile.isFile)"Previous stopped report available" else "Not recording"
        updateControls()
    }

    override fun onResume(){
        super.onResume()
        resumed=true
        if(telemetry.active){
            telemetry.lifecycle(OwnedTelemetry.Lifecycle.RESUME)
            handler.removeCallbacks(sampler);handler.post(sampler)
        }
    }
    override fun onPause(){
        resumed=false
        handler.removeCallbacks(sampler)
        telemetry.lifecycle(OwnedTelemetry.Lifecycle.PAUSE)
        super.onPause()
    }
    override fun onStop(){
        telemetry.lifecycle(OwnedTelemetry.Lifecycle.STOP)
        super.onStop()
    }
    override fun onDestroy(){
        handler.removeCallbacks(sampler)
        telemetry.lifecycle(OwnedTelemetry.Lifecycle.DESTROY)
        if(telemetry.active)stopDiagnostics(OwnedTelemetry.StopReason.ACTIVITY_DESTROYED)
        super.onDestroy()
    }

    private fun sampleNow(){
        val cpu=runCatching{Process.getElapsedCpuTime()}.getOrNull()
        val pss=runCatching{Debug.MemoryInfo().also{Debug.getMemoryInfo(it)}.totalPss}.getOrNull()
        val threads=runCatching{File("/proc/self/task").list()?.count{n->n.isNotEmpty()&&n.all{it in '0'..'9'}}}.getOrNull()
        telemetry.sample(cpu,pss,threads)
    }

    private fun writeSample(){
        val file=File(filesDir,"fixture-diagnostic-sample.bin")
        val before=file.length()
        val success=runCatching{file.writeBytes(ByteArray(1024){(it%251).toByte()})}.isSuccess
        telemetry.testFileWrite(before,file.length(),success)
        status.text=if(success)"Fixture sample written (1024 bytes)" else "Fixture sample write failed"
    }

    private fun stopDiagnostics(reason: OwnedTelemetry.StopReason){
        handler.removeCallbacks(sampler)
        if(telemetry.active&&resumed)sampleNow()
        val report=telemetry.stop(reason) ?: return
        val bytes=report.toString(2).toByteArray(Charsets.UTF_8)
        val result=runCatching {
            val output=savedReport.startWrite()
            try{output.write(bytes);savedReport.finishWrite(output)}
            catch(e:Exception){savedReport.failWrite(output);throw e}
        }
        status.text=if(result.isSuccess)"Diagnostics stopped: report ready" else "Diagnostics stopped: save failed"
        updateControls()
    }

    private fun updateControls(){
        start.isEnabled=!telemetry.active
        stop.isEnabled=telemetry.active
        export.isEnabled=!telemetry.active&&savedReport.baseFile.isFile
    }

    @Deprecated("SAF Activity result supports API 26")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=EXPORT||resultCode!=RESULT_OK)return
        val uri=data?.data?:return
        val result=runCatching{
            val destination=contentResolver.openOutputStream(uri)?:throw IOException("No output stream")
            destination.use{output->savedReport.openRead().use{input->input.copyTo(output)}}
        }
        status.text=if(result.isSuccess)"Diagnostics JSON exported" else "Export failed"
    }
    private companion object{const val EXPORT=100}
}
