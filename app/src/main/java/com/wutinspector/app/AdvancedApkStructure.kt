package com.wutinspector.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.Adler32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Read-only structural inspection. Reads ZIP members in bounded sequential
 * passes; no file extraction, execution, decompilation or arbitrary strings.
 */
internal object AdvancedApkStructure {
    const val MAX_DEX_BYTES = 96L * 1024 * 1024
    private const val TOTAL_DEX_BYTES = 256L * 1024 * 1024
    private const val MAX_DEX_FILES = 24
    private const val MAX_ELF_FILES = 256
    private const val MAX_STRING_IDS = 1_000_000
    private const val MAX_OTHER_IDS = 262_144
    private const val MAX_CLASS_DEFS = 65_536
    private const val MAX_CLASSES_EXPORTED = 300
    private const val MAX_PACKAGES_EXPORTED = 200
    private val dexName=Regex("classes(?:[0-9]+)?\\.dex")
    private val libName=Regex("lib/([A-Za-z0-9_-]{1,32})/([A-Za-z0-9_.+-]{1,160}\\.so)")
    private val descriptor=Regex("L[A-Za-z0-9_$-]+(?:/[A-Za-z0-9_$-]+)*;")

    /** Share one instance across all APK parts of an inspection. */
    class Budget {
        internal var dexBytes=0L
        internal var dexFiles=0
        internal var elfFiles=0
        internal fun takeDex(bytes:Long):Boolean {
            if(bytes !in 112L..MAX_DEX_BYTES || dexFiles>=MAX_DEX_FILES ||
                bytes>TOTAL_DEX_BYTES-dexBytes) return false
            dexFiles++;dexBytes+=bytes;return true
        }
        internal fun takeElf():Boolean = if(elfFiles>=MAX_ELF_FILES) false else {elfFiles++;true}
    }

    fun inspect(file:File, budget:Budget=Budget()):JSONObject {
        require(file.isFile && file.length() in 1..MAX_APK_BYTES) { "Invalid APK size" }
        val dex=JSONArray();val native=JSONArray()
        var dexSeen=0;var nativeSeen=0;var dexSkipped=0;var nativeSkipped=0
        var count=0
        val names=HashSet<String>()
        ZipFile(file).use { zip ->
            val entries=zip.entries()
            while(entries.hasMoreElements()) {
                checkCancelled()
                val e=entries.nextElement();require(++count<=MAX_ENTRIES) { "Too many ZIP entries" }
                require(e.name.length<=1024 && !e.name.startsWith("/") && !e.name.contains('\\') &&
                    e.name.split('/').none { it==".." || it=="." } &&
                    e.name.none { it.code<32 || it.code==127 } && names.add(e.name)) { "Unsafe or duplicate ZIP entry" }
                if(e.isDirectory)continue
                if(dexName.matches(e.name)) {
                    dexSeen++
                    if(!budget.takeDex(e.size)) {
                        dexSkipped++
                        // Keep malformed/truncated files distinguishable from a budget skip.
                        if(dex.length()<MAX_DEX_FILES && e.size in 0L..111L) {
                            dex.put(base(e).put("status","invalid").put("reason","short_dex_header"))
                        }
                        continue
                    }
                    dex.put(safeEntry(e) { inspectDex({zip.getInputStream(e)},e.size) })
                } else {
                    val match=libName.matchEntire(e.name)?:continue
                    nativeSeen++
                    if(!budget.takeElf()) { nativeSkipped++;continue }
                    native.put(safeEntry(e) {
                        zip.getInputStream(e).use { inspectElf(it,e.size,match.groupValues[1]) }
                    })
                }
            }
        }
        val outcomes=(0 until dex.length()).map { dex.getJSONObject(it).getString("status") } +
            (0 until native.length()).map { native.getJSONObject(it).getString("status") }
        val unavailable=outcomes.count { it!="observed" }
        return JSONObject().put("status",if(dexSkipped+nativeSkipped+unavailable==0)"completed" else "partial")
            .put("membersWithNonObservedStatus",unavailable)
            .put("dex",dex).put("native",native)
            .put("dexEntriesObserved",dexSeen).put("dexEntriesSkippedOrTooShort",dexSkipped)
            .put("nativeEntriesObserved",nativeSeen).put("nativeEntriesSkipped",nativeSkipped)
            .put("limits",JSONObject().put("maxDexBytes",MAX_DEX_BYTES)
                .put("maxDexBytesAcrossParts",TOTAL_DEX_BYTES).put("dexFilesAcrossParts",MAX_DEX_FILES)
                .put("elfFilesAcrossParts",MAX_ELF_FILES).put("classNamesPerDex",MAX_CLASSES_EXPORTED)
                .put("packagesPerDex",MAX_PACKAGES_EXPORTED).put("stringIdsPerDex",MAX_STRING_IDS)
                .put("otherIdsPerDex",MAX_OTHER_IDS).put("classDefsPerDex",MAX_CLASS_DEFS)
                .put("reservedDexBytesAcrossParts",budget.dexBytes))
            .put("limitations",JSONArray(listOf(
                "DEX member-byte budget counts each admitted ZIP member once; parsing uses at most three sequential streaming passes plus its fixed header.",
                "Standard standalone DEX 035 and 037–040 only; DEX 041 containers and reverse endian are unsupported.",
                "DEX header, map, table indexes, checksum/signature and class-data field/method declarations checked; no bytecode or complete verifier.",
                "Method IDs include declarations and references; IDs not declared in this DEX may be defined in another DEX. Counts are per DEX, not app-wide unique or runtime calls.",
                "Only class descriptor strings referenced by class definitions are read; nonportable/long identifiers omitted. No method names or literal strings exported.",
                "ELF reads fixed header only, not dynamic symbols, imported functions, segment contents or executable trust."
            )))
    }
    private fun base(e:ZipEntry)=JSONObject().put("entry",e.name)
        .put("uncompressedBytes",if(e.size>=0)e.size else JSONObject.NULL)
    private class StructuralError(val code:String):RuntimeException()
    private class Unsupported(val code:String):RuntimeException()
    private class Bound(val code:String):RuntimeException()
    private fun valid(condition:Boolean,code:String) { if(!condition)throw StructuralError(code) }

    private fun safeEntry(e:ZipEntry,block:()->JSONObject):JSONObject {
        val result=try { block() }
        catch(ex:InterruptedException) { throw ex }
        catch(ex:StructuralError) { JSONObject().put("status","invalid").put("reason",ex.code) }
        catch(ex:Unsupported) { JSONObject().put("status","unsupported").put("reason",ex.code) }
        catch(ex:Bound) { JSONObject().put("status","skipped_limit").put("reason",ex.code) }
        catch(ex:EOFException) { JSONObject().put("status","invalid").put("reason","truncated_member") }
        catch(ex:Exception) { JSONObject().put("status","unreadable").put("reason","zip_or_io_error") }
        return base(e).also { o -> result.keys().forEach { k->o.put(k,result.get(k)) } }
    }

    private data class Table(val type:Int,val label:String,val size:Int,val offset:Long,val width:Int) {
        val end:Long get()=offset+size.toLong()*width
    }
    private data class DexHeader(val version:String,val size:Long,val dataOff:Long,val dataEnd:Long,
                                 val mapOff:Long,val tables:List<Table>,val checksum:Long,val signature:ByteArray) {
        fun table(t:Int):Table=tables.first { it.type==t }
        fun counts()=JSONObject().also { o->tables.forEach { o.put(it.label,it.size) } }
        fun dataPointer(offset:Long,align:Int=1):Boolean = offset==0L ||
            (offset in dataOff until dataEnd && offset%align==0L)
    }
    private fun little32(b:ByteArray,i:Int):Long=(0..3).fold(0L){a,n->a or ((b[i+n].toLong() and 255L) shl (n*8))}
    private fun readExactly(input:InputStream,n:Int):ByteArray {
        val b=ByteArray(n);var at=0
        while(at<n) {
            checkCancelled()
            val k=input.read(b,at,n-at);if(k<0)throw EOFException()
            if(k==0) { val x=input.read();if(x<0)throw EOFException();b[at++]=x.toByte() } else at+=k
        }
        return b
    }
    private fun header(raw:ByteArray,memberSize:Long):DexHeader {
        valid(raw.size==112 && raw[0]==100.toByte()&&raw[1]==101.toByte()&&raw[2]==120.toByte()&&
            raw[3]==10.toByte()&&raw[7]==0.toByte(),"bad_dex_magic")
        val ver=String(raw,4,3,Charsets.US_ASCII)
        if(ver !in setOf("035","037","038","039","040"))throw Unsupported("unsupported_dex_version")
        val size=little32(raw,32);valid(size==memberSize&&size>=112,"dex_file_size_mismatch")
        valid(little32(raw,36)==112L,"bad_dex_header_size")
        if(little32(raw,40)==0x78563412L)throw Unsupported("reverse_endian_dex")
        valid(little32(raw,40)==0x12345678L,"bad_endian_tag")
        val linkSize=little32(raw,44);val linkOff=little32(raw,48)
        valid((linkSize==0L&&linkOff==0L)||(linkSize>0&&linkOff>=112&&linkOff+linkSize<=size),"bad_link_section")
        val dataSize=little32(raw,104);val dataOff=little32(raw,108);val dataEnd=dataOff+dataSize
        valid(dataSize>0&&dataOff>=112&&dataOff%4==0L&&dataSize%4==0L&&dataEnd<=size,"bad_data_section")
        val mapOff=little32(raw,52);valid(mapOff in dataOff until dataEnd&&mapOff%4==0L,"bad_map_offset")
        val labels=listOf("stringIds","typeIds","protoIds","fieldIds","methodIds","classDefs")
        val widths=intArrayOf(4,4,12,8,8,32)
        val tables=labels.mapIndexed { i,label ->
            val count=little32(raw,56+i*8);val off=little32(raw,60+i*8)
            val limit=when(i){0->MAX_STRING_IDS;5->MAX_CLASS_DEFS;else->MAX_OTHER_IDS}
            if(count>limit)throw Bound("dex_table_count_limit")
            valid((count==0L&&off==0L)||(count>0&&off>=112&&off%4==0L&&off+count*widths[i]<=dataOff),
                "bad_id_table_range")
            Table(i+1,label,count.toInt(),off,widths[i])
        }
        val present=tables.filter{it.size>0}.sortedBy{it.offset}
        present.zipWithNext().forEach{(a,b)->valid(a.end<=b.offset,"overlapping_id_tables")}
        return DexHeader(ver,size,dataOff,dataEnd,mapOff,tables,little32(raw,8),raw.copyOfRange(12,32))
    }

    /** Streaming SHA-1 and Adler32 (DEX integrity fields, not publisher trust). */
    private fun validateIntegrity(open:()->InputStream,h:DexHeader) {
        val sha=MessageDigest.getInstance("SHA-1");val adler=Adler32()
        open().use{input->
            val b=ByteArray(64*1024);var total=0L
            while(total<h.size) {
                checkCancelled()
                val n=input.read(b,0,minOf(b.size.toLong(),h.size-total).toInt())
                if(n<0)throw EOFException()
                if(n==0)throw EOFException()
                val a=maxOf(0L,12-total).toInt().coerceAtMost(n)
                val s=maxOf(0L,32-total).toInt().coerceAtMost(n)
                if(a<n)adler.update(b,a,n-a)
                if(s<n)sha.update(b,s,n-s)
                total+=n
            }
            valid(input.read()==-1,"member_size_mismatch")
        }
        valid(adler.value==h.checksum,"dex_checksum_mismatch")
        valid(sha.digest().contentEquals(h.signature),"dex_signature_mismatch")
    }

    private class Cursor(private val input:InputStream,private val size:Long) {
        var pos=0L
            private set
        fun seek(target:Long) {
            valid(target in pos..size,"overlapping_or_out_of_range_data")
            while(pos<target) {
                checkCancelled()
                val n=input.skip(minOf(64L*1024,target-pos))
                if(n>0)pos+=n else byte()
            }
        }
        fun byte():Int {
            if(pos>=size)throw EOFException()
            if((pos and 4095L)==0L)checkCancelled()
            val b=input.read();if(b<0)throw EOFException();pos++;return b
        }
        fun u16():Int=byte() or (byte() shl 8)
        fun u32():Long=(0..3).fold(0L){a,n->a or (byte().toLong() shl (8*n))}
        fun uleb():Long {
            var value=0L
            for(i in 0..4) {
                val b=byte()
                if(i==4)valid(b<=15,"invalid_uleb128")
                value=value or ((b and 127).toLong() shl (i*7))
                if(b and 128==0)return value
            }
            throw StructuralError("invalid_uleb128")
        }
    }
    private fun index(value:Long,size:Int):Int {
        valid(value>=0&&value<size,"id_index_out_of_range");return value.toInt()
    }
    private data class DeclaredClass(val classIndex:Int,val offset:Long,var methods:Int=0,var fields:Int=0,
                                     var name:String?=null)
    private data class Region(val type:Int,val offset:Long,val count:Long,var end:Long=0L)
    private data class Tables(val strings:IntArray,val types:IntArray,val methodOwners:IntArray,
                              val fieldOwners:IntArray,val classes:List<DeclaredClass>,val regions:Map<Int,Region>) {
        fun inRegion(type:Int,offset:Long):Boolean = regions[type]?.let { offset in it.offset until it.end }==true
    }

    private fun tables(open:()->InputStream,h:DexHeader):Tables {
        val strings=IntArray(h.table(1).size);val types=IntArray(h.table(2).size)
        val methods=IntArray(h.table(5).size);val fields=IntArray(h.table(4).size)
        val classes=ArrayList<DeclaredClass>(h.table(6).size)
        val regions=linkedMapOf<Int,Region>()
        open().buffered(64*1024).use{ input ->
            val c=Cursor(input,h.size)
            for(t in h.tables.filter{it.size>0}.sortedBy{it.offset}) {
                c.seek(t.offset)
                when(t.type) {
                    1->for(i in strings.indices) {
                        val off=c.u32();valid(off!=0L&&h.dataPointer(off),"bad_string_data_offset");strings[i]=off.toInt()
                    }
                    2->for(i in types.indices)types[i]=index(c.u32(),strings.size)
                    3->repeat(t.size) {
                        index(c.u32(),strings.size);index(c.u32(),types.size)
                        valid(h.dataPointer(c.u32(),4),"bad_proto_parameters_pointer")
                    }
                    4->for(i in fields.indices) {
                        fields[i]=index(c.u16().toLong(),types.size);index(c.u16().toLong(),types.size)
                        index(c.u32(),strings.size)
                    }
                    5->for(i in methods.indices) {
                        methods[i]=index(c.u16().toLong(),types.size);index(c.u16().toLong(),h.table(3).size)
                        index(c.u32(),strings.size)
                    }
                    6-> {
                        val seen=HashSet<Int>();repeat(t.size) {
                            val owner=index(c.u32(),types.size)
                            valid(seen.add(owner),"duplicate_declared_class")
                            c.u32() // access flags
                            val superId=c.u32();if(superId!=0xffffffffL)index(superId,types.size)
                            valid(h.dataPointer(c.u32(),4),"bad_interfaces_pointer")
                            val source=c.u32();if(source!=0xffffffffL)index(source,strings.size)
                            valid(h.dataPointer(c.u32(),4),"bad_annotations_pointer")
                            val data=c.u32();valid(h.dataPointer(data),"bad_class_data_pointer")
                            valid(h.dataPointer(c.u32()),"bad_static_values_pointer")
                            classes.add(DeclaredClass(owner,data))
                        }
                    }
                }
            }
            c.seek(h.mapOff)
            val count=c.u32();valid(count in 2L..256L && c.pos+count*12<=h.dataEnd,"bad_map_size")
            val seen=HashSet<Int>();var prev=-1L
            repeat(count.toInt()) {
                val type=c.u16();valid(c.u16()==0,"bad_map_reserved")
                val n=c.u32();val off=c.u32()
                valid(n>0&&off>prev&&off<h.size&&seen.add(type),"bad_map_entry")
                prev=off
                regions.values.lastOrNull()?.end=off
                regions[type]=Region(type,off,n)
                when(type) {
                    0->valid(n==1L&&off==0L,"bad_map_header")
                    in 1..6->{val t=h.table(type);valid(n==t.size.toLong()&&off==t.offset,"map_table_mismatch")}
                    0x1000->valid(n==1L&&off==h.mapOff,"bad_map_list_pointer")
                    else->valid(off>=h.dataOff&&off<h.dataEnd ||
                        // method_handle and call_site IDs are fixed ID sections outside data.
                        (type in 7..8&&off>=112&&off<h.dataOff),"bad_map_section_pointer")
                }
            }
            valid(0 in seen&&0x1000 in seen&&h.tables.all{(it.size>0)==(it.type in seen)},"map_missing_required_entries")
            regions.values.lastOrNull()?.end=h.size
            valid(c.pos<=regions.getValue(0x1000).end,"map_overlaps_next_section")
        }
        val table=Tables(strings,types,methods,fields,classes,regions)
        valid(strings.isEmpty() || regions[0x2002]?.count==strings.size.toLong(),"map_string_data_count")
        for(off in strings)valid(table.inRegion(0x2002,off.toLong()),"string_data_outside_map_section")
        for(k in classes)if(k.offset!=0L)valid(table.inRegion(0x2000,k.offset),"class_data_outside_map_section")
        return table
    }

    // Decode only a class's descriptor. Unsupported MUTF-8/unusual or long
    // names are omitted, not converted to arbitrary raw strings.
    private fun className(c:Cursor):String? {
        val n=c.uleb()
        if(n !in 3L..255L)return null
        val text=StringBuilder()
        repeat(n.toInt()) {
            val b=c.byte()
            if(b !in 32..126)return null
            text.append(b.toChar())
        }
        if(c.byte()!=0)return null
        val raw=text.toString()
        if(!descriptor.matches(raw))return null
        // Structural ASCII identifiers only; no literal/string pool export.
        return raw.substring(1,raw.length-1).replace('/','.')
    }

    private fun classData(open:()->InputStream,h:DexHeader,t:Tables) {
        data class Task(val offset:Long,val c:DeclaredClass,val isData:Boolean)
        val tasks=ArrayList<Task>(t.classes.size*2)
        val descriptorOffsets=HashSet<Long>()
        for(k in t.classes) {
            val off=t.strings[t.types[k.classIndex]].toLong()
            valid(descriptorOffsets.add(off),"duplicate_class_descriptor")
            tasks.add(Task(off,k,false))
            if(k.offset!=0L)tasks.add(Task(k.offset,k,true))
        }
        val methodSeen=BooleanArray(t.methodOwners.size);val fieldSeen=BooleanArray(t.fieldOwners.size)
        open().buffered(64*1024).use { input->
            val c=Cursor(input,h.dataEnd)
            for(task in tasks.sortedBy{it.offset}) {
                c.seek(task.offset)
                val owner=task.c.classIndex
                if(!task.isData) {
                    task.c.name=className(c)
                    valid(c.pos<=t.regions.getValue(0x2002).end,"class_descriptor_overlaps_next_section")
                    continue
                }
                val sf=c.uleb();val inf=c.uleb();val direct=c.uleb();val virtual=c.uleb()
                valid(sf+inf<=fieldSeen.size&&direct+virtual<=methodSeen.size,"class_data_count_out_of_range")
                fun members(count:Long,isMethod:Boolean) {
                    val seen=if(isMethod)methodSeen else fieldSeen
                    val owners=if(isMethod)t.methodOwners else t.fieldOwners
                    var id=0L
                    repeat(count.toInt()){n->
                        val diff=c.uleb();valid(n==0||diff>0,"duplicate_member_delta")
                        id+=diff
                        val i=index(id,seen.size)
                        valid(!seen[i]&&owners[i]==owner,"declared_member_owner_or_duplicate")
                        seen[i]=true
                        c.uleb() // access flags
                        if(isMethod) {
                            val off=c.uleb()
                            valid(h.dataPointer(off,4)&&(off==0L||t.inRegion(0x2001,off)),"bad_code_pointer")
                        }
                    }
                }
                members(sf,false);members(inf,false);members(direct,true);members(virtual,true)
                valid(c.pos<=t.regions.getValue(0x2000).end,"class_data_overlaps_next_section")
                task.c.methods=(direct+virtual).toInt();task.c.fields=(sf+inf).toInt()
            }
        }
    }

    private fun inspectDex(open:()->InputStream,memberSize:Long):JSONObject {
        val h=open().use{header(readExactly(it,112),memberSize)}
        validateIntegrity(open,h)
        val t=tables(open,h)
        classData(open,h,t)
        val methods=t.classes.sumOf{it.methods};val fields=t.classes.sumOf{it.fields}
        val names=t.classes.filter{it.name!=null}.sortedBy{it.name}
        val classes=JSONArray()
        names.take(MAX_CLASSES_EXPORTED).forEach{k->
            classes.put(JSONObject().put("name",k.name).put("declaredMethods",k.methods).put("declaredFields",k.fields))
        }
        data class Aggregate(var classes:Int=0,var methods:Int=0)
        val packages=sortedMapOf<String,Aggregate>()
        // Count all recognized classes in each package, even those whose
        // individual names aren't exported due the output cap.
        for(k in names) {
            val name=requireNotNull(k.name);val key=name.substringBeforeLast('.',"default-package")
            packages.getOrPut(key){Aggregate()}.apply{this.classes++;this.methods+=k.methods}
        }
        val p=JSONArray()
        packages.entries.take(MAX_PACKAGES_EXPORTED).forEach{(name,a)->
            p.put(JSONObject().put("package",name).put("declaredClasses",a.classes).put("declaredMethods",a.methods))
        }
        return JSONObject().put("status","observed").put("dexVersion",h.version)
            .put("integrity","checksum_and_signature_match")
            .put("validation","header_map_id_indexes_class_data; not full bytecode verifier")
            .put("headerCounts",h.counts()).put("declaredClasses",t.classes.size)
            .put("declaredMethods",methods).put("declaredFields",fields)
            .put("methodIdsNotDeclaredInThisDex",t.methodOwners.size-methods)
            .put("fieldIdsNotDeclaredInThisDex",t.fieldOwners.size-fields)
            .put("classNamesRecognized",names.size).put("classNamesOmittedUnportable",t.classes.size-names.size)
            .put("classes",classes).put("classesTruncated",names.size>MAX_CLASSES_EXPORTED)
            .put("knownPackages",packages.size).put("packages",p)
            .put("packagesTruncated",packages.size>MAX_PACKAGES_EXPORTED)
    }

    /** Fixed ELF header only; no symbols, dependencies or segment data. */
    private fun inspectElf(input:InputStream,size:Long,abi:String):JSONObject {
        valid(size>=52,"short_elf_header")
        val ident=readExactly(input,16)
        valid(ident[0]==127.toByte()&&ident[1]==69.toByte()&&ident[2]==76.toByte()&&ident[3]==70.toByte(),"bad_elf_magic")
        val cls=ident[4].toInt();val endian=ident[5].toInt()
        valid(cls in 1..2&&endian in 1..2&&ident[6].toInt()==1,"bad_elf_ident")
        val headerSize=if(cls==1)52 else 64
        valid(size>=headerSize,"short_elf_header")
        val raw=ident+readExactly(input,headerSize-16)
        fun number(off:Int,n:Int):Long {
            var v=0L
            for(i in 0 until n) {
                val byte=raw[off+if(endian==1)n-1-i else i].toLong() and 255
                if(v>Long.MAX_VALUE/256)throw StructuralError("elf_integer_out_of_range")
                v=v*256+byte
                valid(v>=0,"elf_integer_out_of_range")
            }
            return v
        }
        val type=number(16,2).toInt();val machine=number(18,2).toInt()
        valid(number(20,4)==1L,"bad_elf_version")
        val phoff=number(if(cls==1)28 else 32,if(cls==1)4 else 8)
        val shoff=number(if(cls==1)32 else 40,if(cls==1)4 else 8)
        val at=if(cls==1)40 else 52
        valid(number(at,2)==headerSize.toLong(),"bad_elf_header_size")
        val phent=number(at+2,2);val phnum=number(at+4,2);val shent=number(at+6,2)
        val shnum=number(at+8,2);val shstr=number(at+10,2)
        fun range(off:Long,count:Long,width:Long,expected:Int) {
            if(count==0L)return
            valid(width==expected.toLong()&&off>=headerSize&&off<=size&&count*width<=size-off,"elf_table_range")
        }
        if(phnum!=65535L)range(phoff,phnum,phent,if(cls==1)32 else 56)
        else range(phoff,1,phent,if(cls==1)32 else 56)
        if(shnum!=0L)range(shoff,shnum,shent,if(cls==1)40 else 64)
        else if(shoff!=0L)range(shoff,1,shent,if(cls==1)40 else 64)
        if(shnum>0&&shstr!=65535L)valid(shstr<shnum,"elf_shstr_index")
        val arch=when(machine){3->"x86";40->"ARM";62->"x86_64";183->"AArch64";243->"RISC-V";else->"unknown"}
        val expected=when(abi) {
            "armeabi","armeabi-v7a"->40 to 1;"arm64-v8a"->183 to 2;"x86"->3 to 1;"x86_64"->62 to 2;"riscv64"->243 to 2;else->null
        }
        val sectionExtended=shnum==0L&&shoff!=0L
        return JSONObject().put("status","observed").put("validation","fixed_elf_header_only")
            .put("directoryAbi",abi).put("elfClass",if(cls==1)"ELF32" else "ELF64")
            .put("byteOrder",if(endian==1)"little-endian" else "big-endian")
            .put("machine",machine).put("architecture",arch).put("type",type)
            .put("abiHeaderAgreement",if(expected==null)JSONObject.NULL else expected==(machine to cls)&&endian==1)
            .put("programHeaderCount",if(phnum==65535L)JSONObject.NULL else phnum)
            .put("sectionHeaderCount",if(sectionExtended)JSONObject.NULL else shnum)
            .put("extendedHeaderCountsNotRead",phnum==65535L||sectionExtended||shstr==65535L)
    }
}
