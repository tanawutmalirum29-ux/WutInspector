package com.wutinspector.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.Adler32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AdvancedApkStructureTest {
    private val canary="SECRET_CANARY_NOT_EXPORTED"
    private data class DexFixture(val bytes:ByteArray,val classDefOffset:Int,val dataOffset:Int)
    private fun fixIntegrity(bytes:ByteArray) {
        MessageDigest.getInstance("SHA-1").digest(bytes.copyOfRange(32,bytes.size)).copyInto(bytes,12)
        val checksum=Adler32().apply{update(bytes,12,bytes.size-12)}.value
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(8,checksum.toInt())
    }

    /** Our synthetic DEX fixture contains one declared native method and a
     * referenced method ID. No executable code, external APK or protected
     * data is involved. It tests structural parsing, not VM loadability. */
    private fun dexFixture():DexFixture {
        val strings=listOf("Lcom/wutinspector/OwnedFixture;","Ljava/lang/Object;","V","declaredMethod",canary)
        val stringsOff=112
        val typesOff=stringsOff+strings.size*4
        val protoOff=typesOff+3*4
        val methodOff=protoOff+12
        val classesOff=methodOff+2*8
        val dataOff=classesOff+32
        val data=ByteArrayOutputStream()
        val offsets=strings.map { text ->
            val off=dataOff+data.size()
            data.write(text.length);data.write(text.toByteArray(Charsets.US_ASCII));data.write(0)
            off
        }
        val classDataOff=dataOff+data.size()
        // ULEB counts (static fields, instance fields, direct methods,
        // virtual methods); first method index 0, public static native, no code.
        data.write(byteArrayOf(0,0,1,0,0,0x89.toByte(),0x02,0))
        while((dataOff+data.size())%4!=0)data.write(0)
        val mapOff=dataOff+data.size()
        val mapItems=listOf(
            Triple(0,1,0),Triple(1,strings.size,stringsOff),Triple(2,3,typesOff),
            Triple(3,1,protoOff),Triple(5,2,methodOff),Triple(6,1,classesOff),
            Triple(0x2002,strings.size,dataOff),Triple(0x2000,1,classDataOff),
            Triple(0x1000,1,mapOff)
        )
        val map=ByteBuffer.allocate(4+12*mapItems.size).order(ByteOrder.LITTLE_ENDIAN)
        map.putInt(mapItems.size)
        for((type,size,offset) in mapItems)map.putShort(type.toShort()).putShort(0).putInt(size).putInt(offset)
        data.write(map.array())
        while(data.size()%4!=0)data.write(0)
        val bytes=ByteArray(dataOff+data.size())
        val b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        b.put("dex\n035\u0000".toByteArray(Charsets.US_ASCII))
        b.putInt(32,bytes.size);b.putInt(36,112);b.putInt(40,0x12345678)
        b.putInt(52,mapOff)
        b.putInt(56,strings.size);b.putInt(60,stringsOff)
        b.putInt(64,3);b.putInt(68,typesOff)
        b.putInt(72,1);b.putInt(76,protoOff)
        b.putInt(88,2);b.putInt(92,methodOff)
        b.putInt(96,1);b.putInt(100,classesOff)
        b.putInt(104,data.size());b.putInt(108,dataOff)
        offsets.forEachIndexed{i,o->b.putInt(stringsOff+i*4,o)}
        b.putInt(typesOff,0);b.putInt(typesOff+4,1);b.putInt(typesOff+8,2)
        b.putInt(protoOff,2);b.putInt(protoOff+4,2);b.putInt(protoOff+8,0)
        b.position(methodOff)
        b.putShort(0).putShort(0).putInt(3)
        b.putShort(0).putShort(0).putInt(4)
        b.position(classesOff)
        b.putInt(0).putInt(1).putInt(1).putInt(0).putInt(-1).putInt(0).putInt(classDataOff).putInt(0)
        data.toByteArray().copyInto(bytes,dataOff)
        fixIntegrity(bytes)
        return DexFixture(bytes,classesOff,dataOff)
    }
    private fun elf(machine:Int=183):ByteArray {
        val b=ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        b.put(byteArrayOf(127,69,76,70,2,1,1,0,0,0,0,0,0,0,0,0))
        b.putShort(16,3);b.putShort(18,machine.toShort());b.putInt(20,1)
        b.putShort(52,64);b.putShort(54,56);b.putShort(58,64)
        return b.array()
    }
    private fun inspect(entries:Map<String,ByteArray>,budget:AdvancedApkStructure.Budget=AdvancedApkStructure.Budget()):JSONObject {
        val file=File.createTempFile("owned-structure-fixture",".apk")
        try {
            ZipOutputStream(file.outputStream()).use { zip->
                for((name,bytes) in entries){zip.putNextEntry(ZipEntry(name));zip.write(bytes);zip.closeEntry()}
            }
            return AdvancedApkStructure.inspect(file,budget)
        } finally {file.delete()}
    }
    @Test fun declaredMethodsAndReferencesAreCountedWithoutLiteralStrings() {
        val r=inspect(linkedMapOf("classes.dex" to dexFixture().bytes,"lib/arm64-v8a/libowned.so" to elf()))
        val d=r.getJSONArray("dex").getJSONObject(0)
        assertEquals("observed",d.optString("status"))
        assertEquals("035",d.getString("dexVersion"))
        assertEquals(2,d.getJSONObject("headerCounts").getInt("methodIds"))
        assertEquals(1,d.getInt("declaredMethods"))
        assertEquals(1,d.getInt("methodIdsNotDeclaredInThisDex"))
        assertEquals(1,d.getInt("declaredClasses"))
        val c=d.getJSONArray("classes").getJSONObject(0)
        assertEquals("com.wutinspector.OwnedFixture",c.getString("name"))
        assertEquals(1,c.getInt("declaredMethods"))
        assertEquals("com.wutinspector",d.getJSONArray("packages").getJSONObject(0).getString("package"))
        assertFalse(r.toString().contains(canary));assertFalse(r.toString().contains("declaredMethod\""))
        val e=r.getJSONArray("native").getJSONObject(0)
        assertEquals("AArch64",e.getString("architecture"));assertTrue(e.getBoolean("abiHeaderAgreement"))
    }
    @Test fun checksumMismatchAndOutOfRangeClassDataAreInvalid() {
        val dex=dexFixture()
        val tampered=dex.bytes.copyOf();tampered[tampered.lastIndex]=1
        val bad=inspect(mapOf("classes.dex" to tampered)).getJSONArray("dex").getJSONObject(0)
        assertEquals("invalid",bad.getString("status"));assertEquals("dex_checksum_mismatch",bad.getString("reason"))
        val pointer=dex.bytes.copyOf()
        ByteBuffer.wrap(pointer).order(ByteOrder.LITTLE_ENDIAN).putInt(dex.classDefOffset+24,pointer.size)
        fixIntegrity(pointer)
        val out=inspect(mapOf("classes.dex" to pointer)).getJSONArray("dex").getJSONObject(0)
        assertEquals("invalid",out.getString("status"));assertEquals("bad_class_data_pointer",out.getString("reason"))
    }
    @Test fun unsupportedContainerAndElfMismatchRemainExplicit() {
        val dex=dexFixture().bytes.copyOf()
        "041".toByteArray().copyInto(dex,4);fixIntegrity(dex)
        val r=inspect(mapOf("classes.dex" to dex,"lib/arm64-v8a/libmismatch.so" to elf(62)))
        assertEquals("unsupported",r.getJSONArray("dex").getJSONObject(0).getString("status"))
        assertEquals("x86_64",r.getJSONArray("native").getJSONObject(0).getString("architecture"))
        assertFalse(r.getJSONArray("native").getJSONObject(0).getBoolean("abiHeaderAgreement"))
    }
    @Test fun sharedBudgetCapsAcrossParts() {
        val budget=AdvancedApkStructure.Budget()
        val bytes=dexFixture().bytes
        val first=inspect((1..24).associate { "classes${it}.dex" to bytes },budget)
        assertEquals(24,first.getJSONArray("dex").length())
        val second=inspect(mapOf("classes.dex" to bytes),budget)
        assertEquals(1,second.getInt("dexEntriesSkippedOrTooShort"))
        assertEquals(0,second.getJSONArray("dex").length())
        assertEquals("partial",second.getString("status"))
    }
    @Test fun rejectsUnsafeZipPathsAndShortElf() {
        assertTrue(runCatching{inspect(mapOf("../escape" to byteArrayOf(1)))}.isFailure)
        val r=inspect(mapOf("lib/x86/libshort.so" to byteArrayOf(1,2)))
        assertEquals("invalid",r.getJSONArray("native").getJSONObject(0).getString("status"))
    }
}
