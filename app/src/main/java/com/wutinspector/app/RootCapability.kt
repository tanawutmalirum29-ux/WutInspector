package com.wutinspector.app

import java.util.concurrent.TimeUnit

/** Explicit, fixed capability probe; no target data, shell input, or raw output exports. */
internal object RootCapability {
    enum class Result { GRANTED, NOT_ROOT, DENIED_OR_UNAVAILABLE, TIMEOUT, CANCELLED }
    fun classify(exit:Int,output:String):Result = if(exit!=0)Result.DENIED_OR_UNAVAILABLE
        else if(output.trim()=="0")Result.GRANTED
        else if(output.trim().matches(Regex("[1-9][0-9]{0,9}")))Result.NOT_ROOT
        else Result.DENIED_OR_UNAVAILABLE
    fun probe():Result{
        var process:Process?=null
        return try{
            val command=ProcessBuilder("su","-c","id -u").redirectErrorStream(true).start()
            process=command
            command.outputStream.close()
            if(!command.waitFor(12,TimeUnit.SECONDS))Result.TIMEOUT
            else {
                val bytes=ByteArray(128)
                val count=command.inputStream.use{it.read(bytes)}
                classify(command.exitValue(),if(count>0)String(bytes,0,count,Charsets.UTF_8)else "")
            }
        }catch(_:InterruptedException){Thread.currentThread().interrupt();Result.CANCELLED}
        catch(_:Exception){Result.DENIED_OR_UNAVAILABLE}
        finally{runCatching{process?.destroyForcibly()}}
    }
}
