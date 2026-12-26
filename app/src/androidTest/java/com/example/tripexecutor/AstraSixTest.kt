package com.example.tripexecutor

import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.platform.SecureKeyStore
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import org.junit.*

class AstraSixTest {
    @Test fun publicPlanning()=runBlocking {
        val args=InstrumentationRegistry.getArguments()
        Assume.assumeTrue(args.getString("publicSix")=="yes")
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug") && android.os.Build.MODEL.contains("sdk",true))
        val keys=SecureKeyStore(ctx)
        check(keys.has("ALONG") && ctx.getSharedPreferences("ephemeral-suite",0).getBoolean("owned",false))
        val ledger=Ledger(ctx)
        val client=Chat(apiUrl(ALONG),ASTRA){keys.get("ALONG")}
        CityAtlas.index(ctx)
        val report=java.io.File(ctx.cacheDir,"six-live.txt")
        val thread=Conversation()
        val q=if(args.getString("scenario")=="county")"大同、浑源、应县三天不自驾，想去悬空寺和恒山" else "一个人从深圳出发，福建五天，福州进厦门出，经过泉州，喜欢古建和小吃，不自驾，最后一天20点前到厦门北站"
        val start=System.currentTimeMillis()
        client.task=TaskScope(thread.id,ledger=ledger)
        val pref=ctx.getSharedPreferences("layers04",0)
        val original=pref.getBoolean("research",false)
        pref.edit().putBoolean("research",true).commit()
        try{
            val input=conversationBody(ASTRA,thread,q,null,null,null,research=planningIndex(ctx,q))
            val (meta,raw)=withTimeout(285000){client.agent(ctx,input,Exchange(q,null),null,false){}}
            val checked=meta.checkedReply(raw,null)
            val plan=checked.plan
            report.appendText("elapsed="+(System.currentTimeMillis()-start)+" first="+meta.first+" state="+checked.state+" days="+plan?.days?.size+" gaps="+plan?.gaps()?.size+" citations="+Regex("https://").findAll(meta.research).count()+"\n")
            checkNotNull(plan)
            plan.days.forEach{d->report.appendText("D"+d.dayIndex+" "+d.items.joinToString{it.startTime.orEmpty()+" "+it.title+" "+it.type+(if(it.locked)" LOCK" else "")}+"\n")}
            check(plan.days.size==if(args.getString("scenario")=="county")3 else 5)
        }finally{
            pref.edit().putBoolean("research",original).commit()
            report.appendText(ledger.rows().filter{it.session==thread.id}.joinToString("\n"){it.copy(session="",requestId="",taskId="").toString()}+"\n")
        }
    }
}
