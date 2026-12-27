package com.wutinspector.app

import org.junit.Test
import org.junit.Assert.*
import org.json.JSONObject
import org.json.JSONArray
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.zip.ZipInputStream

class InspectionTest {
    private fun fixture(vararg names:String):File {
        val f=File.createTempFile("inspection-test",".apk")
        ZipOutputStream(f.outputStream()).use{ zip -> names.forEach{n->zip.putNextEntry(ZipEntry(n));zip.write(byteArrayOf(1,2,3));zip.closeEntry()} }
        return f
    }
    @Test fun inventoriesOnlyKnownDexNativeNamesAndHashesExactBytes(){
        val f=fixture("AndroidManifest.xml","classes.dex","classes2.dex","lib/arm64-v8a/libfixture.so","assets/token.txt","res/layout/main.xml","resources.arsc")
        try{ val r=ApkInventory.read(f);assertEquals(7,r.entries);assertEquals(listOf("classes.dex","classes2.dex"),r.dex)
            assertEquals(listOf("arm64-v8a"),r.abis);assertEquals(sha256(f.readBytes()),r.hash);assertFalse(r.json().toString().contains("token.txt"));assertEquals(1,r.resourceCounts["assets"]);assertEquals(1,r.resourceCounts["layouts"]);assertEquals(1,r.resourceCounts["compiledResourceTables"])
        }finally{f.delete()}
    }
    @Test fun rejectsTraversalAndMissingManifest(){
        for(f in listOf(fixture("AndroidManifest.xml","../escape"),fixture("classes.dex"),fixture("AndroidManifest.xml","lib/../bad.so"))){
            try{assertThrows(IllegalArgumentException::class.java){ApkInventory.read(f)}}finally{f.delete()}
        }
    }
    @Test fun boundedCopyRejectsOversize(){
        val out=ByteArrayOutputStream()
        assertThrows(IllegalArgumentException::class.java){boundedCopy(ByteArrayInputStream(ByteArray(100)),out,99)}
        assertEquals(0,out.size())
        assertEquals(8L,boundedCopy(ByteArrayInputStream(ByteArray(8)),out,8))
    }
    @Test fun reportChecksumsAndNoUnrelatedData(){
        val report=Report(JSONObject().put("package","com.fixture.app"),JSONArray(),JSONObject().put("network","not collected"),listOf("static only"))
        val out=ByteArrayOutputStream();report.writeZip(out)
        val entries=linkedMapOf<String,ByteArray>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use{zip->while(true){val entry=zip.nextEntry?:break;entries[entry.name]=zip.readBytes()}}
        assertEquals(7,entries.size)
        val manifest=JSONObject(String(entries.getValue("manifest.json")));assertEquals(1,manifest.getInt("schemaVersion"))
        String(entries.getValue("checksums.sha256")).trim().lines().forEach{line->
            val parts=line.split("  ");assertEquals(sha256(entries.getValue(parts[1])),parts[0])
        }
        assertFalse(String(entries.getValue("target_app.json")).contains("serial"))
        assertFalse(entries.keys.any{it.contains("network/")})
    }
    @Test fun validatesStructuralIdentifiers(){
        assertEquals("com.example.Fixture\$Nested",safeIdentifier("com.example.Fixture\$Nested"))
        assertNull(safeIdentifier("/data/user/0/token"))
        assertNull(safeIdentifier("name\nsecret"))
    }
}
