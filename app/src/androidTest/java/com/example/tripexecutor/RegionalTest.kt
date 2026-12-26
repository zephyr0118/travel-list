package com.example.tripexecutor

import android.graphics.Bitmap
import android.net.LocalServerSocket
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.ui.MainViewModel
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import com.example.tripexecutor.data.*
import java.io.File
import java.net.*
import org.junit.*

/** Opt-in synthetic trips. Never read an existing user key. */
class RegionalTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private val inst get()=InstrumentationRegistry.getInstrumentation()
    private val args get()=InstrumentationRegistry.getArguments()
    private fun tap(s:String) { rule.onNodeWithText(s).performClick() }
    private fun capture(label:String) {
        rule.waitForIdle()
        Thread.sleep(550)
        val bmp=inst.uiAutomation.takeScreenshot()
        File(inst.targetContext.cacheDir,"live-$label.png").outputStream().use {bmp.compress(Bitmap.CompressFormat.PNG,100,it)}
        bmp.recycle()
    }
    private fun log(s:String) { android.util.Log.i("AlongTest","${args.getString("case")} $s") }
    @Test fun regional() {
        val area=args.getString("case")
        val spec=when(area){
            "hn"->Triple("海南","海口骑楼老街、万宁看海","椰雕体验馆")
            "ty"->Triple("太原","晋祠、古县城、刀削面","晋商博物馆")
            "fj"->Triple("福建","泉州西街、厦门沙坡尾","闽南木偶剧场")
            else->return
        }
        val vm=ViewModelProvider(rule.activity)[MainViewModel::class.java]
        check(!vm.keys.has("ALONG"))
        val keyFile=File(inst.targetContext.cacheDir,"synthetic-$area")
        fun ready() {
            val id=keyFile.readText()
            rule.runOnIdle {vm.choose(id)}
            rule.waitUntil(10000){vm.book.value?.trip?.id==id}
        }
        val phase=args.getString("phase")
        if(phase=="restore" || phase=="verify"){
            ready()
            val b=vm.book.value!!
            check(b.current?.status==ItemStatus.ACTIVE && b.route.last().purchased==true)
            if(phase=="restore") {
                check(b.route[6].title==spec.third)
                rule.runOnIdle {vm.locate(b.route[6],"跟走")}
                capture("$area-restored")
                rule.runOnIdle {vm.undo(true)}
                rule.waitUntil(10000){vm.book.value?.route?.get(6)?.title!=spec.third}
            } else check(b.route[6].title!=spec.third)
            val after=vm.book.value!!
            check(after.current==b.current && after.route.last()==b.route.last())
            rule.runOnIdle {vm.locate(after.route[6],"跟走")}
            capture("$area-$phase")
            log("$phase success keyRemoved=true progressAndTrainIntact=true")
            return
        }
        val socket=args.getString("astraSocket") ?: return
        check(socket.startsWith("travel-qa-"))
        val original=ProxySelector.getDefault()
        val server=LocalServerSocket(socket)
        try {
            server.accept().use {client->
                client.soTimeout=6000
                vm.keys.put("ALONG",client.inputStream.bufferedReader().readLine())
            }
            val port=args.getString("tunnel")?.toInt()
            if(port!=null) ProxySelector.setDefault(object:ProxySelector(){
                override fun select(uri:URI)=if(uri.host=="140.83.39.23" && uri.scheme=="https")
                    listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("10.0.2.2",port))) else listOf(Proxy.NO_PROXY)
                override fun connectFailed(uri:URI,sa:SocketAddress,ioe:java.io.IOException){}
            })
            check(vm.config.value.aiProvider=="ALONG")
            fun ask(q:String,label:String) {
                rule.onAllNodes(hasSetTextAction())[0].performTextReplacement(q)
                rule.onNodeWithText("在线助手").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                val now=SystemClock.elapsedRealtime()
                rule.waitForIdle()
                Thread.sleep(450)
                rule.onNodeWithText("同意并发送").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                rule.waitUntil(5000){vm.busy || vm.answer.isNotBlank() || vm.review!=null || vm.draft!=null}
                rule.waitUntil(80000) { !vm.busy && (vm.answer.isNotEmpty() || vm.review!=null || vm.draft!=null) }
                val elapsed=SystemClock.elapsedRealtime()-now
                log("$label ${LastResponse.stats} uiMs=$elapsed changes=${vm.review?.changes?.size} days=${vm.draft?.days?.size} answer=${vm.answer.isNotBlank()}")
                capture("$area-$label")
            }
            if(phase!="edit"){
                tap("新旅行")
                ask("虚构${spec.first}特种兵两日，2027-01-09和10日，主题${spec.second}，自行设计八站。每天严格四站，07:00、10:00、13:00、19:00各停留50分钟。第一晚住酒店，次日13:00户外散步，最后一站19:00是TRANSIT返程动车。未购票，班次待核实。","draft")
                val d=checkNotNull(vm.draft)
                check(d.days.size==2 && d.days.all {it.items.size==4})
                if(d.days.any {day->day.items.any{!it.selected}}) tap("全部选入")
                tap("导入 8 站")
                rule.waitUntil(15000) { vm.book.value?.items?.size==8 && vm.screen=="总览" && vm.book.value?.trip?.name==d.tripName }
                val b=vm.book.value!!
                check(b.route.last().type==ItemType.TRANSIT && b.route.last().startLocalTime=="19:00")
                check(b.route.none{ it.purchased==true })
                capture("$area-book")
                val train=b.route.last()
                rule.runOnIdle {
                    vm.change(b,b.route.take(5).map {Op("stop",it.id,mapOf("status" to "COMPLETED"))}+
                        Op("stop",train.id,mapOf("purchased" to "true","fixedLevel" to "HARD","boarding" to "模拟南站东入口","approach" to "35","gate" to "15")))
                }
                rule.waitUntil(12000){vm.book.value?.current?.id==b.route[5].id}
                rule.runOnIdle {vm.locate(b.route[5],"跟走")}
                tap("我到了")
                rule.waitUntil(12000){vm.book.value?.current?.arrivedAt!=null}
                keyFile.writeText(b.trip.id)
            } else ready()
            val b=vm.book.value!!
            val item=b.route[6]
            check(b.route.last().purchased==true && b.current?.status==ItemStatus.ACTIVE)
            rule.runOnIdle {vm.locate(b.current!!,"跟走")}
            capture("$area-follow")
            rule.runOnIdle {vm.locate(item,"详情")}
            tap("帮我改")
            check(vm.assistantTarget==item.id && vm.scope=="此项")
            ask("下雨了，只把这一站换成室内的${spec.third}，名称严格为${spec.third}，改为活动，停留40分钟。不要改开始时间、不要新增，晚班车别动。","diff")
            val r=checkNotNull(vm.review)
            check(r.changes.single().id==item.id)
            val revised=b.withChanges(r.changes).stop(item.id)!!
            check(revised.title==spec.third && revised.durationMinutes==40 && revised.startLocalTime==item.startLocalTime)
            tap("采纳 1 项")
            rule.waitUntil(12000){vm.book.value?.stop(item.id)?.title==spec.third}
            val a=vm.book.value!!
            check(a.current==b.current && a.route.last()==b.route.last() && a.issues().isEmpty())
            rule.runOnIdle {vm.locate(a.route.last(),"票宿")}
            capture("$area-ticket")
            rule.runOnIdle {vm.back()}
            check(vm.book.value?.current==b.current)
            log("accepted=true checks=8 stops,completed,arrival,19:00,locked,unchangedTime,40min,noConflicts")
        } finally {
            server.close()
            vm.keys.delete("ALONG")
            ProxySelector.setDefault(original)
        }
    }
}
