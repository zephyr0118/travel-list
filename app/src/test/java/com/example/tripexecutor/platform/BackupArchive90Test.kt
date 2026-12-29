package com.example.tripexecutor.platform

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BackupArchive90Test {
    @Test fun restoreLimitsAlsoApplyBeforePublishingAnArchive(){
        val budget=BackupBudget()
        repeat(3){budget.add(25L*1024*1024)}
        budget.add(21L*1024*1024)
        assertTrue(runCatching{budget.add(1)}.isFailure)
        assertTrue(runCatching{BackupBudget().add(25L*1024*1024+1)}.isFailure)
        val entries=BackupBudget()
        repeat(3000){entries.add(0)}
        assertTrue(runCatching{entries.add(0)}.isFailure)
    }

    @Test fun revokedAccessSkipsOnlyTheMissingSourceAndNeverMasksZipErrors(){
        val sink=ByteArrayOutputStream()
        ZipOutputStream(sink).use{zip->
            val writer=BackupWriter(zip,false)
            assertFalse(writer.photo("lost"){throw SecurityException("permission revoked")})
            assertFalse(writer.photo("deleted"){throw java.io.FileNotFoundException()})
            assertFalse(writer.photo("empty"){ByteArrayInputStream(byteArrayOf())})
            assertTrue(writer.photo("kept"){ByteArrayInputStream(byteArrayOf(7,9,1))})
            assertEquals(3,writer.skipped)
        }
        ZipInputStream(ByteArrayInputStream(sink.toByteArray())).use{zip->
            assertEquals("kept",zip.nextEntry.name)
            assertArrayEquals(byteArrayOf(7,9,1),zip.readBytes())
            assertNull(zip.nextEntry)
        }
        ZipOutputStream(ByteArrayOutputStream()).use{zip->
            val writer=BackupWriter(zip,true)
            assertTrue(runCatching{writer.photo("must-save"){throw SecurityException()}}.isFailure)
        }
        val diskFull=ZipOutputStream(object:OutputStream(){
            override fun write(b:Int){throw IOException("no free space")}
        })
        val writer=BackupWriter(diskFull,false)
        try{
            val fail=runCatching{writer.photo("not-saved"){ByteArrayInputStream(byteArrayOf(1))}}
            assertTrue(fail.exceptionOrNull() is IOException)
            assertEquals(0,writer.skipped)
        }finally{runCatching{diskFull.close()}}
    }

    @Test fun aCompleteLocalZipEntryIsNotProofThatTheArchiveCanBeRestored()=runBlocking{
        val root=File("build/tmp").apply{check(isDirectory || mkdirs())}
        val dir=Files.createTempDirectory(root.toPath(),"backup-90-").toFile()
        try{
            val older=File(dir,"pre-restore-123.zip").apply{writeText("preserve")}
            val failure=runCatching{
                checkedBackup(dir,true,verify={part->
                    val bytes=part.readBytes()
                    part.writeBytes(bytes.copyOf(bytes.size-22))
                    ZipInputStream(part.inputStream()).use{zip->
                        check(zip.nextEntry.name=="one")
                        check(zip.readBytes().contentEquals(byteArrayOf(42)))
                    }
                    backupDirectory(part)
                }){it.entry("one",byteArrayOf(42))}
            }
            assertTrue(failure.exceptionOrNull() is IOException)
            assertEquals(listOf(older),dir.listFiles()!!.toList())
            assertEquals("preserve",older.readText())
        }finally{
            dir.listFiles()?.forEach{it.delete()}
            dir.delete()
        }
        Unit
    }

    @Test fun privateAttachmentStreamingChecksEveryChunkAndRejectsAChangedByte(){
        val root=File("build/tmp").apply{check(isDirectory || mkdirs())}
        val dir=Files.createTempDirectory(root.toPath(),"stream-90-").toFile()
        try{
            val file=File(dir,"pictures.zip")
            val bytes=ByteArray(256*1024+17){(it%251).toByte()}
            val name="attachments/trip/item-photo"
            ZipOutputStream(file.outputStream()).use{zip->
                val entry=java.util.zip.ZipEntry(name).apply{
                    method=java.util.zip.ZipEntry.STORED
                    size=bytes.size.toLong()
                    compressedSize=size
                    crc=java.util.zip.CRC32().apply{update(bytes)}.value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
            var count=0
            val output=object:OutputStream(){
                override fun write(b:Int){error("Use block writes")}
                override fun write(b:ByteArray,off:Int,len:Int){
                    check(len in 1..32*1024)
                    repeat(len){check(bytes[count+it]==b[off+it])}
                    count+=len
                }
            }
            java.util.zip.ZipFile(file).use{BackupReader(it).copy(name,output)}
            assertEquals(bytes.size,count)
            // Middle of the sole uncompressed entry, leaving its index intact.
            java.io.RandomAccessFile(file,"rw").use{data->
                val mid=data.length()/2
                data.seek(mid)
                val changed=data.read() xor 1
                data.seek(mid)
                data.write(changed)
            }
            assertTrue(runCatching{java.util.zip.ZipFile(file).use{BackupReader(it).copy(name)}}.isFailure)
        }finally{
            dir.listFiles()?.forEach{it.delete()}
            dir.delete()
        }
    }
}
