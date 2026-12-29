package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import java.time.LocalTime

/** The transmitted base is an allowlist. Row hashes stay in a separate
 * encrypted file and are used only to detect edits since submission. */
internal data class CloudBasis(val revision:String,val projected:JsonObject,val local:JsonObject)

/** The v1 travel service calls booked/scheduled segments TRANSPORT and
 * local transfers TRANSIT. Room, the existing editor and exported backups
 * use the opposite convention. Only the v1 wire changes, in either direction. */
internal fun ItemType.travelV1Type():ItemType=when(this){
    ItemType.TRANSIT->ItemType.TRANSPORT
    ItemType.TRANSPORT->ItemType.TRANSIT
    else->this
}

private val confirmedBooking=Regex("已(?:经)?(?:完成)?(?:预?[订定]|预约|付款|支付|下单|购[买票]|购|出[票单]|确认|选座|付定金)|(?:预订|预约|付款|支付|购票|出票|选座)成功|订单号|确认号|不可(?:取消|改签|退订)")
private val privateConfirmation=Regex("(?:^|[，。！\\n])\\s*(?:我(?:们)?|本人|车票|门票|机票)?(?:已(?:经)?(?:预?[订定]|预约|付款|买票|支付|购票|购买|出票|下单)|出票成功|预约成功)")
internal fun ItemEntity.cloudLocked()=protected() || actualCostMinor!=null ||
    type==ItemType.HOTEL || fixedLevel==FixedLevel.SOFT ||
    sourceVisit!=null || arrivedAt!=null || actualCompletedAt!=null ||
    sourceType?.substringBefore("｜")?.trim()=="手动落点" || editedSteps?.contains("手动编辑")==true ||
    stationSources()?.edited==true ||
    confirmedBooking.containsMatchIn(bookingNote.orEmpty()) || privateConfirmation.containsMatchIn(notes.orEmpty())

private val privateLabel=Regex("住址|我们家|我家|亲戚|工作室|住所|民宿|酒店|宾馆|旅馆|朋友家|身份证|房间|房号|电话|订单|公司|学校|医院|门牌|小区|[0-9]{7,}|[@＠]|[<>]|@@")
private fun String?.shareLabel():String?=this?.trim()?.takeIf{it.length in 1..100 && safeText(it) &&
    !privateLabel.containsMatchIn(it) && it.none{ch->ch.isISOControl()}}

private val stationName=Regex("""[\u3400-\u9fff·]{1,30}(?:火车站|高铁站|地铁站|汽车站|机场|客运港|码头|站)""")
private val stationExclusions=Regex("民宅|门口|地址|附近|路口|商场|便利店|车牌|接送|送站|接站|上车|下车|换乘|快递|驿站|服务站|加油站|充电站|私人|门诊|家庭|姓名")
private fun String?.stationLabel()=shareLabel()?.takeIf{
    stationName.matches(it) && !stationExclusions.containsMatchIn(it) && !it.personalTravelData()
}
private val cityName=Regex("""[\u3400-\u9fff·]{2,26}""")
private fun String?.townLabel()=shareLabel()?.takeIf(cityName::matches)?.removeSuffix("市")

/** Only names from the original verified terminal pair, never a public-
 * looking note, a manually adjusted map pin or an arbitrary ticket string. */
private fun JsonObjectBuilder.stationPair(receipt:DeparturePoint?,original:Map<DeparturePoint,String> = emptyMap()){
    if(receipt==null || receipt.arrivalLat==null || receipt.arrivalLon==null ||
        receipt.city.townLabel()==null || !receipt.valid())return
    val origin=receipt.name.stationLabel() ?: return
    val destination=receipt.dropoff.stationLabel() ?: return
    val town=(receipt.arrivalCity ?: original[receipt]).townLabel() ?: return
    put("boarding",origin);put("dropoff",destination);put("arrivalCity",town)
}

/** Earlier local receipts bound both pins but did not cache the arrival
 * city. Recover it from the exact encrypted receipt, never the day title,
 * a neighbouring stop or an online geocoder. Ambiguous matches stay out. */
internal suspend fun Book.originalArrivalCities(jobs:List<CloudJob>,client:CloudSync):Map<DeparturePoint,String>{
    val missing=route.mapNotNull{it.cloudBoardingPoint()}.filter{
        it.arrivalCity==null && it.arrivalLat!=null && it.arrivalLon!=null
    }.toSet()
    if(missing.isEmpty())return emptyMap()
    val matches=mutableMapOf<DeparturePoint,MutableSet<String>>()
    for(job in jobs){
        if(job.resourceTrip!=trip.id || !job.approved || job.legacy || job.sensitive)continue
        val draft=try{client.read(job).draft}
            catch(e:CancellationException){throw e}
            catch(_:Exception){null} ?: continue
        for(day in draft.days)for(item in day.items){
            val departure=item.departurePoint ?: continue
            val key=departure.copy(arrivalCity=null)
            val city=departure.arrivalCity.townLabel() ?: continue
            if(key in missing)matches.getOrPut(key){mutableSetOf()}.add(city)
        }
    }
    return matches.mapNotNull{(pin,names)->names.singleOrNull()?.let{pin to it}}.toMap()
}

/** Day headings can name the overnight city while the first flight still
 * leaves from another one. Require an explicit, plausible city for new or
 * moved stops. Do not infer a city from a neighbouring stop or clock alone. */
internal fun Book.validRevisionCity(day:DayEntity,city:String?,start:String?,basis:Map<String,JsonObject>):Boolean {
    val active=on(day.id).filter{it.status!=ItemStatus.SKIPPED}
    val crossings=active.mapNotNull{row->
        val pair=row.cloudBoardingPoint() ?: return@mapNotNull null
        val from=pair.city.townLabel() ?: return@mapNotNull null
        val to=(pair.arrivalCity ?: basis[row.id]?.cloudString("arrivalCity")).townLabel() ?: return@mapNotNull null
        if(from==to)null else Triple(row,from,to)
    }
    val towns=(active.mapNotNull{it.city.townLabel()}+listOfNotNull(day.primaryCity.townLabel())+
        crossings.flatMap{listOf(it.second,it.third)}).toSet()
    if(towns.size<2)return true
    val declared=city.townLabel() ?: return false
    if(declared !in towns)return false
    if(crossings.isEmpty())return true
    fun clock(value:String?)=value?.let{runCatching{LocalTime.parse(it).toSecondOfDay()/60}.getOrNull()}
    val minute=clock(start) ?: return false
    var expected:String?=null
    for((row,from,to) in crossings){
        val leave=clock(row.startLocalTime) ?: return false
        if(minute<leave){
            if(expected!=null && expected!=from)return false
            return declared==from
        }
        if(row.arrivalTimezoneId!=null && row.arrivalTimezoneId!=(row.timezoneId ?: day.timezoneId ?: trip.defaultTimezoneId))
            return false
        val duration=row.durationMinutes ?: return false
        if((row.dateShift ?: 0)!=0 || minute<leave+duration)return false
        expected=to
    }
    return declared==expected
}

private val keepReturn=Regex("(?:返程|回程|回家的车|回去的车|最后一班|车票|车次|班次|航班)(?:都|也)?(?:别动|不动|不要动|保留|别改|不改|不要改)|(?:保留|别动|别改|不要动|不调整|不改).{0,7}(?:返程|回程|航班|车票|车次|班次)")
private fun String.withoutProtectedReturn()=replace(keepReturn,"保留返程")
internal fun String.cloudPreviewOnly()=withoutProtectedReturn().previewOnly()

private val keepTransfers=Regex("(?:交通|接驳|转场)(?:都|也)?(?:别动|不动|不要动|保留|别改|不改|不要改)|(?:保留|别动|别改|不要动|不调整|不改).{0,7}(?:交通|接驳|转场)")
private val returnMarker=Regex("返程|回程|回家|离境|返航|返家|返抵|归程|返站")
private fun Book.keepJourney(row:ItemEntity,question:String):Boolean {
    if(row.type !in setOf(ItemType.TRANSIT,ItemType.TRANSPORT))return false
    if(keepTransfers.containsMatchIn(question))return true
    if(!keepReturn.containsMatchIn(question))return false
    // Early 6.x imports sometimes marked a scheduled ticket as a transfer.
    // Keep those plus the final leg, without freezing every metro ride.
    return row.type==ItemType.TRANSIT || !row.service.isNullOrBlank() ||
        row.subtype in setOf("rail","flight","ferry") || returnMarker.containsMatchIn(row.title) ||
        route.lastOrNull{it.status!=ItemStatus.SKIPPED}?.id==row.id
}

internal fun Book.cloudBasis(dayOnly:String?,target:String?,question:String="",
                            arrivals:Map<DeparturePoint,String> = emptyMap()):CloudBasis {
    val revision=versionTag()
    val projected=buildJsonObject {
        put("tripName","当前行程")
        val scoped=target?.let{stop(it)?.dayId} ?: dayOnly
        day(scoped)?.dayIndex?.let{put("editDay",it)}
        trip.startDate?.let{put("startDate",it)}
        trip.defaultTimezoneId?.let{put("timezone",it)}
        put("currency",trip.baseCurrency)
        put("days",buildJsonArray {
            days.sortedBy{it.dayIndex}.forEach{day->
                add(buildJsonObject{
                    put("dayIndex",day.dayIndex)
                    day.date?.let{put("date",it)}
                    day.primaryCity.shareLabel()?.let{put("city",it)}
                    day.timezoneId?.let{put("timezoneId",it)}
                    put("items",buildJsonArray{
                        on(day.id).filter{it.status!=ItemStatus.SKIPPED}.forEachIndexed{index,row->
                            val masked=row.type in setOf(ItemType.HOTEL,ItemType.NOTE) ||
                                row.sourceVisit!=null || row.sourceType?.substringBefore('｜')=="手动落点"
                            val name=row.title.shareLabel().takeUnless{masked}
                            val locked=row.cloudLocked() || target!=null && row.id!=target ||
                                keepJourney(row,question) ||
                                dayOnly!=null && row.dayId!=dayOnly
                            add(buildJsonObject{
                                put("id",row.id);put("type",row.type.travelV1Type().name)
                                put("title",name ?: "私人安排 "+(index+1))
                                put("locked",locked)
                                row.startLocalTime?.let{put("startTime",it)}
                                row.durationMinutes?.let{put("durationMinutes",it)}
                                row.city.shareLabel()?.let{put("city",it)}
                                if(name!=null)stationPair(row.cloudBoardingPoint(),arrivals)
                                row.timezoneId?.let{put("timezoneId",it)}
                                row.arrivalTimezoneId?.let{put("arrivalTimezoneId",it)}
                                row.gate?.let{put("gate",it)}
                                row.approach?.let{put("approach",it)}
                                row.dateShift?.let{put("dateShift",it)}
                                row.lastEntry?.let{put("lastEntry",it)}
                                row.closingTime?.let{put("closingTime",it)}
                            })
                        }
                    })
                })
            }
        })
    }
    val local=buildJsonObject {
        put("revision",revision)
        put("projected",projected)
        put("times",buildJsonObject {
            days.forEach{d->put(d.dayIndex.toString(),dayToken(d))}
        })
        put("rows",buildJsonObject{
            items.forEach{row->put(row.id,row.row().planDigest())}
        })
    }
    return CloudBasis(revision,projected,local)
}

private fun Book.dayToken(d:DayEntity)=listOf(d.id,d.date,d.timezoneId,d.primaryCity,
    trip.startDate,trip.defaultTimezoneId).joinToString("\n").encodeToByteArray().fingerprint()

/** A previous unsaved draft can be revised without reading a notebook,
 * media library, evidence URLs or a single saved trip. */
internal fun StructuredItinerary.cloudOutline():JsonObject = buildJsonObject {
    put("tripName",tripName.shareLabel() ?: "待确认的行程")
    put("currency",currency);put("timezone",timezone)
    startDate?.let{put("startDate",it)}
    put("days",buildJsonArray {
        days.forEach{day->
            add(buildJsonObject{
                put("dayIndex",day.dayIndex)
                day.city.shareLabel()?.let{put("city",it)}
                day.date?.let{put("date",it)}
                day.timezoneId?.let{put("timezoneId",it)}
                put("items",buildJsonArray{
                    day.items.forEachIndexed{index,row->
                        add(buildJsonObject{
                            put("id","d"+day.dayIndex+"s"+(index+1))
                            put("title",row.title.shareLabel() ?: "私人安排 "+(index+1))
                            put("type",row.type.travelV1Type().name);put("locked",row.locked || row.type==ItemType.HOTEL)
                            row.startTime?.let{put("startTime",it)}
                            row.durationMinutes?.let{put("durationMinutes",it)}
                            row.city.shareLabel()?.let{put("city",it)}
                            if(row.title.shareLabel()!=null)stationPair(row.departurePoint?.takeIf{
                                it.matches(row.type,row.title,row.city ?: day.city,row.boarding,row.dropoff,
                                    row.atlasPoint?.latitude,row.atlasPoint?.longitude)
                            })
                            row.timezoneId?.let{put("timezoneId",it)}
                        })
                    }
                })
            })
        }
    })
}

internal data class CloudRevision(
    val changes:List<Delta>,val notes:List<String>,val automatic:Boolean,val readOnly:Boolean
)

/** The revision response describes the model's proposal. The review must
 * describe only the operations the local transaction would actually apply.
 * Never forward this UI-only summary (it can contain private station names). */
internal fun Book.reviewGroups(changes:List<Delta>):List<Pair<String,String>> {
    val groups=linkedMapOf<String,MutableList<String>>()
    for(delta in changes){
        if(delta.kind!="stop")continue
        val old=stop(delta.id)
        val next=delta.after
        val title=old?.title ?: next?.str("title") ?: continue
        val name=title.trim().replace('\n',' ').take(42)
        val kind=when{
            next==null->"删除"
            delta.movesToPool()->"移到待安排"
            old==null->"新增"
            next.str("status")==ItemStatus.SKIPPED.name && old.status!=ItemStatus.SKIPPED->"跳过"
            old.dayId!=next.str("dayId")->"换日期"
            old.startLocalTime!=next.str("startLocalTime") ||
                old.durationMinutes!=next.str("durationMinutes")?.toIntOrNull()->"调整时段"
            delta.clearsLeg()->"重核接驳"
            old.sortOrder.toString()!=next.str("sortOrder")->"调整顺序"
            else->"调整"
        }
        groups.getOrPut(kind){mutableListOf()}.add(name)
    }
    return groups.map{(kind,names)->
        val unique=names.distinct()
        val details=unique.take(3).joinToString("、")+
            if(unique.size>3)"等 "+names.size+" 站" else if(names.size!=unique.size)"（共 "+names.size+" 站）" else ""
        kind to details
    }
}

// Old receipts only have the service's exact change label. A free-form
// suggestion, duplicate name or implicit omission never means "move".
private val oldPoolLabel=Regex("""第([1-9]\d{0,2})天移出(.+)""")
private fun CloudResult.poolCandidates(days:List<JsonObject>):Set<String> = movedToPool ?: changes.mapNotNull{label->
    val (number,title)=oldPoolLabel.matchEntire(label.trim())?.destructured ?: return@mapNotNull null
    days.singleOrNull{it.cloudString("dayIndex")==number}?.cloudList("items")
        ?.filterIsInstance<JsonObject>()?.singleOrNull{it.cloudString("title")==title}?.cloudString("id")
}.toSet()

private val explicitChange=Regex("请.{0,12}(改|调|换|延|挪|加|优化|缩短)|帮我|改成|改到|调整|顺延|推迟|延长|缩短|提前|往后|往前|移到|挪到|晚点出发|晚出发|晚到|早出发|轻松点|轻松一点|慢一点|放松点|迟到")
private val uncertainChange=Regex("建议|能不能|会不会|可否|是否|考虑|也许|应该|大概|可能|要不要|能调|合适|试试|不确定|可行吗|担心|[?？]")

/** Translate only stable IDs into local operations. Omission is never a
 * deletion. The server cannot express an arrival, purchase, payment, user
 * photo, permission grant or an arbitrary field update through this code. */
internal fun CloudJob.revision(book:Book,local:JsonObject,result:CloudResult):CloudRevision {
    require(book.trip.id==trip && baseVersion!=null && local.cloudString("revision")==baseVersion)
    val projected=local.getValue("projected").jsonObject
    val basis=projected.cloudRows().associateBy{requireNotNull(it.cloudString("id"))}
    val baseDays=projected.cloudList("days").filterIsInstance<JsonObject>()
    val verifiedDays=mutableSetOf<Int>()
    val hash=local.getValue("rows").jsonObject
    val times=local.getValue("times").jsonObject
    val latest=book.versionTag()
    val original=latest==baseVersion
    val draft=requireNotNull(result.draft)
    val locked=mutableSetOf<String>()
    val notes=linkedSetOf<String>()
    val operations=mutableListOf<Op>()
    val seen=mutableSetOf<String>()
    val allocated=result.plan.cloudRows().mapNotNull{it.cloudString("id")?.ifBlank{null}}
    if(allocated.distinct().size!=allocated.size)
        return CloudRevision(emptyList(),listOf("成稿的站点编号重复，已保留原行程。"),false,true)
    val range=when {
        target!=null ->setOf(target)
        dayOnly ->setOfNotNull(focusDay)+book.on(focusDay).map{it.id}
        else ->null
    }
    if(!original)notes.add("提交后行程有变，只可合并尚未修改的站点。")
    val q=(listOf(question)+supplements).joinToString("\n")
    draft.days.forEachIndexed dayLoop@{di,day->
        val d=book.days.singleOrNull{it.dayIndex==day.dayIndex}
        if(d==null || times.cloudString(day.dayIndex.toString())!=book.dayToken(d) ||
            day.date!=null && d.date!=null && day.date!=d.date){
            notes.add("第"+day.dayIndex+"天的日期或时区有变化，已保留本机安排。")
            return@dayLoop
        }
        verifiedDays.add(day.dayIndex)
        val source=result.plan.cloudList("days")[di].jsonObject.cloudList("items")
        day.items.forEachIndexed rowLoop@{i,proposed->
            val id=source[i].jsonObject.cloudString("id")
            val old=book.stop(id)
            val sent=basis[id]
            if(sent==null) {
                if(!original || target!=null || dayOnly && d.id!=focusDay || proposed.locked ||
                    proposed.type in setOf(ItemType.HOTEL,ItemType.TRANSIT,ItemType.TRANSPORT) ||
                    proposed.alternative || proposed.startTime==null || proposed.title.startsWith("私人安排") ||
                    book.on(d.id).any{it.title==proposed.title} || id in hash.keys){
                    notes.add("新增或无法匹配的站点只保留在建议中，请按需查看。")
                    return@rowLoop
                }
                if(!book.validRevisionCity(d,source[i].jsonObject.cloudString("city"),proposed.startTime,basis)){
                    notes.add("跨城时段有地点未能核对所在城市，已留在建议中。")
                    return@rowLoop
                }
                val fields=buildMap {
                    put("title",proposed.title)
                    put("dayId",d.id);put("type",proposed.type.name)
                    put("startLocalTime",proposed.startTime)
                    proposed.durationMinutes?.let{put("durationMinutes",it.toString())}
                    proposed.city?.let{put("city",it)}
                    proposed.notes?.let{put("notes",it)}
                }
                operations.add(Op("stop",set=fields))
                return@rowLoop
            }
            if(id==null || old==null || hash.cloudString(id)!=old.row().planDigest()){
                notes.add("本机手动修改或移除的站点保持原样。")
                return@rowLoop
            }
            seen.add(id)
            val rescheduled=proposed.startTime!=null && proposed.startTime!=old.startLocalTime ||
                proposed.durationMinutes!=null && proposed.durationMinutes!=old.durationMinutes
            val moved=old.dayId!=d.id
            if(old.cloudLocked() || book.keepJourney(old,q) || sent.cloudBool("locked")!=false || range!=null && id !in range){
                if(rescheduled || moved)locked.add(old.title)
                return@rowLoop
            }
            if(proposed.title!=sent.cloudString("title") || proposed.type!=old.type ||
                (proposed.dateShift ?: 0)!=(old.dateShift ?: 0) || proposed.alternative ||
                proposed.timezoneId!=null && proposed.timezoneId!=(old.timezoneId ?: d.timezoneId ?: book.trip.defaultTimezoneId)){
                notes.add("地点替换、跨时区或备选安排请单独确认，原站点及照片已保留。")
                return@rowLoop
            }
            val fields=buildMap {
                if(moved){
                    if(dayOnly || target!=null || old.type in setOf(ItemType.TRANSIT,ItemType.TRANSPORT)){
                        notes.add("跨天或跨范围移动需先核对原来的交通与预约。")
                        return@rowLoop
                    }
                    if(!book.validRevisionCity(d,old.city,proposed.startTime ?: old.startLocalTime,basis)){
                        notes.add("跨天后无法核对所在城市，已保留原安排。")
                        return@rowLoop
                    }
                    put("dayId",d.id)
                }
                proposed.startTime?.takeIf{it!=old.startLocalTime}?.let{put("startLocalTime",it)}
                proposed.durationMinutes?.takeIf{it!=old.durationMinutes}?.let{put("durationMinutes",it.toString())}
            }
            if(fields.isNotEmpty())operations.add(Op("stop",id,fields))
        }
    }
    val poolIds=mutableSetOf<String>()
    for(id in result.poolCandidates(baseDays)){
        val sent=basis[id] ?: continue
        val old=book.stop(id) ?: continue
        val day=book.day(old.dayId)?.dayIndex ?: continue
        val source=baseDays.singleOrNull{it.cloudString("dayIndex")==day.toString()}
        if(!original || status!="completed" || resultVersion!=version || legacy || target!=null ||
            day !in verifiedDays || source==null || sent !in source.cloudList("items") ||
            id in allocated || range!=null && id !in range || sent.cloudBool("locked")!=false ||
            hash.cloudString(id)!=old.row().planDigest() || sent.cloudString("title")!=old.title ||
            old.status!=ItemStatus.PLANNED || old.cloudLocked() || book.keepJourney(old,q) ||
            old.type !in setOf(ItemType.FOOD,ItemType.SIGHTSEEING,ItemType.ACTIVITY,ItemType.SHOPPING,ItemType.FREE_TIME,ItemType.BUFFER) ||
            draft.days.any{it.dayIndex==day && it.items.any{row->row.title==old.title}}){
            notes.add("有站点仍在使用、受保护或本机已变动，已保留原安排。")
            continue
        }
        poolIds.add(id)
        seen.add(id)
        operations.add(Op("stop",id,mapOf("dayId" to "","startLocalTime" to "")))
    }
    if(locked.isNotEmpty())notes.add("已保留受保护的安排，包括"+locked.take(4).joinToString("、")+"。")
    if(basis.keys.any{it !in seen && basis[it]?.cloudBool("locked")!=true})
        notes.add("建议中未提及的站点仍保留在行程中。")
    val preview=intent=="preview" || q.cloudPreviewOnly()
    if(operations.isEmpty())return CloudRevision(emptyList(),notes.toList(),false,preview)
    val deltas=runCatching{book.propose(operations,true,q,range,explicitPoolMoves=poolIds).also{book.requirePlannerSafe(it)}}.getOrElse{
        notes.add(it.message?.cloudMessage(200)?.takeIf{msg->msg.any{c->c.code>255}} ?: "调整影响原有安排，未能合并。")
        return CloudRevision(emptyList(),notes.toList(),false,preview)
    }
    val changedRows=deltas.mapNotNull{book.stop(it.id)}
    if(changedRows.any{it.cloudLocked() || book.keepJourney(it,q) || basis[it.id]?.cloudBool("locked")==true ||
            hash.cloudString(it.id)!=it.row().planDigest()}){
        notes.add("连带接驳会改变锁定项或手改项，未合并这组修改。")
        return CloudRevision(emptyList(),notes.toList(),false,true)
    }
    val issues=book.withChanges(deltas).issues()-book.issues().toSet()
    notes.addAll(issues.take(6))
    val explicit=explicitChange.containsMatchIn(q) && !uncertainChange.containsMatchIn(q)
    val automatic=poolIds.isEmpty() && original && notes.isEmpty() && intent=="revise" && !preview && explicit &&
        changedRows.none{it.type==ItemType.TRANSIT} &&
        !sensitive && status=="completed" && resultVersion==version &&
        Exchange(q.withoutProtectedReturn(),target,patch=operations,base=baseVersion,focusDay=focusDay,applyRequested=true)
            .reversibleChanges(book,range)!=null
    return CloudRevision(deltas,notes.toList(),automatic,preview || issues.isNotEmpty())
}

