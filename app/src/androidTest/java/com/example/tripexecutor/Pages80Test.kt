package com.example.tripexecutor

import android.view.WindowManager
import androidx.compose.ui.test.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.platform.DepartureChecks
import com.example.tripexecutor.ui.dayLabel
import kotlinx.coroutines.runBlocking
import org.junit.*

/** Run before seeding the disposable emulator. No fixture is created or removed here. */
class EmptyPages80Test:TripScreenFixture("pages80") {
    override val useBook=false

    @Test fun firstRunAndPacking(){
        require(vm.trips.value.isEmpty() && vm.book.value==null)
        visible("行囊")
        snap("empty")
        tap("行囊")
        visible("带上第一趟旅行")
        snap("empty-bag")
        tap("创建计划")
        verify("出发灵感")
    }
}

/** Exercise the real page stack, persisted mutations and cancellation on an offline test device. */
class Pages80Test:TripScreenFixture("pages80") {
    override val transfer=true

    private fun scrollTo(label:String):SemanticsNodeInteraction {
        val target=hasText(label)
        if(rule.onAllNodes(target).fetchSemanticsNodes().isEmpty()){
            rule.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(target)
        }
        return visible(label).performScrollTo().assertIsDisplayed()
    }

    private fun partial(text:String):SemanticsNodeInteraction{
        val choices=rule.onAllNodesWithText(text,substring=true)
        rule.waitUntil(8000){choices.fetchSemanticsNodes().isNotEmpty()}
        return choices.onFirst()
    }
    private fun publicSettings(){
        tap("我的");tap("设置");tap("地图和公开资料")
    }

    @Test fun secretEditorNeverExposesAPreview(){
        tap("我的");tap("设置");tap("AI 和地图服务")
        tap("管理个人密钥")
        fun protected()=rule.runOnIdle{
            (rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)!=0
        }
        check(protected())
        visible("保存密钥").assertIsNotEnabled()
        // Bring the entire action row into the vertical viewport before
        // scrolling its independent horizontal strip to the delete button.
        rule.onNodeWithContentDescription("助手 API Key").performScrollTo()
        visible("地图和公开资料").performScrollTo()
        visible("删除密钥").performScrollTo().assertIsDisplayed().performClick()
        visible("确定删除个人密钥吗？").assertIsDisplayed()
        check(protected())
        tap("取消")
        rule.onNodeWithText("确定删除个人密钥吗？").assertDoesNotExist()
        visible("收起密钥输入").performScrollTo().assertIsDisplayed().performClick()
        rule.onNodeWithContentDescription("助手 API Key").assertDoesNotExist()
        check(!protected())
        snap("keys-closed")
    }

    @Test fun sourcePermissionsAndWeatherWithMissingReports(){
        val source=ctx.getSharedPreferences("public_sources61",0)
        val service="api.openverse.org"
        val prev=source.getLong(service,0L)
        val prefs=ctx.getSharedPreferences("layers04",0)
        val research=prefs.getBoolean("research",prefs.getBoolean("online",false))
        val weather=DepartureChecks.enabled(ctx)
        try{
            source.edit().putLong(service,System.currentTimeMillis()+600000L).apply()
            publicSettings()
            if(!research)icon("查找公开地点和实景图")
            visible("暂缓查询的来源").performScrollTo()
            partial(service).performScrollTo()
            snap("source-cooldown")
            if(!weather)rule.onNodeWithContentDescription("出发前核查天气").performScrollTo().performClick()
            visible("现在核查").performScrollTo()
            snap("weather")
            tap("现在核查")
            partial("未来三天暂无可核查的城市").performScrollTo()
            snap("weather-empty")
            rule.waitUntil(12000){rule.onAllNodesWithText("近期暂无符合条件的行程").fetchSemanticsNodes().isEmpty()}
            scrollTo("清理公开图片缓存").performClick()
            visible("清理已下载的公开图片？");snap("cache")
            tap("取消")
        }finally{
            rule.runOnIdle{
                DepartureChecks.set(ctx,weather)
                prefs.edit().putBoolean("research",research).apply()
                val back=source.edit()
                if(prev==0L)back.remove(service) else back.putLong(service,prev)
                back.apply()
            }
        }
    }

    @Test fun backUpModesAndAttribution(){
        tap("我的");tap("设置");tap("备份与恢复")
        scrollTo("导出当前旅行");visible("全量备份")
        snap("export")
        scrollTo("恢复 ZIP");visible("导入 JSON")
        snap("merge")
        tap("覆盖")
        scrollTo("确认替换本地数据，选择 ZIP")
        snap("replace")
        tap("合并");visible("恢复 ZIP")
        tap("备份与恢复");tap("地点照片与数据来源")
        partial("城市与地物索引").performScrollTo()
        visible("GeoNames").performScrollTo()
        visible("CC BY 4.0")
        snap("licenses")
    }

    @Test fun savedPlacesMapRepeatedSelectionAndBatch(){
        val code=fixture.takeLast(6)
        val ids=mutableMapOf<String,String>()
        try {
            listOf("景山南门" to 39.9231,"北海公园" to 39.9272).forEachIndexed{i,(title,lat)->
                val name=title+" · "+code
                val id=runBlocking{vm.repo.newPlace(name,"CN","北京",latitude=lat,
                    longitude=if(i==0)116.396 else 116.389,tags="散步")}
                ids[id]=name
            }
            tap("收藏")
            val query=rule.onAllNodes(hasSetTextAction()).onFirst()
            query.performTextReplacement("这次没有收藏"+code)
            visible("没有匹配的收藏");snap("saved-missing")
            query.performTextReplacement(code)
            visible(ids.values.first())
            tap("地图");visible("收起地图");snap("saved-map");tap("收起地图")
            tap("多选")
            ids.values.forEach{scrollTo(it).performClick()}
            scrollTo("加入某天 · 2")
            snap("saved-batch");tap("加入某天 · 2")
            visible("加入 "+fixture);snap("saved-day")
            val day=book.days.first()
            tap(dayLabel(day))
            verify("变更预览")
            snap("saved-preview")
            tap("确认调整")
            verify("收藏")
            rule.waitUntil(12000){vm.book.value?.on(day.id)?.count{it.title in ids.values}==2}
            tap("多选")
            ids.values.forEach{scrollTo(it).performClick()}
            scrollTo("加入某天 · 2").performClick()
            tap(dayLabel(day));visible("这一天已经安排了所选地点")
            snap("saved-duplicate")
            check(runBlocking{vm.store.read(book.trip.id)}.on(day.id).count{it.title in ids.values}==2)
        }finally{
            runBlocking{for((id,name) in ids)if(vm.db.dao().getPlace(id)?.name==name)vm.repo.deletePlace(id)}
        }
    }

    @Test fun transferMarginAndLockedEntry(){
        val risk=partial("天津站换乘")
        risk.performScrollTo().performClick()
        visible("天津站 · 换乘时间")
        snap("transfer")
        tap("看车次");verify("详情")
        snap("ticket")
        show("行囊")
        scrollTo("别错过这些时间")
        scrollTo("故宫博物院")
        snap("deadlines")
        show("清单");visible("轻装出发")
        snap("packing")
    }

    @Test fun copyRetainsDatesButNotPurchasedTickets(){
        show("总览")
        scrollTo("迟到与临时调整");snap("summary-actions")
        scrollTo("另开一份比较");snap("summary-copy")
        tap("另开一份比较")
        rule.waitUntil(10000){vm.book.value?.trip?.name==fixture+"（副本）"}
        val copy=checkNotNull(vm.book.value)
        try{
            check(copy.trip.id!=book.trip.id && copy.trip.startDate==book.trip.startDate)
            check(copy.route.size==book.route.size && copy.route.none{it.purchased==true || it.actualCostMinor!=null})
            snap("copy")
        }finally{
            rule.runOnIdle{vm.choose(book.trip.id)}
            rule.waitUntil(10000){vm.book.value?.trip?.id==book.trip.id}
            check(copy.trip.name==fixture+"（副本）" && copy.trip.id!=book.trip.id)
            runBlocking{vm.repo.deleteTrip(copy.trip)}
        }
    }

    @Test fun archiveAndReopen(){
        show("总览")
        scrollTo("归档");snap("summary-archive");tap("归档")
        verify("变更预览");snap("archive-preview");tap("确认调整")
        rule.waitUntil(10000){vm.trips.value.any{it.id==book.trip.id && it.archived}}
        show("旅行");scrollTo("已归档");tap("已归档")
        visible(fixture)
        snap("archive")
        rule.runOnIdle { vm.choose(book.trip.id) }
        rule.waitUntil(12000){rule.onAllNodesWithText("行程已更新 · 可撤销").fetchSemanticsNodes().isEmpty()}
        show("总览");scrollTo("取消归档").performClick()
        verify("变更预览");tap("确认调整")
        rule.waitUntil(10000){vm.trips.value.any{it.id==book.trip.id && !it.archived}}
    }

    @Test fun undoOnlyMyRemovedFixture(){
        show("总览");scrollTo("删除旅行").performClick()
        visible("确定删除这趟旅行吗？");snap("delete")
        tap("确认删除");visible("已删除「"+fixture+"」")
        snap("undo")
        tap("撤销")
        rule.waitUntil(10000){vm.deletion==null && vm.trips.value.any{it.id==book.trip.id}}
        check(runBlocking{vm.store.read(book.trip.id)}.route.map{it.id}==book.route.map{it.id})
        snap("restored")
    }

    @Test fun conflictsLinkToTheAffectedStop(){
        show("冲突")
        val issue=book.issues().first { message->book.route.any { it.title in message } }
        scrollTo(issue)
        snap("conflicts")
        tap(issue)
        verify("日程")
        check(book.route.any{it.id==vm.focus && it.title in issue})
        snap("conflicts-target")
    }

    @Test fun editableExchangeRates(){
        show("花费");scrollTo("汇率快照").performClick()
        val inputs=rule.onAllNodes(hasSetTextAction())
        visible("保存汇率快照")
        val code=if(book.trip.baseCurrency=="JPY")"USD" else "JPY"
        inputs.onFirst().performScrollTo().performTextReplacement(code)
        inputs.onLast().performTextReplacement("0")
        tap("保存汇率快照");visible("请输入大于零的汇率");snap("rate-invalid")
        inputs.onLast().performTextReplacement("0.048")
        tap("保存汇率快照")
        visible("汇率已保存")
        val entry="1 "+code+" = 0.048 "+book.trip.baseCurrency
        scrollTo(entry)
        inputs.onLast().performTextReplacement("0.048")
        tap("保存汇率快照");visible("这条汇率没有变化")
        inputs.onLast().performTextReplacement("0.047")
        tap("保存汇率快照")
        visible("重新换算这次旅行的花费")
        snap("rate-recompute")
        tap("确认重算")
        scrollTo("1 "+code+" = 0.047 "+book.trip.baseCurrency)
        snap("rate-done")
    }

    @Test fun hotelAndCategory(){
        val stay=book.route.last{it.type==ItemType.HOTEL}
        rule.runOnIdle{vm.edit("stop",stay.id)}
        verify("编辑")
        rule.onNodeWithContentDescription("入住晚数").performScrollTo().assertIsDisplayed()
        snap("hotel")
        partial("类别    ").performScrollTo().performClick()
        visible("住宿");snap("category")
        tap("取消")
    }

    @Test fun offlineMapFailureAndDeletionPreview(){
        val sight=book.on(book.days.first().id).last()
        rule.runOnIdle{vm.edit("stop",sight.id)}
        verify("编辑");tap("改天、照片和其他资料")
        scrollTo("用高德搜索地点");snap("lookup")
        tap("用高德搜索地点")
        partial("高德检索不可用").performScrollTo()
        snap("lookup-error")
        scrollTo("删除此项").performClick()
        verify("变更预览")
        visible("确认删除");snap("item-delete")
        back("编辑")
        check(runBlocking{vm.store.read(book.trip.id)}.stop(sight.id)!=null)
    }

    @Test fun incorrectTripDatesDoNotSave(){
        rule.runOnIdle{vm.edit("day",book.days.first().id,mapOf("date" to "2027-13-40"))}
        verify("编辑")
        tap("保存")
        partial("日期")
        rule.waitForIdle()
        check(vm.screen=="编辑")
        snap("date-error")
        check(runBlocking{vm.store.read(book.trip.id)}.days.first().date==book.days.first().date)
    }

    private fun daily(day:Int=0) {
        val selected=book.days[day]
        rule.runOnIdle {vm.select(selected.id);vm.go("日程")}
        rule.waitUntil(15000){rule.onAllNodesWithTag("journey-stream").fetchSemanticsNodes().isNotEmpty()}
    }

    @Test fun dailyAddAndTarget(){
        daily()
        rule.onAllNodesWithText("添加").onLast().performClick()
        visible("添加住宿");snap("add")
        partial("添加至  ").performClick()
        visible("待计划")
        snap("target")
        rule.onNode(hasText("待计划") and hasAnyAncestor(isPopup())).performClick()
        visible("添加至  待计划")
        val field=rule.onAllNodes(hasSetTextAction()).onLast()
        field.performTextReplacement("东华门")
        visible("让 AI 查找并安排")
        scrollTo("添加此地点")
        snap("search")
        tap("添加此地点");verify("编辑")
        visible("东华门");snap("manual-add")
        tap("取消");verify("日程")
        check(runBlocking{vm.store.read(book.trip.id)}.on(null).isEmpty())
    }

    @Test fun dailyOverviewCanExpandAndSelectHotelDay(){
        daily()
        tap("总览");visible("计划概览");tap("展开全部")
        rule.onNodeWithTag("overview-day-2").performScrollTo()
        snap("all-days")
        rule.onNodeWithTag("overview-day-2").performClick()
        rule.waitUntil(6000){vm.dayId==book.days.last().id}
        val stay=book.route.last{it.type==ItemType.HOTEL}
        rule.onNodeWithTag("journey-stream").performScrollToNode(hasText(stay.title,substring=true))
        partial(stay.title).performScrollTo()
        snap("stay")
    }

    @Test fun preventReorderingProtectedLeg(){
        daily(1)
        tap("编辑")
        val stop=book.on(book.days.last().id).first()
        val match=hasAnyAncestor(hasTestTag("order:"+stop.id)) and isSelectable()
        rule.onNode(match).performScrollTo().performClick()
        tap("下移")
        visible("这段有受保护的安排，不能直接换位")
        snap("order-reject")
        check(runBlocking{vm.store.read(book.trip.id)}.route.map{it.id}==book.route.map{it.id})
    }

    @Test fun sameStartAndEndIsNotSaved(){
        daily()
        tap("09:00 - 11:00")
        rule.onNodeWithTag("note-time").performScrollTo().performClick()
        visible("设置时间")
        val wheel=rule.onNodeWithContentDescription("结束小时")
        wheel.assertIsDisplayed()
        for (desired in listOf("10","09")){
            // Start/end wheels expose the same labels. Restrict the tap to
            // the visible value within the end-hour column, even at 09:00.
            val bounds=wheel.fetchSemanticsNode().boundsInRoot
            val options=rule.onAllNodes(hasText(desired) and hasClickAction() and
                hasAnyAncestor(hasContentDescription("结束小时")))
            val index=options.fetchSemanticsNodes().mapIndexedNotNull { n, node ->
                n.takeIf { bounds.contains(node.boundsInRoot.center) && !node.boundsInRoot.isEmpty }
            }.single()
            options[index].assertIsDisplayed().performClick()
            rule.waitUntil(5000){
                rule.onAllNodes(hasContentDescription("结束小时") and
                    hasStateDescription(desired.toInt().toString())).fetchSemanticsNodes().isNotEmpty()
            }
        }
        visible("开始和结束时间相同，请调整")
        snap("time-error")
        androidx.test.espresso.Espresso.pressBack()
        rule.onNodeWithText("设置时间").assertDoesNotExist()
        rule.onNodeWithTag("note-time").assertIsDisplayed()
        check(runBlocking{vm.store.read(book.trip.id)}.route.first().durationMinutes==120)
    }

    @Test fun notePhotoRemovalKeepsTheOriginalAndRejectsMissingPreview(){
        val folder=java.io.File(ctx.filesDir,"attachments").apply{mkdirs()}
        val photo=java.io.File.createTempFile("along-photo-",".jpg",folder)
        val absent=java.io.File(folder,"unavailable-"+book.trip.id+".jpg")
        check(!absent.exists())
        try{
            ctx.assets.open("landmarks/Q1815891.jpg").use{input->photo.outputStream().use{input.copyTo(it)}}
            val links=listOf(photo,absent).map{
                androidx.core.content.FileProvider.getUriForFile(ctx,ctx.packageName+".files",it).toString()
            }
            val sight=book.route.first()
            runBlocking{vm.repo.saveItem(sight.copy(notePhotos=links.asPhotos()))}
            rule.waitUntil(10000){vm.book.value?.stop(sight.id)?.attachments()?.size==2}
            daily();tap("09:00 - 11:00")
            visible("添加图片 2/5")
            rule.onAllNodesWithContentDescription("移除照片").assertCountEquals(2)
            snap("photos")
            rule.onAllNodesWithContentDescription("移除照片").onLast().performClick()
            visible("添加图片 1/5")
            snap("remove-photo")
            icon("保存备注")
            rule.waitUntil(8000){vm.book.value?.stop(sight.id)?.attachments()?.size==1}
            check(photo.length()>0 && runBlocking{vm.store.read(book.trip.id)}.stop(sight.id)?.attachments()==links.take(1))
        }finally{photo.delete()}
    }

    @Test fun allTicketsAlreadyChecked(){
        val seats=book.route.filter {it.type==ItemType.TRANSIT}
        check(seats.isNotEmpty())
        runBlocking{seats.forEach{vm.repo.saveItem(it.copy(purchased=true))}}
        rule.waitUntil(9000){vm.book.value?.route?.filter{it.type==ItemType.TRANSIT}?.all{it.purchased==true}==true}
        show("票宿");tap("未核票")
        visible("没有待核对的车票")
        snap("no-ticket")
        tap("显示全部");visible("未核票")
    }

    @Test fun liveRemindersAndExtraTime(){
        show("跟走")
        scrollTo("最晚出发");snap("departure")
        scrollTo("复制目的地")
        scrollTo("多待 15 分").performClick()
        verify("变更预览");snap("extend")
        tap("确认调整");verify("跟走")
        rule.waitUntil(9000){vm.book.value?.route?.first()?.durationMinutes==135}
        tap("撤销")
        rule.waitUntil(9000){vm.book.value?.route?.first()?.durationMinutes==120}
        tap("晚点了");verify("改计划")
        snap("delay")
    }
}
