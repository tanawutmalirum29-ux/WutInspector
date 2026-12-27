package com.wutinspector.app
import org.junit.Test
import org.junit.Assert.*
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BundleImportTest {
    private fun archive(vararg names:String):File{
        val f=File.createTempFile("bundle-test",".zip")
        ZipOutputStream(f.outputStream()).use{z->names.forEach{
            z.putNextEntry(ZipEntry(it));z.write(byteArrayOf(1,2,3));z.closeEntry()
        }}
        return f
    }
    @Test fun acceptsSingleSetCopiesOnlyApksAndCleansUp(){
        val f=archive("splits/base-master.apk","splits/config-arm64.apk","assets/other")
        try{
            val paths=BundleImport.withApks(f,f.parentFile!!){parts->
                assertEquals(2,parts.size);assertEquals(1,parts.count{it.baseCandidate})
                assertTrue(parts.all{it.file.readBytes().contentEquals(byteArrayOf(1,2,3))})
                parts.map{it.file}
            }
            assertTrue(paths.none{it.exists()})
        }finally{f.delete()}
    }
    @Test fun deniesTraversalAndAmbiguousSets(){
        for(f in listOf(archive("../a.apk"),archive("v1/base.apk","v2/base.apk"),archive("v1/base.apk","v2/config.apk"))){
            try{assertThrows(IllegalArgumentException::class.java){BundleImport.withApks(f,f.parentFile!!){}}}finally{f.delete()}
        }
    }
}
