package com.example.tripexecutor

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.platform.*
import kotlinx.coroutines.*
import org.junit.*
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Requires a real signed test manifest and its matching rehearsal APK in
 * cache/fixture.json and cache/fixture.apk. Never contacts a public endpoint. */
class UpgradeRehearsalTest {
    private val expected = BuildConfig.VERSION_CODE + 1
    private fun disposable():Context {
        val ins=InstrumentationRegistry.getInstrumentation()
        val ctx=ins.targetContext
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("fixture")=="yes")
        check(ctx.packageName.endsWith(".debug") && android.os.Build.MODEL.contains("sdk",true))
        check(BuildConfig.DEBUG && BuildConfig.VERSION_CODE<expected)
        check(File(ctx.cacheDir,"fixture.apk").isFile && File(ctx.cacheDir,"fixture.json").isFile)
        return ctx
    }
    private enum class Mode { NORMAL, BREAK, WRONG_TAG, DAMAGED, BAD_SIGNATURE }
    private class LocalHost(val ctx:Context) {
        var mode=Mode.NORMAL
        val offsets=mutableListOf<Long>()
        fun open(url:URL):HttpsURLConnection {
            val feed=url.path.endsWith(".json")
            return Fixture(url,File(ctx.cacheDir,if(feed)"fixture.json" else "fixture.apk"),feed,mode,offsets)
        }
    }
    private class Fixture(url:URL,val file:File,val feed:Boolean,val mode:Mode,val offsets:MutableList<Long>):HttpsURLConnection(url){
        private val start by lazy { getRequestProperty("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toLong() ?: 0L }
        override fun connect()=Unit
        override fun disconnect()=Unit
        override fun usingProxy()=false
        override fun getCipherSuite()="fixture"
        override fun getLocalCertificates():Array<java.security.cert.Certificate>?=null
        override fun getServerCertificates()=emptyArray<java.security.cert.Certificate>()
        override fun getResponseCode()=if(start==0L)200 else 206
        override fun getContentLengthLong()=file.length()-start
        override fun getHeaderField(name:String?)=when(name){
            "ETag" -> if(mode==Mode.WRONG_TAG)"\"other\"" else "\"test-fixture\""
            "Content-Range" -> "bytes $start-${file.length()-1}/${file.length()}"
            else -> null
        }
        override fun getInputStream():InputStream {
            if(feed){
                if(mode!=Mode.BAD_SIGNATURE)return file.inputStream()
                val obj=org.json.JSONObject(file.readText())
                val original=obj.getString("signature")
                obj.put("signature",(if(original[0]=='A')"B" else "A")+original.drop(1))
                return obj.toString().byteInputStream()
            }
            if(start!=0L)check(getRequestProperty("If-Range")=="\"test-fixture\"")
            offsets.add(start)
            val stream=file.inputStream().apply { channel.position(start) }
            return object:FilterInputStream(stream) {
                var total=0L
                override fun read(buffer:ByteArray,offset:Int,length:Int):Int {
                    if(mode==Mode.BREAK && total>=1_048_576L)throw IOException("Link dropped")
                    val n=super.read(buffer,offset,length)
                    if(n>0) {
                        if(mode==Mode.DAMAGED && total==0L)buffer[offset]=(buffer[offset].toInt() xor 1).toByte()
                        total+=n
                    }
                    return n
                }
            }
        }
    }
    private suspend fun Updater.waitDone()=withTimeout(120000L){while(busy)delay(100)}

    @Test fun resumeCancelAndRejectChangedBytes()=runBlocking {
        val ctx=disposable()
        val host=LocalHost(ctx)
        val part=File(ctx.filesDir,"updates/along.part")
        val apk=File(ctx.filesDir,"updates/along.apk")
        val update=Updater(ctx,this,host::open)
        update.pause(cancel=true)
        host.mode=Mode.BAD_SIGNATURE
        update.checkNow()
        update.waitDone()
        check(update.offer==null && !update.ready)
        host.mode=Mode.NORMAL
        update.checkNow()
        update.waitDone()
        check(update.offer?.versionCode==expected)
        update.download()
        update.pause(cancel=true)
        update.waitDone()
        check(!part.exists() && !apk.exists() && update.progress==0f)
        host.offsets.clear()
        host.mode=Mode.BREAK
        update.download()
        update.waitDone()
        val partial=part.length()
        check(!update.ready && partial>=1_048_576L && update.progress in 0.00001f..0.99f)
        check(host.offsets.first()==0L && host.offsets.any { it>0L })
        val restored=Updater(ctx,this,host::open)
        restored.resume()
        check(restored.offer?.versionCode==expected && restored.progress>0f)
        host.mode=Mode.NORMAL
        restored.download()
        restored.waitDone()
        check(host.offsets.last()==partial && restored.ready && apk.isFile && !part.exists())
        // Simulate being killed after writing the last byte, before rename.
        check(apk.renameTo(part))
        val offline=Updater(ctx,this){error("Complete part must not be fetched again")}
        offline.resume()
        check(offline.offer?.versionCode==expected && !offline.ready)
        offline.download()
        offline.waitDone()
        check(offline.ready && apk.isFile && !part.exists())
        RandomAccessFile(apk,"rw").use { val b=it.read();it.seek(0);it.write(b xor 1) }
        restored.install()
        restored.waitDone()
        check(!restored.ready && !apk.exists() && restored.progress==0f)
        host.mode=Mode.BREAK
        restored.download()
        restored.waitDone()
        check(part.length()>0)
        host.mode=Mode.WRONG_TAG
        restored.download()
        restored.waitDone()
        // Invalid 206 must discard the prefix. GitHub fallback starts over.
        check(host.offsets.last()==0L && restored.ready && apk.isFile)
        restored.pause(cancel=true)
        host.mode=Mode.DAMAGED
        restored.download()
        restored.waitDone()
        check(!restored.ready && !part.exists() && !apk.exists() && restored.progress==0f)
        restored.pause(cancel=true)
    }

    /** An isolated second debug identity. Even an intact file described by
     * a valid test-channel manifest must not reach the system installer. */
    @Test fun rejectOtherApkSignerWithMatchingDigest()=runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("wrongSigner")=="yes")
        val ctx=disposable()
        val host=LocalHost(ctx)
        val update=Updater(ctx,this,host::open)
        update.pause(cancel=true)
        update.checkNow()
        update.waitDone()
        val offer=checkNotNull(update.offer)
        check(offer.versionCode==expected && offer.applicationId==ctx.packageName && offer.channel=="test")
        val testApk=File(ctx.cacheDir,"fixture.apk")
        val sha=java.security.MessageDigest.getInstance("SHA-256")
        testApk.inputStream().buffered().use{input->
            val buf=ByteArray(65536)
            while(true){
                val n=input.read(buf)
                if(n<0)break
                sha.update(buf,0,n)
            }
        }
        check(testApk.length()==offer.sizeBytes && sha.digest().joinToString(""){"%02x".format(it)}==offer.sha256)
        val pm=ctx.packageManager
        @Suppress("DEPRECATION")
        val flags=android.content.pm.PackageManager.GET_SIGNATURES
        val incoming=checkNotNull(pm.getPackageArchiveInfo(testApk.path,flags))
        val installed=pm.getPackageInfo(ctx.packageName,flags)
        @Suppress("DEPRECATION")
        check(incoming.packageName==ctx.packageName && incoming.versionCode==expected &&
            incoming.versionName==offer.versionName &&
            checkNotNull(incoming.signatures).single()!=checkNotNull(installed.signatures).single())
        update.download()
        update.waitDone()
        check(host.offsets.isNotEmpty() && !update.ready && update.progress==0f)
        check(!File(ctx.filesDir,"updates/along.part").exists() && !File(ctx.filesDir,"updates/along.apk").exists())
        update.pause(cancel=true)
    }

    @Test fun downloadAndPrompt()=runBlocking {
        val ctx=disposable()
        val activity=androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java)
        val update=Updater(ctx,this,LocalHost(ctx)::open)
        update.checkNow()
        update.waitDone()
        check(update.offer?.versionCode==expected)
        update.download()
        update.waitDone()
        check(update.ready)
        update.install()
        update.waitDone()
        if(!ctx.packageManager.canRequestPackageInstalls()){
            withTimeout(75000L){while(!ctx.packageManager.canRequestPackageInstalls())delay(400)}
            update.resume()
            update.waitDone()
        }
        delay(60000)
        activity.close()
    }
}
