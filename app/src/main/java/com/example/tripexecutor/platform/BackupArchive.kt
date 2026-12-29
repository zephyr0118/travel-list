package com.example.tripexecutor.platform

import java.io.OutputStream
import java.util.zip.CRC32
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Apply the same uncompressed limits on both sides of a version 1 ZIP. */
internal const val BACKUP_FILE_LIMIT=25*1024*1024
internal const val BACKUP_TOTAL_LIMIT=96*1024*1024
internal const val BACKUP_COUNT_LIMIT=3000

internal class BackupBudget {
    private var remaining=BACKUP_TOTAL_LIMIT
    private var count=0
    fun add(size:Long){
        require(size in 0L..BACKUP_FILE_LIMIT.toLong()){"单项备份超出 25 MB，无法安全恢复"}
        require(size<=remaining && count<BACKUP_COUNT_LIMIT){"备份总量超过 96 MB 或文件过多，请分开保存"}
        remaining-=size.toInt()
        count++
    }
}

/** Only an unreadable source can be skipped. Never catch errors from the ZIP sink. */
private fun readablePhoto(open:()->InputStream?):List<ByteArray>?{
    try{
        val input=open() ?: return null
        return input.use{source->
            // Keep one bounded photo until its source closes successfully.
            // Avoid both a growable buffer and a second full-size array.
            val chunks=mutableListOf<ByteArray>()
            var total=0
            while(true){
                val chunk=ByteArray(32*1024)
                var used=0
                while(used<chunk.size){
                    val n=source.read(chunk,used,chunk.size-used)
                    if(n<0)break
                    if(n==0 || total+n>BACKUP_FILE_LIMIT)return null
                    total+=n
                    used+=n
                }
                if(used>0)chunks+=if(used==chunk.size)chunk else chunk.copyOf(used)
                if(used<chunk.size)break
            }
            chunks.takeIf{it.isNotEmpty()}
        }
    }catch(_:SecurityException){return null}
    catch(_:IOException){return null}
}

internal class BackupWriter(private val zip:ZipOutputStream,private val strict:Boolean) {
    private val budget=BackupBudget()
    var skipped=0
        private set
    fun entry(name:String,data:ByteArray){
        budget.add(data.size.toLong())
        zip.putNextEntry(ZipEntry(name))
        zip.write(data)
        zip.closeEntry()
    }
    fun photo(name:String,open:()->InputStream?):Boolean{
        val bytes=readablePhoto(open)
        if(bytes==null){
            check(!strict){"照片无法完整备份，请恢复读取权限或选择合并"}
            skipped++
            return false
        }
        budget.add(bytes.sumOf{it.size.toLong()})
        zip.putNextEntry(ZipEntry(name))
        bytes.forEach{zip.write(it)}
        zip.closeEntry()
        return true
    }
}

/** Keep the ZIP directory, not the sum of all private image bytes. The same
 * bounded reader verifies actual size and CRC during staging and a dry read. */
internal class BackupReader(private val zip:ZipFile){
    private val files=linkedMapOf<String,ZipEntry>()
    init{
        val budget=BackupBudget()
        val entries=zip.entries()
        while(entries.hasMoreElements()){
            val entry=entries.nextElement()
            budget.add(entry.size)
            require(".." !in entry.name && files.put(entry.name,entry)==null){"备份目录异常"}
        }
    }
    val names:Set<String> get()=files.keys
    fun size(name:String)=files[name]?.size ?: 0L

    private fun transfer(name:String,consume:(ByteArray,Int)->Unit){
        val entry=requireNotNull(files[name]){"备份缺少必要文件"}
        val buffer=ByteArray(32*1024)
        val crc=CRC32()
        var remaining=entry.size
        zip.getInputStream(entry).use{input->
            while(remaining>0L){
                val n=input.read(buffer,0,minOf(buffer.size.toLong(),remaining).toInt())
                require(n>0){"备份文件提前结束"}
                remaining-=n
                crc.update(buffer,0,n)
                consume(buffer,n)
            }
            require(input.read()==-1 && entry.crc==crc.value){"备份文件校验失败"}
        }
    }

    fun bytes(name:String):ByteArray{
        val data=ByteArray(size(name).toInt())
        var at=0
        transfer(name){buffer,n->buffer.copyInto(data,at,0,n);at+=n}
        return data
    }
    fun copy(name:String,out:OutputStream?=null)=transfer(name){buffer,n->out?.write(buffer,0,n)}
}

internal fun backupDirectory(file:File):Set<String> = ZipFile(file).use{BackupReader(it).names.toSet()}

/** Publish only closed, synchronized, checked files. A failed write must not
 * overwrite an older ZIP, leave a partial ZIP to share, or be retried as success. */
internal suspend fun checkedBackup(
    directory:File,strict:Boolean,verify:(File)->Unit,write:suspend (BackupWriter)->Unit
):File{
    check(directory.isDirectory || directory.mkdirs()){"无法写入备份目录，请检查存储空间"}
    val part=File.createTempFile("creating-",".part",directory)
    try{
        part.outputStream().use{raw->
            ZipOutputStream(raw.buffered()).use{zip->
                write(BackupWriter(zip,strict))
                zip.finish()
                zip.flush()
                raw.fd.sync()
            }
        }
        verify(part)
        return synchronized(BackupWriter::class.java){
            val prefix=if(strict)"pre-restore-" else "trip-executor-"
            var stamp=System.currentTimeMillis()
            var target=File(directory,prefix+stamp+".zip")
            while(target.exists())target=File(directory,prefix+(++stamp)+".zip")
            check(part.renameTo(target)){"备份未保存，请检查存储空间"}
            target
        }
    }finally{
        if(part.exists())part.delete()
    }
}
