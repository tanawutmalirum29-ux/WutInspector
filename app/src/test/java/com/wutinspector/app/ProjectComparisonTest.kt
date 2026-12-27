package com.wutinspector.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ProjectComparisonTest {
    private val hashA="a".repeat(64)
    private val hashB="b".repeat(64)
    private fun permission(name:String,grant:String)=JSONObject().put("name",name).put("grant",grant)
    private fun component(name:String,exported:Boolean,enabled:Boolean=true)=JSONObject().put("kind","activity").put("name",name)
        .put("exported",exported).put("enabled",enabled)
    private fun report(
        packageName:String="com.fixture.example",source:String="installed",version:Int=1,
        permissions:JSONArray=JSONArray().put(permission("android.permission.CAMERA","granted")),
        components:JSONArray=JSONArray().put(component("com.fixture.example.Main",false)),
        truncated:Boolean=false,hash:String=hashA,native:String="lib/arm64-v8a/libfixture.so"
    ):Report {
        val t=JSONObject().put("package",packageName).put("source",source).put("versionName",version.toString())
            .put("versionCode",version).put("uid",if(source=="installed")12345 else JSONObject.NULL)
            .put("targetSdk",35).put("minSdk",26).put("permissions",permissions).put("components",components)
            .put("componentInventoryTruncated",truncated).put("permissionsInventoryTruncated",false)
            .put("signerSha256",JSONArray().put(hashA)).put("signerObservation","Android current signer")
            .put("secret","NOT_RETAINED").put("path","/data/user/0/secret")
        val files=JSONArray().put(JSONObject().put("part",if(source=="installed")"base"else"imported")
            .put("bytes",123).put("sha256",hash).put("zipEntries",10).put("androidManifestPresent",true)
            .put("dex",JSONArray().put("classes.dex")).put("nativeLibraries",JSONArray().put(native))
            .put("abis",JSONArray().put("arm64-v8a")).put("inventoryTruncated",truncated))
        return Report(t,files,JSONObject().put("androidApi",35).put("token","NOT_RETAINED"),
            listOf("arbitrary string not retained"),"2026-12-27T17:00:00Z")
    }
    private fun <T> withStore(block:(ProjectStore,File)->T):T{
        val dir=kotlin.io.path.createTempDirectory("wutinspector-project-test").toFile()
        try{return block(ProjectStore(dir),dir)}finally{dir.deleteRecursively()}
    }
    @Test fun persistsTypedSnapshotsAndNoPrivatePayload(){
        withStore{store,dir->
            val p=store.create("Research")
            val v=store.saveReport(p.id,report())
            val loaded=store.load(p.id)
            assertEquals("com.fixture.example",loaded.packageName)
            assertEquals(v.snapshot,loaded.reports.single().snapshot)
            val disk=dir.listFiles()!!.single().readText()
            assertFalse(disk.contains("NOT_RETAINED"));assertFalse(disk.contains("/data/user/0"))
            assertFalse(disk.contains("arbitrary string"))
            assertEquals(1,store.list().projects.single().reportCount)
        }
    }
    @Test fun projectIsolationPackageBindingAndMultipleVersions(){
        withStore{store,_->
            val a=store.create("A");val b=store.create("B")
            store.saveReport(a.id,report(version=1));store.saveReport(a.id,report(version=2))
            assertThrows(IllegalArgumentException::class.java){store.saveReport(a.id,report(packageName="com.other.example"))}
            store.saveReport(b.id,report(packageName="com.other.example",version=3))
            assertEquals(listOf(1L,2L),store.load(a.id).reports.map{it.snapshot.versionCode})
            assertEquals(3L,store.load(b.id).reports.single().snapshot.versionCode)
            val first=store.load(a.id).reports[0];assertTrue(store.deleteReport(a.id,first.id))
            assertEquals(1,store.load(a.id).reports.size)
            assertEquals(1,store.load(b.id).reports.size)
            assertTrue(store.deleteProject(a.id));assertEquals(b.id,store.list().projects.single().id)
        }
    }
    @Test fun identifiersAndPackageMismatchAreRejectedBeforeMutation(){
        withStore{store,dir->
            val p=store.create("Safe","com.fixture.example")
            val before=dir.listFiles()!!.single().readBytes()
            assertThrows(IllegalArgumentException::class.java){store.load("../bad")}
            assertThrows(IllegalArgumentException::class.java){store.saveReport(p.id,report(packageName="com.not.this"))}
            assertArrayEquals(before,dir.listFiles()!!.single().readBytes())
        }
    }
    @Test fun projectCodecRoundTripAndTruncatedInventory(){
        val s=StaticSnapshot.fromReport(report(truncated=true));assertFalse(s.components!!.complete)
        assertFalse(s.parts!!.values.single().native!!.complete)
        assertEquals(s,SnapshotJson.decode(SnapshotJson.encode(s)))
        val p=InspectionProject("00000000-0000-0000-0000-000000000001","Demo",s.packageName,"2026-12-27T17:00:00Z",emptyList())
        val encoded=ProjectJson.encode(p);assertEquals(p,ProjectJson.decode(encoded))
        assertThrows(IllegalArgumentException::class.java){ProjectJson.decode(encoded+"trailing")}
    }
    @Test fun completeComparableDiffShowsPermissionsComponentsAndNativeHashes(){
        val old=StaticSnapshot.fromReport(report())
        val fresh=StaticSnapshot.fromReport(report(version=2,permissions=JSONArray().put(permission("android.permission.CAMERA","not-granted"))
            .put(permission("android.permission.INTERNET","granted")),components=JSONArray().put(component("com.fixture.example.Main",true))
            .put(component("com.fixture.example.Second",false)),hash=hashB,native="lib/arm64-v8a/libnew.so"))
        val result=StaticComparison.compare(old,fresh)
        assertEquals(listOf("android.permission.INTERNET"),result.sets.first{it.field=="Declared permission identifiers"}.added)
        assertEquals(listOf("activity:com.fixture.example.Second"),result.sets.first{it.field=="Manifest component identifiers"}.added)
        assertEquals(listOf(hashB),result.sets.first{it.field=="APK SHA-256 values"}.added)
        assertEquals(listOf("lib/arm64-v8a/libfixture.so"),result.sets.first{it.field=="Native library filenames"}.removed)
        assertTrue(result.attributes.any{it.field=="Manifest exported"&&it.state==DiffState.CHANGED})
        assertTrue(result.attributes.any{it.field=="Observed permission grant"&&it.state==DiffState.CHANGED})
    }
    @Test fun incompleteAndScopeDifferentNeverClaimRemovals(){
        val old=StaticSnapshot.fromReport(report())
        val missing=StaticSnapshot.fromReport(report(components=JSONArray(),truncated=true))
        val partial=StaticComparison.compare(old,missing).sets.first{it.field=="Manifest component identifiers"}
        assertEquals(DiffState.PARTIAL,partial.state);assertTrue(partial.removed.isEmpty());assertTrue(partial.observedOnlyBefore.isNotEmpty())
        val imported=StaticSnapshot.fromReport(report(source="imported-apk",permissions=JSONArray()))
        val compare=StaticComparison.compare(old,imported)
        val perms=compare.sets.first{it.field=="Declared permission identifiers"}
        assertEquals(DiffState.UNKNOWN,perms.state);assertTrue(perms.removed.isEmpty())
        assertEquals(DiffState.UNKNOWN,compare.sets.first{it.field=="APK SHA-256 values"}.state)
    }
    @Test fun unavailableFieldsRemainUnknown(){
        val a=StaticSnapshot.fromReport(report())
        val raw=report();raw.target.remove("permissions");raw.target.remove("signerSha256");raw.target.remove("versionCode")
        val b=StaticSnapshot.fromReport(raw)
        val compare=StaticComparison.compare(a,b)
        assertEquals(DiffState.UNKNOWN,compare.scalar.first{it.field=="Version code"}.state)
        assertEquals(DiffState.UNKNOWN,compare.sets.first{it.field=="Current signer SHA-256"}.state)
        assertEquals(DiffState.UNKNOWN,compare.sets.first{it.field=="Declared permission identifiers"}.state)
    }
    @Test fun invalidIdentifierNotRetainedAndCollectionPartial(){
        val raw=report(permissions=JSONArray().put(permission("bad/secret","granted")))
        val s=StaticSnapshot.fromReport(raw)
        assertTrue(s.permissions!!.values.isEmpty());assertFalse(s.permissions!!.complete)
        assertFalse(SnapshotJson.encode(s).toString().contains("bad/secret"))
    }
    @Test fun reportLimitAndBoundIdentitySurviveDeletion(){
        withStore{store,_->val p=store.create("Bound")
            repeat(ProjectJson.MAX_REPORTS){store.saveReport(p.id,report(version=it+1))}
            assertThrows(IllegalArgumentException::class.java){store.saveReport(p.id,report())}
            assertEquals(ProjectJson.MAX_REPORTS,store.load(p.id).reports.size)
            store.load(p.id).reports.forEach{store.deleteReport(p.id,it.id)}
            assertEquals("com.fixture.example",store.load(p.id).packageName)
            assertThrows(IllegalArgumentException::class.java){store.saveReport(p.id,report(packageName="other.app"))}
        }
    }
    @Test fun corruptProjectVisibleAsUnreadableDoesNotOverwriteOther(){
        withStore{store,dir->
            val a=store.create("A");val b=store.create("B")
            File(dir,"project-${a.id}.json").writeText("{broken")
            val list=store.list();assertEquals(1,list.unreadable);assertEquals(b.id,list.projects.single().id)
            assertEquals("B",store.load(b.id).name)
        }
    }
}
