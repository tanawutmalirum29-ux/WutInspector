package com.wutinspector.app

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

internal const val MAX_APK_BYTES = 512L * 1024 * 1024
internal const val MAX_ENTRIES = 60000
internal const val MAX_NAMES = 3000
internal fun sha256(bytes: ByteArray): String = digestHex(MessageDigest.getInstance("SHA-256").digest(bytes))
internal fun digestHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
internal fun checkCancelled() { if (Thread.currentThread().isInterrupted) throw InterruptedException("Cancelled") }

internal fun boundedCopy(input: InputStream, output: OutputStream, max: Long = MAX_APK_BYTES): Long {
    val buf = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        checkCancelled()
        val n = input.read(buf)
        if (n < 0) break
        total += n
        require(total <= max) { "APK exceeds the size limit" }
        output.write(buf,0,n)
    }
    return total
}

internal data class Inventory(val bytes: Long, val hash: String, val entries: Int,
                              val dex: List<String>, val libraries: List<String>, val abis: List<String>,
                              val truncated: Boolean, val manifest: Boolean, val resourceCounts:Map<String,Int> = emptyMap()) {
    fun json() = JSONObject().put("bytes",bytes).put("sha256",hash).put("zipEntries",entries)
        .put("dex",JSONArray(dex)).put("nativeLibraries",JSONArray(libraries)).put("abis",JSONArray(abis))
        .put("inventoryTruncated",truncated).put("androidManifestPresent",manifest)
        .put("resourceInventory",JSONObject(resourceCounts).put("scope","ZIP directory category counts only; no resource content or strings read"))
}

internal object ApkInventory {
    private val dexPattern = Regex("classes(?:[0-9]+)?\\.dex")
    private val libraryPattern = Regex("lib/([A-Za-z0-9_-]{1,32})/([A-Za-z0-9_.+-]{1,160}\\.so)")
    fun read(file: File): Inventory {
        require(file.isFile && file.length() in 1..MAX_APK_BYTES) { "Invalid APK size" }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf=ByteArray(64*1024); var total=0L
            while(true) { checkCancelled(); val n=input.read(buf); if(n<0) break; total+=n
                require(total<=MAX_APK_BYTES) { "APK exceeds the size limit" }; digest.update(buf,0,n) }
        }
        var count=0; var hasManifest=false; var truncated=false; var nameChars=0L
        val dex=linkedSetOf<String>(); val libs=linkedSetOf<String>(); val abis=linkedSetOf<String>()
        val names=HashSet<String>()
        val resources=linkedMapOf("assets" to 0,"layouts" to 0,"drawables" to 0,"mipmaps" to 0,"xml" to 0,"raw" to 0,"otherRes" to 0,"compiledResourceTables" to 0)
        ZipFile(file).use { zip ->
            val iterator=zip.entries()
            while (iterator.hasMoreElements()) {
                checkCancelled()
                val entry=iterator.nextElement()
                check(++count<=MAX_ENTRIES) { "Too many APK ZIP entries" }
                val name=entry.name
                nameChars+=name.length;require(nameChars<=4_000_000) { "APK ZIP names exceed limit" }
                require(name.length<=1024 && !name.startsWith("/") && !name.contains('\\') &&
                    name.split('/').none { it==".." || it=="." } &&
                    name.none { it.code<32 || it.code==127 }) { "Unsafe APK ZIP entry" }
                require(names.add(name)) { "Duplicate APK ZIP entry" }
                if(!entry.isDirectory){
                    val category=when{
                        name=="resources.arsc"->"compiledResourceTables"
                        name.startsWith("assets/")->"assets"
                        name.startsWith("res/layout/")||name.startsWith("res/layout-")->"layouts"
                        name.startsWith("res/drawable/")||name.startsWith("res/drawable-")->"drawables"
                        name.startsWith("res/mipmap/")||name.startsWith("res/mipmap-")->"mipmaps"
                        name.startsWith("res/xml/")||name.startsWith("res/xml-")->"xml"
                        name.startsWith("res/raw/")||name.startsWith("res/raw-")->"raw"
                        name.startsWith("res/")->"otherRes"
                        else->null
                    }
                    category?.let{resources[it]=resources.getValue(it)+1}
                }
                if(name=="AndroidManifest.xml"&&!entry.isDirectory) {
                    require(entry.size in 1..(16L*1024*1024)) { "Manifest exceeds size limit" }; hasManifest=true
                }
                if(!entry.isDirectory && dexPattern.matches(name)) {
                    if(dex.size<MAX_NAMES) dex.add(name) else truncated=true
                }
                val match=if(entry.isDirectory) null else libraryPattern.matchEntire(name)
                if(match!=null) {
                    if(libs.size<MAX_NAMES) { libs.add(name);abis.add(match.groupValues[1]) } else truncated=true
                }
            }
        }
        require(hasManifest) { "AndroidManifest.xml missing" }
        return Inventory(file.length(),digestHex(digest.digest()),count,dex.sorted(),libs.sorted(),abis.sorted(),truncated,hasManifest,resources)
    }
}

internal data class Report(val target: JSONObject,val files: JSONArray,val capabilities: JSONObject,
                           val limitations: List<String>,val timestamp: String=Instant.now().toString()) {
    fun manifest()=JSONObject().put("schemaVersion",1).put("appVersion",BuildConfig.VERSION_NAME)
        .put("type","static-inspection").put("startEndUtc",timestamp).put("collectorVersions",JSONObject().put("static",1))
        .put("droppedEvents",0).put("limitations",JSONArray(limitations))
    fun summary(sessionNote:String?=null): String = buildString {
        appendLine("# WutInspector — Static inspection")
        appendLine("Observed at: $timestamp")
        appendLine("Target: "+target.optString("package"))
        appendLine("Version: "+target.optString("versionName"))
        appendLine("Source: "+target.optString("source"))
        appendLine("APK files: "+files.length())
        appendLine("Declared permissions: "+target.optJSONArray("permissions")?.length())
        appendLine("Signer certificate digests: "+target.optJSONArray("signerSha256")?.length())
        appendLine(sessionNote ?: "Static scan only: no session or target runtime/network observations attached.")
        appendLine("## Limitations")
        limitations.forEach { appendLine("- $it") }
    }
    fun preview():String = buildString {
        appendLine(summary())
        appendLine("## Target metadata")
        appendLine(target.toString(2))
        appendLine("## APK inventory")
        appendLine(files.toString(2))
        appendLine("## Capabilities")
        appendLine(capabilities.toString(2))
    }
    fun writeZip(output: OutputStream) {
        val contents=linkedMapOf(
            "manifest.json" to manifest().toString(2),
            "target_app.json" to target.toString(2),
            "capabilities.json" to capabilities.toString(2),
            "static/apk_inventory.json" to files.toString(2),
            "analysis/findings.json" to JSONObject().put("observed",JSONArray().put("Static package metadata only")).put("inferred",JSONArray()).put("unknown",JSONArray().put("Runtime behavior").put("Network behavior")).toString(2),
            "summary.md" to summary()
        )
        val checksums=contents.entries.joinToString("\n",postfix="\n"){(name,content)->sha256(content.toByteArray(Charsets.UTF_8))+"  "+name}
        ZipOutputStream(output).use { zip ->
            for ((name,content) in contents + ("checksums.sha256" to checksums)) {
                checkCancelled()
                zip.putNextEntry(ZipEntry(name));zip.write(content.toByteArray(Charsets.UTF_8));zip.closeEntry()
            }
        }
    }
}

// Export only structural Android identifiers; never serialize arbitrary file paths,
// filenames from a provider, manifest values, app labels or raw logs.
internal fun safeIdentifier(value:String?): String? =
    value?.takeIf { it.length in 1..255 && it.matches(Regex("[A-Za-z0-9_.$-]+")) }
