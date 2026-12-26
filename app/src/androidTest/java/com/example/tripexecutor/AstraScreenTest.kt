package com.example.tripexecutor

import android.net.LocalServerSocket
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.platform.SecureKeyStore
import java.util.concurrent.*
import org.junit.*

/** Only provisioning for a dedicated ephemeral debug AVD. No UI or plan state is touched. */
class AstraScreenTest {
    @Test fun live(){
        val args=InstrumentationRegistry.getArguments()
        val session=args.getString("alongSession")
        Assume.assumeTrue(session!=null)
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName=="com.example.tripexecutor.debug")
        val keys=SecureKeyStore(ctx)
        val prefs=ctx.getSharedPreferences("ephemeral-suite",0)
        if(session=="cleanupCheck"){
            check(!keys.has("ALONG") && !prefs.getBoolean("owned",false))
            check(prefs.edit().putBoolean("owned",true).commit())
            keys.put("ALONG","invalid-test-marker")
            check(ctx.getSharedPreferences("secure_keys",0).edit().commit())
        }
        if(session=="finish" || session=="cleanupCheck"){
            if(prefs.getBoolean("owned",false)){
                // The runner can terminate immediately. Finish disk writes before releasing ownership.
                check(ctx.getSharedPreferences("secure_keys",0).edit().remove("ALONG").commit())
                check(!keys.has("ALONG"))
                check(prefs.edit().remove("owned").commit())
            }
            return
        }
        check(!keys.has("ALONG"))
        check(session!!.matches(Regex("[a-f0-9]{32}")))
        val server=LocalServerSocket("along-"+session)
        val timer=Executors.newSingleThreadScheduledExecutor()
        timer.schedule({server.close()},25,TimeUnit.SECONDS)
        try{
            server.accept().use { c->
                c.soTimeout=5500
                c.outputStream.write((session+"\n").toByteArray())
                val value=c.inputStream.bufferedReader().readLine()
                require(!value.isNullOrBlank())
                check(prefs.edit().putBoolean("owned",true).commit())
                keys.put("ALONG",value)
                ctx.getSharedPreferences("secure_keys",0).edit().commit()
                check(keys.get("ALONG")==value)
                c.outputStream.write(1)
            }
        }finally{timer.shutdownNow();server.close()}
    }
}