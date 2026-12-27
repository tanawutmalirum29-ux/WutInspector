package com.wutinspector.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal class AndroidAnalyzer(private val context:Context) {
    private val pm=context.packageManager
    data class Target(val label:String,val packageName:String)
    private val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_ACTIVITIES or
        PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS or
        if(Build.VERSION.SDK_INT>=28) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES

    fun apps():List<Target> {
        val intent=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val visible=pm.queryIntentActivities(intent,0).mapNotNull {
            val app=it.activityInfo?.applicationInfo ?: return@mapNotNull null
            val name=safeIdentifier(app.packageName) ?: return@mapNotNull null
            Target(it.loadLabel(pm).toString().take(100),name)
        }
        return (visible+Target("WutInspector",context.packageName)).distinctBy{it.packageName}.sortedBy{it.label.lowercase()}
    }
    fun capabilities() = JSONObject().put("androidApi",Build.VERSION.SDK_INT)
        .put("staticAnalyzer","available")
        .put("installedPicker","visible launcher apps plus WutInspector; Android package visibility applies")
        .put("apkImport","APK and unambiguous XAPK/APKS sets through SAF; split manifest/signature limitations apply")
        .put("root","not requested; root privileges not used or assumed")
        .put("network","device connectivity state in explicitly recorded sessions only; per-app endpoints/traffic not collected").put("runtime","user-reported session markers and device-wide RAM only; target runtime not collected").put("privateFiles","not collected")
        .put("internetPermission",false)

    fun installed(packageName:String):Report {
        require(safeIdentifier(packageName)!=null)
        @Suppress("DEPRECATION")
        val info=pm.getPackageInfo(packageName,flags)
        val app=requireNotNull(info.applicationInfo)
        val paths=listOf(app.sourceDir)+app.splitSourceDirs.orEmpty().toList()
        require(paths.size in 1..128) { "Too many split APK files" }
        val total=paths.sumOf{File(it).length()}
        require(total in 1..MAX_APK_BYTES) { "APK files exceed the size limit" }
        val files=JSONArray()
        val budget=AdvancedApkStructure.Budget()
        paths.forEachIndexed { index,path ->
            checkCancelled()
            val inventory=ApkInventory.read(File(path))
            files.put(inventory.json().put("part",if(index==0)"base" else "split-"+index)
                .put("advancedStructure",AdvancedApkStructure.inspect(File(path),budget)))
        }
        return report(info,files,true)
    }

    fun imported(file:File):Report = BundleImport.withApks(file,context.cacheDir){parts ->
        if(parts.size==1){
            val source=parts.single().file
            val inventory=ApkInventory.read(source)
            @Suppress("DEPRECATION")
            val info=pm.getPackageArchiveInfo(source.absolutePath,flags) ?: error("Android could not parse this APK")
            report(info,JSONArray().put(inventory.json().put("part","imported").put("advancedStructure",AdvancedApkStructure.inspect(source))),false)
        }else{
            val base=parts.singleOrNull{it.baseCandidate} ?: error("Bundle base APK not uniquely identified")
            @Suppress("DEPRECATION")
            val info=pm.getPackageArchiveInfo(base.file.absolutePath,flags) ?: error("Android could not parse bundle base")
            val files=JSONArray()
            val budget=AdvancedApkStructure.Budget()
            parts.forEachIndexed{index,part->
                val inventory=ApkInventory.read(part.file)
                @Suppress("DEPRECATION")
                val partInfo=if(part==base) info else pm.getPackageArchiveInfo(part.file.absolutePath,flags)
                require(partInfo==null||partInfo.packageName==info.packageName){"Bundle contains a different package"}
                @Suppress("DEPRECATION")
                fun certs(p:PackageInfo)=if(Build.VERSION.SDK_INT>=28) p.signingInfo?.apkContentsSigners.orEmpty().map{sha256(it.toByteArray())}.toSet() else p.signatures.orEmpty().map{sha256(it.toByteArray())}.toSet()
                val baseCert=certs(info)
                val partCert=partInfo?.let{certs(it)}.orEmpty()
                require(baseCert.isEmpty()||partCert.isEmpty()||baseCert==partCert){"Bundle contains mismatching signer"}
                files.put(inventory.json().put("part",if(part==base)"base" else "split-"+index)
                    .put("advancedStructure",AdvancedApkStructure.inspect(part.file,budget))
                    .put("packageValidation",if(partInfo!=null)"package matched base" else "unavailable; Android could not parse split independently")
                    .put("signerValidation",if(baseCert.isNotEmpty()&&partCert.isNotEmpty())"matched current signer digests" else "unavailable"))
            }
            val output=report(info,files,false)
            output.target.put("source","imported-apk-set").put("permissionsInventoryTruncated",true).put("componentInventoryTruncated",true).put("manifestScope","base only; split declarations and signatures not independently verified")
            output.copy(limitations=output.limitations+listOf("APK set is not installed or merged; split manifest/signature compatibility is unverified. Multiple variant bundles must be separated before inspection."))
        }
    }

    private fun report(info:PackageInfo,files:JSONArray,installed:Boolean):Report {
        val permissions=JSONArray()
        val names=info.requestedPermissions.orEmpty()
        require(names.size<=MAX_NAMES) { "Too many declared permissions" }
        names.forEachIndexed{ i, name ->
            safeIdentifier(name)?.let{
                val grant=if(installed) {
                    val flag=info.requestedPermissionsFlags?.getOrNull(i)
                    if(flag==null) "unknown" else if(flag and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0) "granted" else "not-granted"
                } else "not-applicable"
                permissions.put(JSONObject().put("name",it).put("grant",grant))
            }
        }
        val components=JSONArray()
        fun add(kind:String,name:String?,exported:Boolean,enabled:Boolean) {
            if(components.length()>=MAX_NAMES) return
            val id=safeIdentifier(name) ?: return
            components.put(JSONObject().put("kind",kind).put("name",id).put("exported",exported).put("enabled",enabled))
        }
        info.activities.orEmpty().forEach{add("activity",it.name,it.exported,it.enabled)}
        info.services.orEmpty().forEach{add("service",it.name,it.exported,it.enabled)}
        info.receivers.orEmpty().forEach{add("receiver",it.name,it.exported,it.enabled)}
        info.providers.orEmpty().forEach{add("provider",it.name,it.exported,it.enabled)}
        @Suppress("DEPRECATION")
        val signers=if(Build.VERSION.SDK_INT>=28) info.signingInfo?.apkContentsSigners.orEmpty() else info.signatures.orEmpty()
        val app=info.applicationInfo
        @Suppress("DEPRECATION")
        val vc=if(Build.VERSION.SDK_INT>=28) info.longVersionCode else info.versionCode.toLong()
        val target=JSONObject().put("package",safeIdentifier(info.packageName)?:error("Invalid package identifier"))
            .put("source",if(installed)"installed" else "imported-apk")
            .put("versionName",safeIdentifier(info.versionName)?: "unknown")
            .put("versionCode",vc).put("uid",if(installed && app!=null) app.uid else JSONObject.NULL)
            .put("minSdk",app?.minSdkVersion ?: JSONObject.NULL).put("targetSdk",app?.targetSdkVersion ?: JSONObject.NULL)
            .put("permissions",permissions).put("permissionsInventoryTruncated",permissions.length()!=names.size).put("components",components)
            .put("componentInventoryTruncated",components.length()!=info.activities.orEmpty().size+info.services.orEmpty().size+info.receivers.orEmpty().size+info.providers.orEmpty().size)
            .put("signerSha256",JSONArray(signers.map{sha256(it.toByteArray())}))
            .put("signerObservation",if(signers.isEmpty())"unavailable" else "Android PackageManager current signer; not proof of publisher trust")
        return Report(target,files,capabilities(),listOf(
            "Static metadata only; APK is not executed, extracted or installed.",
            "Package visibility limits installed app discovery; use APK import for other authorized packages.",
            "Permission grants reflect installed target at scan time only; imported APK has no grants.",
            "Static scan does not use Root or collect private app data, runtime/network traces, memory dumps or raw logs. Optional session observations are separate.",
            "Manifest values, provider paths, arbitrary labels and external filenames omitted; DEX structural declarations are bounded; no original source or method bodies.",
            "Signer digest is evidence, not malware or authenticity verdict; native inventory is ZIP name metadata."
        ))
    }
}
