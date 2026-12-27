package com.example.tripexecutor.ui

/** Decide which consent sheet to present. The server and model still choose
 * the research, route and detail. Only the reviewed diff can authorize edits. */
private val consultation=Regex("""(?:仅(?:作|做)?(?:问|咨询|回答|解释|分析|总结|了解|讨论)|只(?:是)?(?:想|要)?(?:先)?(?:问|了解|知道|咨询|讨论|回答|解释|分析|总结|比较|核对一下)|不(?:用|需(?:要)?|必|要)(?:你|给我|帮我|为我|先|做|重|重新)*(?:规划|安排行程|排日程|排行程|生成攻略|做攻略|新建行程)|(?:别|不要|不)(?:给我|帮我)?(?:新建行程|做攻略|生成攻略|规划行程|排行程|排日程))""")
private val askOnly=Regex("就想(?:问|了解|知道|看看)|仅供咨询|先问一下|我想了解一下|只说说|仅解读|只解读|帮我看看.{0,40}(?:吗|合理|适合|会不会|行不行)")
internal fun String.consultationOnly()=consultation.containsMatchIn(this) || askOnly.containsMatchIn(this)

private val duration=Regex("""(?:[一二两三四五六七八九十百\d]{1,4}\s*(?:天|日|晚|夜|周)|半日|周末|小长假|黄金周|春节|国庆)""")
private val create=Regex("新(?:的)?(?:旅行|行程|路线)|从头规划|重新做一份|另(?:外)?(?:再)?(?:做|建|规划|设计|安排|排)|(?:另(?:外)?|再(?:做|来|排|规划)?)(?:一次|一趟|一份|一个)(?:新)?(?:出行|行程|旅行|路线|攻略)")
private val layout=Regex("做(?:一份|个|一套)?(?:攻略|行程|路线)|安排|旅行计划|帮我排|帮忙排|行程规划|规划|游玩顺序|出发.{0,70}返|特种兵|排满|自由行|自驾游|跟着走|玩得密|定制|帮我搞定|怎么(?:玩|游)|想去.{1,24}(?:喜欢|玩|拍照|走走|出发|帮我|住|吃|预算|交通|回来)")
private val merge=Regex("合并|整合|排成|整理成|汇总成|生成行程|提取.{0,8}(?:路线|动线|景点|行程|机位)|识别.{0,6}(?:攻略|路线|行程)|核对并安排|串起来")
private val command=Regex("帮(?:我|忙)|麻烦|请(?:你)?(?:把|将|改|换|做|排|安排|规划|给我)|(?:重新|重|再)(?:做|排|规划)|(?:做|给|出|来)(?:一)?(?:个|份|套|版).{0,12}(?:行程|方案|路线|攻略)")
private val change=Regex(
    "改(?!签|期费)|调(?:整|成|到|一下|换|后|前|早|晚|松|短)|松(?:一)?(?:点|些)|轻松|紧凑|密(?:一)?点|精简|多排|少排|"+
    "换(?!乘|车要|钱|汇|算|票|证|取)|顺延|推迟|往[前后]推|替换|加(?:一|个|上|入|两|多)|插(?:入|一)|安排|补上|挪|移(?:到|出)|延长|缩短|删|取消这|去掉|优化|重排|"+
    "早一?点|晚一?点|提前|再去|想加|不去|不要去|不想去|别去|跳过|先去|放在|少走|晚出|晚起|睡到|多留|多停|歇一|休息一|压缩|太赶了|晚了|迟到|赶不上了|慢一?点")
private val asks=Regex(
    "请问|想问|解释|介绍一下|先聊|是否|怎么(?!玩|游)|如何|为啥|为什么|是什么|有没有|有没|需不需要|要不要|值不值|可不可以|行不行|能不能|会不会|来不来得及|赶不赶得上|合不合适|"+
    "多少|多远|多久|多长|几(?:点|时|元|块|站|分钟|小时|天|号|路|月|公里)|哪[个家条座里边些天站儿]?(?!怕)|什么时候|什么(?:时间|地方|情况|天气|好|位置|区别|建议|可以|要|办法)|"+
    "有何|建议吗|合适吗|是否|能否|合理[吗么]|推荐吗|怎么样|怎样|怎么办|开门吗|需要预约吗|来得及吗|[吗嘛么][，。？?!！\\s]*$|是不是|好不好|靠不靠谱")
private val nounQuery=Regex("(?:营业时间|开放时间|改签(?:规则|政策|规定|手续|费)|换乘(?:方式|规定|手续)|调休安排|天气预报|票价|预约方式|开放吗|人多吗|门票价格|注意事项|行李规定|避坑建议|开闭馆时间|值得去吗)[？?。！!\\s]*$")
private val unsolicited=Regex("^(?:好(?:的|嘞)?|谢谢(?:你)?|感谢|多谢|辛苦(?:你)?了|你好|再见|明白了|知道了|收到|OK|嗯嗯?|行|没问题|不用了|算了|哈+|在吗)[，。！？?!.\\s]*$",RegexOption.IGNORE_CASE)
private val limitation=Regex("补充|再加|还有个要求|偏好|必须|预算|控制在|不超过|限制在|带.{0,6}(?:小孩|长辈|老人|娃|孩子|推车|家人)|早出|晚归|尽量|想拍|喜欢|不能|不想|不吃|别吃|不坐|怕辣|不辣|吃素|过敏|不走|无障碍|别动|别改|不要|想看|想吃|想住|想去|住在|改为|增加|还想|素食|忌口")
private val progress=Regex("^(?:请|帮我)?(?:看下|看看|查看|说说)?(?:现在|这次|这份)?(?:攻略|行程|任务|规划|计划)?(?:进度(?:到哪(?:里)?了|如何|怎么样)?|状态|怎么样了|好了吗|做好了吗|做完了吗|完成了吗|做(?:到|得)哪了|还要多久|暂停|停止|取消|恢复|继续)(?:一下|规划|任务|生成|行程)?[？?。！!\\s]*$")
internal fun String.progressMessage()=progress.matches(trim())

/** Credentials are rejected separately. Personal travel details need a new
 * one-off decision and must never ride a prior session grant. */
private val personal=Regex("""(?i)(?:\d[ .-]?){10}\d|[a-z0-9._%+-]{1,80}@[a-z0-9.-]{1,100}\.[a-z]{2,}|(?:身份证|护照|票号|订单号?|预订号?|取票码|确认码|手机号?|电话|微信号?|邮箱|门牌号|房间号|银行卡号|车牌号|PNR)\s*[：:=是为]?\s*[a-z0-9_-]{3,}|(?:联系地址|家庭住址|我家地址|我家住在|收货地址)(?:是|为|[:：=])?[\u4e00-\u9fa5\d]{3,}""")
internal fun String.personalTravelData()=personal.containsMatchIn(this)

private fun String.proposesChange()=change.containsMatchIn(this) || limitation.containsMatchIn(this) && command.containsMatchIn(this)
internal fun String.mergeRequest()=merge.containsMatchIn(this)
private fun String.punctuated()=endsWith("？") || endsWith("?")
private val compare=Regex("能不能|可以吗|可否|不写入")
private fun String.scenarioOnly()=punctuated() || compare.containsMatchIn(this) || cloudPreviewOnly()
private fun String.actionableChange()=proposesChange() &&
    (command.containsMatchIn(this) || contains(Regex("把|将|换成|改成|改为|改到|换到|挪到|如果|假设|假如|只看方案|给一版")))
internal fun String.informationRequest():Boolean{
    val q=trim()
    if(q.consultationOnly())return true
    if(unsolicited.matches(q) || q.progressMessage())return true
    if((merge.containsMatchIn(q) || layout.containsMatchIn(q) || q.proposesChange()) &&
        command.containsMatchIn(q) && !q.startsWith("请问"))return false
    if(q.actionableChange() && q.contains(Regex("能否|能不能|可不可以|可以吗|会怎样|如果|假设|假如")))return false
    if(asks.containsMatchIn(q) || nounQuery.containsMatchIn(q))return true
    return q.punctuated() && !layout.containsMatchIn(q) && !q.proposesChange() && !merge.containsMatchIn(q)
}

/** Free text may amend an active job only for an explicit travel constraint. */
internal fun String.maySupplement()=length in 1..4096 && isNotBlank() && !informationRequest() && !scenarioOnly() &&
    !create.containsMatchIn(this) &&
    !merge.containsMatchIn(this) && !personalTravelData() && !forbiddenCredential.containsMatchIn(this) &&
    !contains("://") && (change.containsMatchIn(this) || limitation.containsMatchIn(this))

internal fun cloudIntent(question:String,category:String,existing:Boolean,hasDraft:Boolean,
                         attachments:Boolean,focus:Boolean=false,fromNewTrip:Boolean=false):String? {
    val q=question.trim()
    if(category!="导入" && category!="对话" || q.isEmpty() && !attachments)return null
    if(q.informationRequest())return null
    if(create.containsMatchIn(q))return "plan"
    val evidence=attachments || category=="导入" || merge.containsMatchIn(q)
    if(existing || hasDraft){
        if(q.proposesChange()){
            if(q.scenarioOnly())return "preview"
            return "revise"
        }
        if(evidence)return "preview"
        if(focus || !layout.containsMatchIn(q))return null
        return if(q.scenarioOnly())"preview" else "revise"
    }
    if(evidence || fromNewTrip || layout.containsMatchIn(q) || duration.containsMatchIn(q))return "plan"
    if(q.length in 2..16 && !q.contains(Regex("[?？吗呢为啥么几哪谁]|谢谢|你好|建议|推荐|介绍|费用|价格|天气|门票|酒店|交通|行李|需要|知道")))return "plan"
    return null
}
