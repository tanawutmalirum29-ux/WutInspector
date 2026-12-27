package com.wutinspector.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.UUID

internal data class SavedVersion(val id:String,val savedUtc:String,val snapshot:StaticSnapshot)
internal data class InspectionProject(val id:String,val name:String,val packageName:String?,val createdUtc:String,val reports:List<SavedVersion>)
internal data class ProjectSummary(val id:String,val name:String,val packageName:String?,val reportCount:Int,val lastObserved:String?)
internal data class ProjectListing(val projects:List<ProjectSummary>,val unreadable:Int)

internal object ProjectJson {
    const val MAX_PROJECT_BYTES=4*1024*1024
    const val MAX_REPORTS=20
    val idPattern=Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private fun validTime(t:String)=runCatching{Instant.parse(t)}.isSuccess
    fun validName(n:String)=n.isNotBlank()&&n.length<=64&&n.none{it.isISOControl()}
    fun validate(p:InspectionProject):Boolean{
        return idPattern.matches(p.id)&&validName(p.name)&&(p.packageName==null||safeIdentifier(p.packageName)!=null)&&
            validTime(p.createdUtc)&&p.reports.size<=MAX_REPORTS&&p.reports.map{it.id}.distinct().size==p.reports.size&&
            p.reports.all{idPattern.matches(it.id)&&validTime(it.savedUtc)&&it.snapshot.packageName==p.packageName&&StaticSnapshot.valid(it.snapshot)}
    }
    fun encode(p:InspectionProject):String{
        require(validate(p))
        val reports=p.reports.map{v->
            val snapshot=SnapshotJson.encode(v.snapshot)
            require(snapshot.toString().toByteArray(Charsets.UTF_8).size<=StaticSnapshot.MAX_REPORT_BYTES){"Report exceeds storage limit"}
            JSONObject().put("id",v.id).put("savedUtc",v.savedUtc).put("snapshot",snapshot)
        }
        val json=JSONObject().put("version",1).put("id",p.id).put("name",p.name).put("package",p.packageName?:JSONObject.NULL)
            .put("createdUtc",p.createdUtc).put("reports",JSONArray(reports)).toString()
        require(json.toByteArray(Charsets.UTF_8).size<=MAX_PROJECT_BYTES){"Project exceeds storage limit"}
        return json
    }
    private fun safeDepth(s:String):Boolean{
        var quoted=false;var escaped=false;val stack=ArrayDeque<Char>()
        for(c in s){
            if(quoted){when{escaped->escaped=false;c=='\\'->escaped=true;c=='"'->quoted=false};continue}
            when(c){'"'->quoted=true;'{' ,'['->{stack.addLast(c);if(stack.size>16)return false}
                '}',']'->{val a=stack.removeLastOrNull()?:return false;if((c=='}'&&a!='{')||(c==']'&&a!='['))return false}}
        }
        return !quoted&&stack.isEmpty()
    }
    private fun JSONObject.exact(vararg allowed:String){require(keys().asSequence().toSet()==allowed.toSet())}
    private fun JSONObject.string(k:String)=get(k) as String
    fun decode(json:String):InspectionProject{
        require(json.toByteArray(Charsets.UTF_8).size<=MAX_PROJECT_BYTES&&safeDepth(json))
        val tok=JSONTokener(json);val o=tok.nextValue() as JSONObject
        require(tok.nextClean()=='\u0000');o.exact("version","id","name","package","createdUtc","reports")
        require((o.get("version") as? Number)?.toDouble()==1.0)
        val a=o.getJSONArray("reports");require(a.length()<=MAX_REPORTS)
        val result=InspectionProject(o.string("id"),o.string("name"),if(o.isNull("package"))null else o.string("package"),o.string("createdUtc"),
            List(a.length()){i->
                val v=a.getJSONObject(i);v.exact("id","savedUtc","snapshot")
                val s=v.getJSONObject("snapshot");require(s.toString().toByteArray(Charsets.UTF_8).size<=StaticSnapshot.MAX_REPORT_BYTES)
                SavedVersion(v.string("id"),v.string("savedUtc"),SnapshotJson.decode(s))
            })
        require(validate(result));return result
    }
}

/** One private, atomically replaced JSON per project. No APKs or source files
 * are retained. Project IDs are generated UUIDs, never names or external paths.
 */
internal class ProjectStore(private val root:File){
    constructor(context:Context):this(File(context.filesDir,"inspection-projects-v1"))
    companion object{private val gate=Any();const val MAX_PROJECTS=24}
    private fun ensureRoot(){
        if(!root.isDirectory)check(root.mkdirs()){"Cannot open project library"}
        require(root.isDirectory)
    }
    private fun path(id:String):File{
        require(ProjectJson.idPattern.matches(id)){"Invalid project ID"}
        ensureRoot()
        val f=File(root,"project-$id.json")
        require(f.canonicalFile.parentFile==root.canonicalFile&&f.canonicalFile.name==f.name)
        return f
    }
    private fun fileIds():List<String>{
        ensureRoot()
        return root.listFiles().orEmpty().mapNotNull{f->
            if(!f.isFile||!f.name.startsWith("project-")||!f.name.endsWith(".json"))null
            else f.name.removePrefix("project-").removeSuffix(".json").takeIf(ProjectJson.idPattern::matches)
        }.sorted()
    }
    fun list():ProjectListing=synchronized(gate){
        val ids=fileIds()
        val summaries=mutableListOf<ProjectSummary>();var unreadable=(ids.size-MAX_PROJECTS).coerceAtLeast(0)
        for(id in ids.take(MAX_PROJECTS)){
            runCatching{read(id)}.onSuccess{p->
                summaries+=ProjectSummary(p.id,p.name,p.packageName,p.reports.size,p.reports.maxOfOrNull{it.snapshot.timestamp})
            }.onFailure{unreadable++}
        }
        ProjectListing(summaries.sortedBy{it.name.lowercase(java.util.Locale.ROOT)},unreadable)
    }
    fun load(id:String):InspectionProject=synchronized(gate){read(id)}
    fun create(name:String,packageName:String?=null):InspectionProject=synchronized(gate){
        require(fileIds().size<MAX_PROJECTS){"Project library full"}
        require(ProjectJson.validName(name)&&(packageName==null||safeIdentifier(packageName)!=null))
        var id:String
        do{id=UUID.randomUUID().toString()}while(path(id).exists())
        val project=InspectionProject(id,name,packageName,Instant.now().toString(),emptyList());write(project);project
    }
    fun saveReport(projectId:String,report:Report):SavedVersion=saveSnapshot(projectId,StaticSnapshot.fromReport(report))
    fun saveSnapshot(projectId:String,snapshot:StaticSnapshot):SavedVersion=synchronized(gate){
        val old=read(projectId)
        require(old.packageName==null||old.packageName==snapshot.packageName){"Project is bound to a different package"}
        require(old.reports.size<ProjectJson.MAX_REPORTS){"Project report limit reached"}
        require(StaticSnapshot.valid(snapshot))
        val version=SavedVersion(UUID.randomUUID().toString(),Instant.now().toString(),snapshot)
        write(old.copy(packageName=snapshot.packageName,reports=old.reports+version));version
    }
    fun rename(id:String,name:String):InspectionProject=synchronized(gate){
        require(ProjectJson.validName(name));val p=read(id).copy(name=name);write(p);p
    }
    fun deleteReport(projectId:String,reportId:String):Boolean=synchronized(gate){
        require(ProjectJson.idPattern.matches(reportId));val old=read(projectId)
        if(old.reports.none{it.id==reportId})return@synchronized false
        // Preserve package binding even after removing all versions.
        write(old.copy(reports=old.reports.filter{it.id!=reportId}));true
    }
    fun deleteProject(id:String):Boolean=synchronized(gate){path(id).delete()}
    private fun read(id:String):InspectionProject{
        val f=path(id);require(f.isFile&&f.length() in 1..ProjectJson.MAX_PROJECT_BYTES.toLong()){"Missing or oversized project"}
        val p=ProjectJson.decode(f.readText(Charsets.UTF_8));require(p.id==id);return p
    }
    private fun write(p:InspectionProject){
        val data=ProjectJson.encode(p).toByteArray(Charsets.UTF_8)
        val destination=path(p.id)
        val temp=File.createTempFile("project-write-",".tmp",root)
        try{
            FileOutputStream(temp).use{it.write(data);it.fd.sync()}
            Files.move(temp.toPath(),destination.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        }finally{temp.delete()}
    }
}
