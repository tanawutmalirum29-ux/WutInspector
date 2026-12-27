package com.wutinspector.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal enum class ReportLevel(val label:String) { QUICK("Quick Report"), FULL("Full Analysis"), DEVELOPER("Developer Package") }

/** Classifies static evidence without claiming a runtime call or original code. */
internal object ArchitectureMapper {
    fun build(report:Report):JSONObject {
        val nodes=JSONArray();val edges=JSONArray();val evidence=JSONArray()
        fun evidence(id:String,source:String,description:String){
            evidence.put(JSONObject().put("id",id).put("source",source).put("description",description).put("status","observed"))
        }
        fun node(id:String,group:String,label:String,status:String,refs:List<String>,confidence:String){
            nodes.put(JSONObject().put("id",id).put("group",group).put("label",label).put("status",status)
                .put("confidence",confidence).put("evidenceIds",JSONArray(refs)))
        }
        fun edge(from:String,to:String,kind:String,status:String,refs:List<String>){
            edges.put(JSONObject().put("from",from).put("to",to).put("kind",kind).put("status",status).put("evidenceIds",JSONArray(refs)))
        }
        evidence("package","target_app.json#/package","Package identity returned by Android PackageManager.")
        node("app","Application Logic",report.target.optString("package"),"observed",listOf("package"),"high")
        val components=report.target.optJSONArray("components")?:JSONArray()
        val groups=mutableSetOf<String>()
        for(i in 0 until components.length()){
            val c=components.optJSONObject(i)?:continue
            val name=safeIdentifier(c.optString("name"))?:continue
            val group=when(c.optString("kind")){
                "activity"->"User Interface"
                "service"->"Background Services"
                "receiver","provider"->"Android System Integration"
                else->continue
            }
            groups.add(group)
            val id="component-$i";evidence(id,"target_app.json#/components/$i","Manifest declaration; not an observed lifecycle event.")
            node(id,group,name,"observed",listOf(id),"high")
            edge("app",id,"declares","observed",listOf(id))
        }
        for(i in 0 until report.files.length()){
            val f=report.files.optJSONObject(i)?:continue
            val libs=f.optJSONArray("nativeLibraries")?:JSONArray()
            if(libs.length()==0)continue
            groups.add("Native Components")
            val id="native-$i"
            evidence(id,"static/apk_inventory.json#/$i/nativeLibraries","Native library ZIP inventory; libraries not loaded or executed.")
            node(id,"Native Components","Native library inventory ("+libs.length()+")","observed",listOf(id),"high")
            edge("app",id,"contains","observed",listOf(id))
        }
        val permissions=report.target.optJSONArray("permissions")?:JSONArray()
        for(i in 0 until permissions.length()){
            val p=permissions.optJSONObject(i)?:continue
            if(p.optString("name")!="android.permission.INTERNET")continue
            groups.add("Network Components")
            evidence("internet-declaration","target_app.json#/permissions/$i","INTERNET permission declaration only.")
            node("network","Network Components","Possible network capability","inferred",listOf("internet-declaration"),"medium")
            edge("app","network","declares permission; use unknown","inferred",listOf("internet-declaration"));break
        }
        for(group in listOf("User Interface","Background Services","Native Components","Local Storage","Network Components","External Dependencies","Authentication Components","Android System Integration"))
            if(group !in groups) node("unknown-"+group.lowercase().replace(' ','-'),group,"Not established by current evidence","unknown",emptyList(),"unknown")
        return JSONObject().put("nodes",nodes).put("edges",edges).put("evidence",evidence)
            .put("limits","Static manifest and APK inventory only; no observed function calls, root/network/runtime behavior, or authentication analysis.")
    }

    fun markdown(map:JSONObject):String=buildString {
        appendLine("# Architecture — observed declarations and inferred categories")
        appendLine("No source reconstruction. A declaration does not establish runtime execution.")
        val nodes=map.getJSONArray("nodes")
        for(i in 0 until nodes.length()){
            val n=nodes.getJSONObject(i)
            appendLine("- "+n.getString("group")+": "+n.getString("label")+" ["+n.getString("status")+"] — evidence "+n.getJSONArray("evidenceIds"))
        }
        appendLine("\n## Relationships")
        val edges=map.getJSONArray("edges")
        for(i in 0 until edges.length()){
            val e=edges.getJSONObject(i)
            appendLine("- "+e.getString("from")+" → "+e.getString("to")+": "+e.getString("kind")+" ["+e.getString("status")+"]")
        }
    }
}

/** No raw APK bytes, strings, credentials or guessed function behavior. */
internal object StudioExport {
    private fun unavailable(reason:String)=JSONObject().put("status","unknown").put("reason",reason)
    fun documents(report:Report,level:ReportLevel,session:String?=null):LinkedHashMap<String,String>{
        val map=ArchitectureMapper.build(report)
        val manifest=report.manifest().put("reportLevel",level.name.lowercase()).put("evidenceSchema",1)
        val sessionData=if(level==ReportLevel.DEVELOPER)SessionEvidence.parse(session,report.target.optString("package"))else SessionEvidence.parse(null,report.target.optString("package"))
        val collector=report.capabilities.optJSONObject("sessionObservations")?.takeIf{sessionData.rows.isNotEmpty()}
        val result=linkedMapOf("manifest.json" to manifest.toString(2),"summary.md" to report.summary(sessionData.summary(collector)))
        if(level==ReportLevel.QUICK) return result
        result["device_info.json"]=JSONObject().put("androidApi",report.capabilities.optInt("androidApi",-1))
            .put("deviceIdentifiers","not collected").toString(2)
        result["target_app.json"]=report.target.toString(2)
        result["capabilities.json"]=report.capabilities.toString(2)
        result["static/apk_inventory.json"]=report.files.toString(2)
        result["component_map.json"]=map.toString(2)
        result["permissions.json"]=(report.target.optJSONArray("permissions")?:JSONArray()).toString(2)
        result["evidence_index.json"]=map.getJSONArray("evidence").toString(2)
        result["architecture.md"]=ArchitectureMapper.markdown(map)
        result["limitations.md"]="# Limitations\n"+report.limitations.joinToString("\n"){"- $it"}
        if(level==ReportLevel.FULL) return result
        result["app_structure.json"]=JSONObject().put("identity",report.target.optString("package"))
            .put("components",report.target.optJSONArray("components")?:JSONArray()).put("apkParts",report.files.length()).toString(2)
        fun inventory(kind:String,keys:List<String>):JSONObject{
            val entries=JSONArray()
            for(i in 0 until report.files.length()){
                val part=report.files.optJSONObject(i)?:continue
                val dex=part.optJSONObject("advancedStructure")?.optJSONArray("dex")?:continue
                for(j in 0 until dex.length()){
                    val item=dex.optJSONObject(j)?:continue
                    val entry=JSONObject().put("apkPart",part.optString("part")).put("entry",item.optString("entry"))
                        .put("status",item.optString("status","unknown"))
                    for(k in keys)if(item.has(k))entry.put(k,item.opt(k))
                    if(item.has("reason"))entry.put("reason",item.opt("reason"))
                    entries.put(entry)
                }
            }
            return JSONObject().put("status",if(entries.length()>0)"observed or explicitly limited per DEX entry" else "unknown")
                .put("targetPackage",report.target.optString("package")).put("kind",kind).put("dexEntries",entries)
        }
        result["package_inventory.json"]=inventory("package summaries",listOf("packages","knownPackages","packagesTruncated")).toString(2)
        result["class_inventory.json"]=inventory("bounded declared class identifiers",listOf("classes","declaredClasses","classesTruncated")).toString(2)
        result["method_inventory.json"]=inventory("declared method counts and referenced counts; no method bodies or names",
            listOf("declaredMethods","headerCounts","methodIdsNotDeclaredInThisDex","declaredFields")).toString(2)
        val native=JSONArray();val resources=JSONArray()
        var classSample=0;var ambiguousSample=0
        for(i in 0 until report.files.length()){
            val part=report.files.optJSONObject(i)?:continue
            val advanced=part.optJSONObject("advancedStructure")
            native.put(JSONObject().put("apkPart",part.optString("part")).put("abis",part.optJSONArray("abis")?:JSONArray())
                .put("libraryEntries",part.optJSONArray("nativeLibraries")?:JSONArray())
                .put("elfHeaders",advanced?.optJSONArray("native")?:JSONArray())
                .put("status",if(advanced?.has("native")==true)"header inventory only" else "headers unavailable")
                .put("limits","No symbols, JNI associations, function bodies or loaded-library traces."))
            resources.put(JSONObject().put("apkPart",part.optString("part")).put("counts",part.optJSONObject("resourceInventory")?:JSONObject().put("status","unknown")))
            val ds=advanced?.optJSONArray("dex")?:continue
            for(j in 0 until ds.length()){
                val classes=ds.optJSONObject(j)?.optJSONArray("classes")?:continue
                for(k in 0 until classes.length()){
                    val name=classes.optJSONObject(k)?.optString("name")?.substringAfterLast('.')?.substringAfterLast('/')?.removeSuffix(";")?:continue
                    if(name.isEmpty())continue
                    classSample++
                    if(name.length<=2||name.matches(Regex("[Il1O0]{4,}")))ambiguousSample++
                }
            }
        }
        report.capabilities.optString("reviewedVisualEvidence").takeIf{it.length in 1..4096&&it.startsWith("WutInspector — manual reviewed screenshot comparison")}?.let{
            result["visual_comparison.md"]=it
        }
        result["native_inventory.json"]=native.toString(2)
        result["resource_inventory.json"]=resources.toString(2)
        result["obfuscation_indicators.json"]=JSONObject().put("status",if(classSample>0)"inferred indicator only" else "unknown")
            .put("sampledClassNames",classSample).put("shortOrAmbiguousNames",ambiguousSample)
            .put("limitation","Bounded name sample, not proof of obfuscation, no semantic reconstruction.").toString(2)
        result["call_graph.json"]=unavailable("Function bodies and call edges not observed.").toString(2)
        val markers=JSONArray()
        val connection=JSONArray()
        val evidence=map.getJSONArray("evidence")
        val rows=sessionData.rows
        for((index,row) in rows.withIndex()){
            require(row.optString("targetPackage")==report.target.optString("package"))
            val id="session-"+row.optString("sessionId")+"-"+row.optInt("sequence")
            if(row.optString("category")=="marker"){
                markers.put(JSONObject().put("name",row.optJSONObject("details")?.optString("label")?:"unknown")
                    .put("status","user-reported").put("purpose","unknown; user observation required")
                    .put("input","unknown").put("output","unknown").put("time",row.optString("utc"))
                    .put("networkDependency","unknown").put("rootDependency","unknown").put("evidenceId",id))
                evidence.put(JSONObject().put("id",id).put("source","runtime_timeline.jsonl#row="+(index+1)).put("status","user-reported"))
            }
            if(row.optString("category")=="device_connectivity"){
                connection.put(JSONObject().put("time",row.optString("utc")).put("details",row.optJSONObject("details"))
                    .put("evidenceId",id))
                evidence.put(JSONObject().put("id",id).put("source","runtime_timeline.jsonl#row="+(index+1)).put("status","observed"))
            }
        }
        result["feature_catalog.json"]=JSONObject().put("status",if(markers.length()>0)"user-reported markers; actual feature behavior unknown" else "unknown")
            .put("features",markers).put("reason","Markers are user observations, not automated target traces.").toString(2)
        result["runtime_timeline.jsonl"]=if(rows.isEmpty())"" else rows.joinToString("\n",postfix="\n"){it.toString()}
        result["evidence_index.json"]=evidence.toString(2)
        result["filesystem_changes.jsonl"]=""
        result["network_summary.json"]=JSONObject().put("targetTraffic","not measured at app level; UID aggregate may be available")
            .put("scope","device connectivity and optional UID aggregate only; no IP/domain/port/payload collected")
            .put("deviceTransitions",connection).put("uidNetwork",collector?.optJSONObject("uidNetwork")?:unavailable("UID aggregate not collected")).toString(2)
        result["runtime_observations.json"]=JSONObject().put("source","selected authorized target lifecycle from Android UsageStats when available")
            .put("lifecycle",collector?.optJSONObject("lifecycle")?:unavailable("No OS usage lifecycle observation attached"))
            .put("deviceRamSamples",sessionData.count("device_memory")).toString(2)
        result["session_comparison.json"]=(report.capabilities.optJSONObject("selectedSessionComparison")?:sessionData.withinSession().put("crossSessionComparison","unknown; no second session attached")).toString(2)
        result["feature_specifications.md"]="# Clean-room feature specifications\nNo feature behavior established by this static report.\nFor each authorized observed feature document purpose, inputs, outputs, steps, evidence IDs, dependency on network/root (unknown until measured), public Android APIs, constraints and confidence. Do not copy implementation or access-control logic.\n"
        result["implementation_plan.md"]="# Independent implementation plan\n1. Define desired user-facing behavior from authorized observations.\n2. Design original UI and interfaces using public Android APIs.\n3. Implement and verify using owned fixtures; preserve authorization boundaries.\n4. Record tests and unknowns.\nNo generated source or presumed original code.\n"
        manifest.put("uncollectedStreams",JSONArray(if(rows.isEmpty())listOf("runtime_timeline.jsonl","filesystem_changes.jsonl") else listOf("filesystem_changes.jsonl")))
        manifest.put("sessionAttached",rows.isNotEmpty())
        if(rows.isNotEmpty()){
            manifest.put("type","inspection-with-session")
                .put("sessionId",sessionData.sessionId).put("sessionStartUtc",rows.first().optString("utc"))
                .put("sessionEndUtc",rows.last().optString("utc"))
                .put("sessionEvents",rows.size)
                .put("droppedEvents",rows.last().optJSONObject("details")?.optInt("droppedEvents",0)?:JSONObject.NULL)
        }
        result["manifest.json"]=manifest.toString(2)
        return result
    }

    fun write(report:Report,level:ReportLevel,out:OutputStream,session:String?=null){
        val docs=documents(report,level,session)
        val total=docs.values.sumOf{it.toByteArray(Charsets.UTF_8).size.toLong()}
        require(total<=50L*1024*1024){"Report exceeds 50 MiB limit; use Quick Report"}
        val checks=docs.entries.joinToString("\n",postfix="\n"){(name,content)->sha256(content.toByteArray(Charsets.UTF_8))+"  "+name}
        ZipOutputStream(out).use{zip ->
            for((name,content) in docs+("checksums.sha256" to checks)){
                checkCancelled();zip.putNextEntry(ZipEntry(name));zip.write(content.toByteArray(Charsets.UTF_8));zip.closeEntry()
            }
        }
    }
}
