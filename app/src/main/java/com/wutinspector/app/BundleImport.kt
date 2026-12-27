package com.wutinspector.app

import java.io.File
import java.util.zip.ZipFile

/** Read-only, bounded nested APK selection; never extracts OBB or other assets. */
internal object BundleImport {
    private const val MAX_PARTS=32
    data class Part(val file:File,val baseCandidate:Boolean)
    private fun looksLikeBase(name:String):Boolean{
        val simple=name.substringAfterLast('/').lowercase()
        val stem=simple.removeSuffix(".apk")
        return simple in setOf("base.apk","base-master.apk") ||
            (!stem.startsWith("config.")&&stem.matches(Regex("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*){1,8}")))
    }
    fun <T> withApks(archive:File,cache:File,block:(List<Part>)->T):T {
        require(archive.isFile&&archive.length() in 1..MAX_APK_BYTES) { "Invalid archive size" }
        val temporary=java.nio.file.Files.createTempDirectory(cache.toPath(),"inspection-bundle-").toFile()
        try{
            ZipFile(archive).use { zip ->
                if(zip.getEntry("AndroidManifest.xml")!=null) return block(listOf(Part(archive,true)))
                val entries=zip.entries();val names=HashSet<String>();val apks=ArrayList<java.util.zip.ZipEntry>()
                var count=0;var combined=0L;var nameChars=0L
                while(entries.hasMoreElements()){
                    checkCancelled()
                    val e=entries.nextElement(); val n=e.name
                    require(++count<=MAX_ENTRIES){"Archive has too many entries"}
                    nameChars+=n.length;require(nameChars<=4_000_000){"Archive names too large"}
                    require(n.length<=1024&&!n.startsWith("/")&&!n.contains('\\')&&n.split('/').none{it==".."||it=="."}&&n.none{it.code<32}){"Unsafe archive path"}
                    require(names.add(n)){"Duplicate archive entry"}
                    if(e.isDirectory||!n.endsWith(".apk",true))continue
                    require(e.size in 1..MAX_APK_BYTES&&e.compressedSize>0){"Invalid nested APK size"}
                    require(e.size<10*1024*1024||e.size/e.compressedSize<1000){"Suspicious compression ratio"}
                    combined+=e.size
                    require(combined<=MAX_APK_BYTES&&apks.size<MAX_PARTS){"Nested APK size/number limit exceeded"}
                    apks.add(e)
                }
                require(apks.isNotEmpty()){"No nested APK files"}
                if(apks.size>1){
                    // Only one unambiguous APK set. APKS files containing
                    // alternative standalone/device configurations are not mixed.
                    val named=apks.filter{looksLikeBase(it.name)}
                    require(named.size<=1){"Multiple base variants; select one APK set"}
                    val parent=named.singleOrNull()?.name?.substringBeforeLast('/',"")
                    if(parent!=null)require(apks.all{it.name.substringBeforeLast('/',"")==parent}){"Multiple APK set variants; inspect one set only"}
                }
                require(cache.usableSpace>combined+16L*1024*1024){"Not enough local storage"}
                val result=apks.mapIndexed{index,e->
                    val f=File(temporary,"part-$index.apk")
                    val copied=zip.getInputStream(e).use{input->f.outputStream().use{out->boundedCopy(input,out,e.size)}}
                    require(copied==e.size){"Nested APK length mismatch"}
                    Part(f,apks.size==1||looksLikeBase(e.name))
                }
                return block(result)
            }
        } finally { temporary.deleteRecursively() }
    }
}
