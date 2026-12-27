package com.wutinspector.app

internal enum class DiffState { SAME, CHANGED, UNKNOWN, PARTIAL }
internal data class ScalarDelta(val field:String,val before:String?,val after:String?,val state:DiffState)
internal data class ValueDelta(val identifier:String,val field:String,val before:String?,val after:String?,val state:DiffState)
internal data class SetDelta(
    val field:String,val state:DiffState,val added:List<String>,val removed:List<String>,
    val observedOnlyBefore:List<String>,val observedOnlyAfter:List<String>,val common:Int,val reason:String?=null
)
internal data class StaticComparisonResult(val packageName:String,val olderUtc:String,val newerUtc:String,
    val scalar:List<ScalarDelta>,val sets:List<SetDelta>,val attributes:List<ValueDelta>,val notes:List<String>){
    fun summary():String=buildString{
        appendLine("Static comparison: $packageName")
        appendLine("Before: $olderUtc")
        appendLine("After: $newerUtc")
        scalar.forEach{d->appendLine("${d.field}: ${d.state} · ${d.before?:"unknown"} → ${d.after?:"unknown"}")}
        fun values(label:String,values:List<String>){
            if(values.isEmpty())return
            appendLine("  $label (${values.size})")
            values.take(100).forEach{appendLine("    $it")}
            if(values.size>100)appendLine("    … ${values.size-100} more observed entries")
        }
        sets.forEach{d->
            appendLine(d.field+": "+d.state+" · common "+d.common)
            d.reason?.let{appendLine("  $it")}
            values("Added in comparable observations",d.added)
            values("Removed in comparable observations",d.removed)
            values("Observed only before (not confirmed removed)",d.observedOnlyBefore)
            values("Observed only after (not confirmed added)",d.observedOnlyAfter)
        }
        appendLine("Observed changed/unknown attributes: ${attributes.size}")
        attributes.take(200).forEach{d->appendLine("${d.identifier} / ${d.field}: ${d.state} · ${d.before?:"unknown"} → ${d.after?:"unknown"}")}
        if(attributes.size>200)appendLine("… ${attributes.size-200} more observed attributes")
        notes.forEach{appendLine("- $it")}
    }
}
internal object StaticComparison {
    fun compare(before:StaticSnapshot,after:StaticSnapshot):StaticComparisonResult{
        require(before.packageName==after.packageName){"Different package identities cannot be compared in one project"}
        require(StaticSnapshot.valid(before)&&StaticSnapshot.valid(after))
        val sameScope=before.source!=null&&before.source==after.source
        fun scalar(field:String,a:Any?,b:Any?,comparable:Boolean=true):ScalarDelta=
            ScalarDelta(field,a?.toString(),b?.toString(),when{
                !comparable||a==null||b==null->DiffState.UNKNOWN
                a==b->DiffState.SAME
                else->DiffState.CHANGED
            })
        fun listCounts(p:ObservedSet<PartObservation>?):Int?=p?.takeIf{it.complete}?.values?.size
        val scalars=listOf(
            scalar("Source",before.source,after.source),scalar("Version name",before.versionName,after.versionName),
            scalar("Version code",before.versionCode,after.versionCode),scalar("Minimum SDK",before.minSdk,after.minSdk),
            scalar("Target SDK",before.targetSdk,after.targetSdk),scalar("Observed Android API",before.observedAndroidApi,after.observedAndroidApi),
            scalar("Device-local UID",before.uid,after.uid,before.source=="installed"&&after.source=="installed"),
            scalar("APK part count",listCounts(before.parts),listCounts(after.parts),sameScope)
        )
        fun <T> keys(set:ObservedSet<T>?,convert:(T)->String)=set?.let{ObservedSet(it.values.map(convert),it.complete)}
        fun delta(field:String,a:ObservedSet<String>?,b:ObservedSet<String>?,comparable:Boolean=true):SetDelta{
            val old=a?.values.orEmpty().toSet();val newer=b?.values.orEmpty().toSet()
            val oldOnly=(old-newer).sorted();val newOnly=(newer-old).sorted()
            val certain=comparable&&a?.complete==true&&b?.complete==true
            val state=when{
                !comparable||a==null||b==null->DiffState.UNKNOWN
                !certain->DiffState.PARTIAL
                oldOnly.isEmpty()&&newOnly.isEmpty()->DiffState.SAME
                else->DiffState.CHANGED
            }
            val reason=when{
                !comparable->"Observation scopes differ; absence is not established."
                a==null||b==null->"One or both collections are unavailable."
                !certain->"Inventory is incomplete; absence is not established."
                else->null
            }
            return SetDelta(field,state,if(certain)newOnly else emptyList(),if(certain)oldOnly else emptyList(),
                if(!certain)oldOnly else emptyList(),if(!certain)newOnly else emptyList(),(old intersect newer).size,reason)
        }
        fun aggregate(parts:ObservedSet<PartObservation>?,extract:(PartObservation)->ObservedSet<String>?):ObservedSet<String>?{
            if(parts==null)return null
            val lists=parts.values.map(extract)
            if(lists.all{it==null})return null
            return ObservedSet(lists.filterNotNull().flatMap{it.values}.distinct(),parts.complete&&lists.all{it?.complete==true})
        }
        fun hashes(parts:ObservedSet<PartObservation>?):ObservedSet<String>?{
            if(parts==null)return null
            val all=parts.values.map{it.hash}
            if(all.all{it==null})return null
            return ObservedSet(all.filterNotNull().distinct(),parts.complete&&all.none{it==null})
        }
        val sets=listOf(
            delta("Declared permission identifiers",keys(before.permissions){it.name},keys(after.permissions){it.name},sameScope),
            delta("Manifest component identifiers",keys(before.components){it.key},keys(after.components){it.key},sameScope),
            delta("Current signer SHA-256",before.signers,after.signers),
            delta("APK SHA-256 values",hashes(before.parts),hashes(after.parts),sameScope),
            delta("DEX filenames",aggregate(before.parts){it.dex},aggregate(after.parts){it.dex},sameScope),
            delta("Native library filenames",aggregate(before.parts){it.native},aggregate(after.parts){it.native},sameScope),
            delta("ABI names",aggregate(before.parts){it.abis},aggregate(after.parts){it.abis},sameScope)
        )
        val attributes=mutableListOf<ValueDelta>()
        fun compareValue(id:String,field:String,a:Any?,b:Any?,comparable:Boolean){
            val d=scalar(field,a,b,comparable)
            if(d.state!=DiffState.SAME)attributes+=ValueDelta(id,field,d.before,d.after,d.state)
        }
        val pBefore=before.permissions?.values.orEmpty().associateBy{it.name}
        val pAfter=after.permissions?.values.orEmpty().associateBy{it.name}
        for(id in (pBefore.keys intersect pAfter.keys).sorted()){
            val a=pBefore.getValue(id).grant;val b=pAfter.getValue(id).grant
            compareValue(id,"Observed permission grant",a,b,before.source=="installed"&&after.source=="installed")
        }
        val cBefore=before.components?.values.orEmpty().associateBy{it.key}
        val cAfter=after.components?.values.orEmpty().associateBy{it.key}
        for(id in (cBefore.keys intersect cAfter.keys).sorted()){
            val a=cBefore.getValue(id);val b=cAfter.getValue(id)
            compareValue(id,"Manifest exported",a.exported,b.exported,sameScope)
            compareValue(id,"Manifest enabled",a.enabled,b.enabled,sameScope)
        }
        return StaticComparisonResult(before.packageName,before.timestamp,after.timestamp,scalars,sets,attributes,listOf(
            "Static evidence only. No runtime, network or private-file behavior inferred.",
            "Permission grants and UID are observations from the scan device; imported APKs have no installed grant state.",
            "Native/DEX names are observed ZIP inventory. The split part number is not a stable APK identity, so hashes are compared as sets.",
            "Signer/hash changes alone do not imply malware, publisher trust or security verdict."
        ))
    }
}
