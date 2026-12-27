package com.wutinspector.app

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** Typed static evidence only. Missing/incomplete observations never mean absence. */
internal data class ObservedSet<T>(val values:List<T>,val complete:Boolean)
internal data class PermissionObservation(val name:String,val grant:String?)
internal data class ComponentObservation(val kind:String,val name:String,val exported:Boolean?,val enabled:Boolean?) {
    val key:String get()="$kind:$name"
}
internal data class PartObservation(
    val part:String,val bytes:Long?,val hash:String?,val entries:Int?,val manifest:Boolean?,
    val dex:ObservedSet<String>?,val native:ObservedSet<String>?,val abis:ObservedSet<String>?
)
internal data class StaticSnapshot(
    val packageName:String,val source:String?,val timestamp:String,val versionName:String?,val versionCode:Long?,
    val minSdk:Int?,val targetSdk:Int?,val uid:Int?,val observedAndroidApi:Int?,
    val permissions:ObservedSet<PermissionObservation>?,val components:ObservedSet<ComponentObservation>?,
    val signers:ObservedSet<String>?,val parts:ObservedSet<PartObservation>?
){
    companion object{
        const val MAX_COLLECTION=3000
        const val MAX_TOTAL_INVENTORY=5000
        const val MAX_REPORT_BYTES=768*1024
        private val hashPattern=Regex("[0-9a-f]{64}")
        private val partPattern=Regex("base|imported|split-[0-9]{1,3}")
        private val dexPattern=Regex("classes(?:[0-9]+)?\\.dex")
        private val nativePattern=Regex("lib/[A-Za-z0-9_-]{1,32}/[A-Za-z0-9_.+-]{1,160}\\.so")
        private val abiPattern=Regex("[A-Za-z0-9_-]{1,32}")
        private val componentKinds=setOf("activity","service","receiver","provider")
        private val grantKinds=setOf("granted","not-granted","not-applicable")
        private fun JSONObject.longOrNull(k:String):Long?{
            val n=opt(k) as? Number?:return null
            val d=n.toDouble();val value=n.toLong()
            return value.takeIf{d.isFinite()&&d==value.toDouble()}
        }
        private fun JSONObject.intOrNull(k:String):Int?=longOrNull(k)?.takeIf{it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()}?.toInt()
        private fun JSONObject.textOrNull(k:String):String?=opt(k) as? String
        private fun JSONObject.boolOrNull(k:String):Boolean?=opt(k) as? Boolean
        private fun hash(value:String?)=value?.lowercase(java.util.Locale.ROOT)?.takeIf(hashPattern::matches)
        private fun sdk(value:Int?)=value?.takeIf{it in 1..10_000}
        private fun time(value:String)=runCatching{Instant.parse(value).toString()}.getOrElse{error("Invalid observation timestamp")}

        fun fromReport(report:Report):StaticSnapshot{
            val t=report.target
            val packageName=safeIdentifier(t.textOrNull("package"))?:error("Invalid package")
            val source=t.textOrNull("source")?.takeIf{it in setOf("installed","imported-apk","imported-apk-set")}
            fun <T,K> collect(a:JSONArray?,complete:Boolean,cap:Int=MAX_COLLECTION,key:(T)->K,parse:(Any?)->T?):ObservedSet<T>?{
                if(a==null)return null
                var all=complete&&a.length()<=cap
                val values=mutableListOf<T>();val seen=HashSet<K>()
                for(i in 0 until minOf(a.length(),cap)){
                    val parsed=parse(a.opt(i))
                    if(parsed==null||!seen.add(key(parsed)))all=false else values.add(parsed)
                }
                return ObservedSet(values,all)
            }
            val perms=collect(t.optJSONArray("permissions"),t.boolOrNull("permissionsInventoryTruncated")!=true,key={p:PermissionObservation->p.name}){raw->
                val p=raw as? JSONObject?:return@collect null
                val name=safeIdentifier(p.textOrNull("name"))?:return@collect null
                val grant=p.textOrNull("grant")?.takeIf{it in grantKinds}
                PermissionObservation(name,if(source=="installed")grant?.takeUnless{it=="not-applicable"} else if(source=="imported-apk"||source=="imported-apk-set")"not-applicable" else null)
            }
            val components=collect(t.optJSONArray("components"),t.boolOrNull("componentInventoryTruncated")==false,key={c:ComponentObservation->c.key}){raw->
                val c=raw as? JSONObject?:return@collect null
                val kind=c.textOrNull("kind")?.takeIf{it in componentKinds}?:return@collect null
                val name=safeIdentifier(c.textOrNull("name"))?:return@collect null
                ComponentObservation(kind,name,c.boolOrNull("exported"),c.boolOrNull("enabled"))
            }
            val signers=collect(t.optJSONArray("signerSha256"),t.textOrNull("signerObservation")!="unavailable"&&t.boolOrNull("signerInventoryTruncated")!=true,cap=64,key={s:String->s}){raw->hash(raw as? String)}
                ?.takeIf{it.values.isNotEmpty()}
            var budget=MAX_TOTAL_INVENTORY
            fun names(array:JSONArray?,complete:Boolean,pattern:Regex):ObservedSet<String>?{
                val cap=minOf(MAX_COLLECTION,budget)
                val result=collect(array,complete,cap,key={s:String->s}){raw->(raw as? String)?.takeIf(pattern::matches)}
                budget-=result?.values?.size?:0
                return result
            }
            val parts=collect(report.files,report.files.length() in 1..128&&t.boolOrNull("filesInventoryTruncated")!=true,cap=128,key={p:PartObservation->p.part}){raw->
                val o=raw as? JSONObject?:return@collect null
                val part=o.textOrNull("part")?.takeIf(partPattern::matches)?:return@collect null
                val complete=o.boolOrNull("inventoryTruncated")==false
                PartObservation(part,o.longOrNull("bytes")?.takeIf{it in 1..MAX_APK_BYTES},hash(o.textOrNull("sha256")),
                    o.intOrNull("zipEntries")?.takeIf{it in 1..MAX_ENTRIES},o.boolOrNull("androidManifestPresent"),
                    names(o.optJSONArray("dex"),complete,dexPattern),names(o.optJSONArray("nativeLibraries"),complete,nativePattern),
                    names(o.optJSONArray("abis"),complete,abiPattern))
            }?.takeIf{it.values.isNotEmpty()}
            return StaticSnapshot(packageName,source,time(report.timestamp),
                safeIdentifier(t.textOrNull("versionName"))?.takeUnless{it=="unknown"},
                t.longOrNull("versionCode")?.takeIf{it>=0},sdk(t.intOrNull("minSdk")),sdk(t.intOrNull("targetSdk")),
                if(source=="installed")t.intOrNull("uid")?.takeIf{it>=0}else null,sdk(report.capabilities.intOrNull("androidApi")),
                perms,components,signers,parts)
        }
        internal fun valid(snapshot:StaticSnapshot):Boolean{
            if(safeIdentifier(snapshot.packageName)==null||snapshot.source?.let{it !in setOf("installed","imported-apk","imported-apk-set")}==true||
                runCatching{time(snapshot.timestamp)}.isFailure||snapshot.versionName?.let{safeIdentifier(it)==null}==true||
                snapshot.versionCode?.let{it<0}==true||listOf(snapshot.minSdk,snapshot.targetSdk,snapshot.observedAndroidApi).any{it!=null&&sdk(it)==null}||
                snapshot.uid?.let{it<0||snapshot.source!="installed"}==true)return false
            fun <T,K> unique(o:ObservedSet<T>?,cap:Int,key:(T)->K,test:(T)->Boolean)=o==null||
                (o.values.size<=cap&&o.values.map(key).distinct().size==o.values.size&&o.values.all(test))
            if(!unique(snapshot.permissions,MAX_COLLECTION,{it.name},{safeIdentifier(it.name)!=null&&
                    (it.grant==null||it.grant in grantKinds)&&
                    (snapshot.source !in setOf("imported-apk","imported-apk-set")||it.grant=="not-applicable")&&
                    (snapshot.source!="installed"||it.grant!="not-applicable")}))return false
            if(!unique(snapshot.components,MAX_COLLECTION,{it.key},{it.kind in componentKinds&&safeIdentifier(it.name)!=null}))return false
            if(!unique(snapshot.signers,64,{it},{hashPattern.matches(it)})||snapshot.signers?.values?.isEmpty()==true)return false
            var count=0
            val p=snapshot.parts
            if(p?.values?.isEmpty()==true)return false
            if(!unique(p,128,{it.part},{o->
                count+=(o.dex?.values?.size?:0)+(o.native?.values?.size?:0)+(o.abis?.values?.size?:0)
                partPattern.matches(o.part)&&(o.bytes==null||o.bytes in 1..MAX_APK_BYTES)&&
                    (o.hash==null||hashPattern.matches(o.hash))&&(o.entries==null||o.entries in 1..MAX_ENTRIES)&&
                    unique(o.dex,MAX_COLLECTION,{it},{dexPattern.matches(it)})&&
                    unique(o.native,MAX_COLLECTION,{it},{nativePattern.matches(it)})&&unique(o.abis,MAX_COLLECTION,{it},{abiPattern.matches(it)})
            }))return false
            return count<=MAX_TOTAL_INVENTORY
        }
    }
    private fun JSONObject.optional(key:String,value:Any?)=put(key,value?:JSONObject.NULL)
    /** Reconstruct a sanitized static report for preview/export. Unknowns remain explicit. */
    fun report():Report{
        val t=JSONObject().put("package",packageName).optional("source",source)
            .optional("versionName",versionName).optional("versionCode",versionCode)
            .optional("minSdk",minSdk).optional("targetSdk",targetSdk).optional("uid",uid)
        permissions?.let{p->t.put("permissions",JSONArray(p.values.map{JSONObject().put("name",it.name).optional("grant",it.grant)}))
            .put("permissionsInventoryTruncated",!p.complete)}
        components?.let{c->t.put("components",JSONArray(c.values.map{JSONObject().put("kind",it.kind).put("name",it.name)
            .optional("exported",it.exported).optional("enabled",it.enabled)})).put("componentInventoryTruncated",!c.complete)}
        signers?.let{t.put("signerSha256",JSONArray(it.values)).put("signerObservation",if(it.complete)"Stored current signer"else "Stored signer observation incomplete").put("signerInventoryTruncated",!it.complete)}
        t.put("filesInventoryTruncated",parts?.complete!=true)
        val f=JSONArray(parts?.values.orEmpty().map{p->
            val o=JSONObject().put("part",p.part).optional("bytes",p.bytes).optional("sha256",p.hash)
                .optional("zipEntries",p.entries).optional("androidManifestPresent",p.manifest)
                .put("inventoryTruncated",parts?.complete!=true||p.dex?.complete!=true||p.native?.complete!=true||p.abis?.complete!=true)
            p.dex?.let{o.put("dex",JSONArray(it.values))}
            p.native?.let{o.put("nativeLibraries",JSONArray(it.values))}
            p.abis?.let{o.put("abis",JSONArray(it.values))}
            o
        })
        val c=JSONObject().optional("androidApi",observedAndroidApi).put("staticAnalyzer","stored observations")
            .put("network","not collected").put("runtime","not collected").put("privateFiles","not collected")
        return Report(t,f,c,listOf("Stored static observations only; unknown and incomplete fields are not negative findings.",
            "No private app data, root, network payload, raw logs or credentials were collected.",
            "Hashes and certificate digests are evidence, not trust or malware verdicts."),timestamp)
    }
}

internal object SnapshotJson {
    fun encode(s:StaticSnapshot):JSONObject {
        require(StaticSnapshot.valid(s))
        fun optional(value:Any?)=value?:JSONObject.NULL
        fun <T> observed(o:ObservedSet<T>?,item:(T)->Any):Any=if(o==null)JSONObject.NULL else
            JSONObject().put("complete",o.complete).put("values",JSONArray(o.values.map(item)))
        fun names(o:ObservedSet<String>?)=observed(o){it}
        return JSONObject().put("package",s.packageName).put("source",optional(s.source)).put("timestamp",s.timestamp)
            .put("versionName",optional(s.versionName)).put("versionCode",optional(s.versionCode)).put("minSdk",optional(s.minSdk))
            .put("targetSdk",optional(s.targetSdk)).put("uid",optional(s.uid)).put("observedAndroidApi",optional(s.observedAndroidApi))
            .put("permissions",observed(s.permissions){p->JSONObject().put("name",p.name).put("grant",optional(p.grant))})
            .put("components",observed(s.components){c->JSONObject().put("kind",c.kind).put("name",c.name)
                .put("exported",optional(c.exported)).put("enabled",optional(c.enabled))})
            .put("signers",names(s.signers)).put("parts",observed(s.parts){p->JSONObject().put("part",p.part)
                .put("bytes",optional(p.bytes)).put("hash",optional(p.hash)).put("entries",optional(p.entries))
                .put("manifest",optional(p.manifest)).put("dex",names(p.dex)).put("native",names(p.native)).put("abis",names(p.abis))})
    }
    private fun JSONObject.exact(vararg allowed:String){require(keys().asSequence().toSet()==allowed.toSet())}
    private fun JSONObject.string(k:String)=get(k) as String
    private fun JSONObject.optStringStrict(k:String)=if(isNull(k))null else string(k)
    private fun JSONObject.long(k:String):Long?{
        if(isNull(k))return null
        val n=get(k) as Number;require(n.toDouble().isFinite()&&n.toDouble()==n.toLong().toDouble())
        return n.toLong()
    }
    private fun JSONObject.int(k:String)=long(k)?.also{require(it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong())}?.toInt()
    private fun JSONObject.bool(k:String)=if(isNull(k))null else get(k) as Boolean
    private fun <T> JSONObject.observed(k:String,limit:Int,parse:(Any)->T):ObservedSet<T>?{
        if(isNull(k))return null
        val o=getJSONObject(k);o.exact("complete","values")
        val a=o.getJSONArray("values");require(a.length()<=limit)
        return ObservedSet(List(a.length()){parse(a.get(it))},o.get("complete") as Boolean)
    }
    private fun JSONObject.names(k:String,limit:Int=StaticSnapshot.MAX_COLLECTION)=observed(k,limit){it as String}
    fun decode(o:JSONObject):StaticSnapshot{
        o.exact("package","source","timestamp","versionName","versionCode","minSdk","targetSdk","uid","observedAndroidApi",
            "permissions","components","signers","parts")
        val result=StaticSnapshot(o.string("package"),o.optStringStrict("source"),o.string("timestamp"),o.optStringStrict("versionName"),
            o.long("versionCode"),o.int("minSdk"),o.int("targetSdk"),o.int("uid"),o.int("observedAndroidApi"),
            o.observed("permissions",StaticSnapshot.MAX_COLLECTION){raw->
                val p=raw as JSONObject;p.exact("name","grant");PermissionObservation(p.string("name"),p.optStringStrict("grant"))
            },o.observed("components",StaticSnapshot.MAX_COLLECTION){raw->
                val c=raw as JSONObject;c.exact("kind","name","exported","enabled")
                ComponentObservation(c.string("kind"),c.string("name"),c.bool("exported"),c.bool("enabled"))
            },o.names("signers",64),o.observed("parts",128){raw->
                val p=raw as JSONObject;p.exact("part","bytes","hash","entries","manifest","dex","native","abis")
                PartObservation(p.string("part"),p.long("bytes"),p.optStringStrict("hash"),p.int("entries"),p.bool("manifest"),
                    p.names("dex"),p.names("native"),p.names("abis"))
            })
        require(StaticSnapshot.valid(result));return result
    }
}
