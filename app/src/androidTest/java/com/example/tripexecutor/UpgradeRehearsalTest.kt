package com.example.tripexecutor

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.platform.*
import kotlinx.coroutines.*
import org.junit.*
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection

class UpgradeRehearsalTest {
    private class Fixture(url:URL,val file:File):HttpsURLConnection(url){
        override fun connect()=Unit
        override fun disconnect()=Unit
        override fun usingProxy()=false
        override fun getCipherSuite()="fixture"
        override fun getLocalCertificates():Array<java.security.cert.Certificate>?=null
        override fun getServerCertificates()=emptyArray<java.security.cert.Certificate>()
        override fun getResponseCode()=200
        override fun getInputStream()=file.inputStream()
        override fun getContentLengthLong()=file.length()
        override fun getHeaderField(name:String?)=if(name=="ETag")"test-12" else null
    }
    @Test fun downloadAndPrompt()=runBlocking {
        val ins=InstrumentationRegistry.getInstrumentation()
        val ctx:Context=ins.targetContext
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("fixture")=="yes")
        check(ctx.packageName.endsWith(".debug") && android.os.Build.MODEL.contains("sdk",true))
        val activity=androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java)
        val update=Updater(ctx,this){url->Fixture(url,File(ctx.cacheDir,if(url.path.endsWith("json"))"fixture.json" else "fixture.apk"))}
        suspend fun waitDone()=withTimeout(60000L){while(update.busy)delay(100)}
        update.checkNow()
        waitDone()
        check(update.offer?.versionCode==13)
        update.download()
        waitDone()
        check(update.ready)
        update.install()
        waitDone()
        if(!ctx.packageManager.canRequestPackageInstalls()){
            withTimeout(75000L){while(!ctx.packageManager.canRequestPackageInstalls())delay(400)}
            update.resume()
            waitDone()
        }
        delay(60000)
        activity.close()
    }
}
