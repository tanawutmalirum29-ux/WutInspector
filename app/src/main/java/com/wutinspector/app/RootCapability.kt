package com.wutinspector.app

import java.time.Instant
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/** Explicit, allowlisted capability probes; no target data, shell input or raw output export. */
internal object RootCapability {
    enum class Result { GRANTED, NOT_ROOT, DENIED_OR_UNAVAILABLE, TIMEOUT, CANCELLED }
    enum class Selinux { ENFORCING, PERMISSIVE, DISABLED, UNKNOWN }
    data class Observation(val root:Result,val selinux:Selinux,val timestamp:String=Instant.now().toString()){
        fun json()=JSONObject().put("status",root.name.lowercase()).put("selinuxMode",selinux.name.lowercase())
            .put("utc",timestamp).put("scope","root capability only; no app data accessed").put("source","explicit fixed probe")
    }
    private enum class Command(val fixedCommand:String) { UID("id -u"), SELINUX("getenforce") }
    private data class Execution(val outcome:Result,val output:String="")
    fun classify(exit:Int,output:String):Result = if(exit!=0)Result.DENIED_OR_UNAVAILABLE
        else if(output.trim()=="0")Result.GRANTED
        else if(output.trim().matches(Regex("[1-9][0-9]{0,9}")))Result.NOT_ROOT
        else Result.DENIED_OR_UNAVAILABLE
    fun selinux(output:String):Selinux=when(output.trim()){
        "Enforcing"->Selinux.ENFORCING
        "Permissive"->Selinux.PERMISSIVE
        "Disabled"->Selinux.DISABLED
        else->Selinux.UNKNOWN
    }
    private fun execute(command:Command):Execution{
        var process:Process?=null
        return try{
            val p=ProcessBuilder("su","-c",command.fixedCommand).redirectErrorStream(true).start()
            process=p
            p.outputStream.close()
            if(!p.waitFor(12,TimeUnit.SECONDS))Execution(Result.TIMEOUT)
            else{
                val bytes=ByteArray(128)
                var used=0
                p.inputStream.use{input->while(used<bytes.size&&input.available()>0){val n=input.read(bytes,used,minOf(bytes.size-used,input.available()));if(n<=0)break;used+=n}}
                val output=String(bytes,0,used,Charsets.UTF_8)
                // A response longer than our bounded buffer cannot be trusted.
                if(used==bytes.size||p.exitValue()!=0)Execution(Result.DENIED_OR_UNAVAILABLE)
                else Execution(if(command==Command.UID)classify(p.exitValue(),output) else Result.GRANTED,output)
            }
        }catch(_:InterruptedException){Thread.currentThread().interrupt();Execution(Result.CANCELLED)}
        catch(_:Exception){Execution(Result.DENIED_OR_UNAVAILABLE)}
        finally{runCatching{process?.destroyForcibly()}}
    }
    fun probe():Result=execute(Command.UID).outcome
    fun diagnostics():Observation {
        val root=probe()
        // Only a successful explicitly authorized UID probe enables the
        // second fixed, read-only capability probe.
        val policy=if(root==Result.GRANTED){
            val execution=execute(Command.SELINUX)
            if(execution.outcome==Result.GRANTED)selinux(execution.output)else Selinux.UNKNOWN
        }else Selinux.UNKNOWN
        return Observation(root,policy)
    }
}
