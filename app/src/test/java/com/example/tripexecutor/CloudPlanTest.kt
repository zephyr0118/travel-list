package com.example.tripexecutor.ui

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CloudPlanTest {
    @Test fun cloudBodyNeverRequiresPhoneTools(){
        val body=Json.parseToJsonElement(cloudRequest("南京","2026-12-27",true,"gpt-6.3-astra")).jsonObject.getValue("body").jsonObject
        assertEquals("web_search",body.getValue("tools").jsonArray.single().jsonObject.getValue("type").jsonPrimitive.content)
        assertFalse(Json.parseToJsonElement(cloudRequest("南京","2026-12-27",false,"gpt-6.2-sol")).jsonObject.getValue("body").jsonObject.containsKey("tools"))
    }
    @Test fun importRecoveredTrip(){
        val payload="""{"tripName":"南京一日游｜南博寻宝·老门东漫步·夜游秦淮","startDate":null,"timezone":"Asia/Shanghai","currency":"CNY","preferences":"全程只安排三站：南京博物院、老门东、夫子庙秦淮风光带。以历史文化、南京美食和秦淮夜景为主，节奏适中，后两站步行衔接，尽量不折返。建议周二至周日出行。已访问南京博物院官网，但官网动态页面未返回可读取正文，开放及预约信息根据南京博物院公告转载和南京本地宝交叉核对，出发前请以官方微信小程序为准。南博基本陈列免费，建议提前7天于18:00预约上午场，携带预约证件原件。若仅约到下午场，可将老门东调整至上午，下午参观南博，晚上游夫子庙。大件行李建议提前寄存在酒店或车站。预计人均花费100至180元，不含住宿、往返大交通及自选游船。","days":[{"dayIndex":1,"city":"南京","items":[{"title":"南京地铁2号线明故宫站","type":"TRANSIT","startTime":"08:30","durationMinutes":30,"notes":"从明故宫站1号口出站，沿中山东路向东步行约10分钟到南京博物院，预留安检及排队时间。"},{"title":"南京博物院","type":"SIGHTSEEING","startTime":"09:00","durationMinutes":210,"notes":"第一站。地址：玄武区中山东路321号。常规开放时间09:00至17:00，16:00停止检票，周一通常闭馆，节假日另看公告。建议按历史馆、特展馆、艺术馆、民国馆的顺序参观，重点关注金缕玉衣、错银铜牛灯、明清瓷器及民国街景，具体展品以当天陈列为准。基本陈列免费，部分特展另收费。预约渠道为南京博物院官方微信小程序。信息参考南京博物院公告转载及南京本地宝。"},{"title":"南京地铁2号线及3号线","type":"TRANSPORT","startTime":"12:30","durationMinutes":50,"notes":"步行返回明故宫站，乘2号线至大行宫站，换乘3号线至武定门站，再步行前往老门东。预计全程40至50分钟，含换乘及步行缓冲。"},{"title":"老门东历史文化街区","type":"SIGHTSEEING","startTime":"13:20","durationMinutes":190,"notes":"第二站。先安排约60分钟午餐，推荐鸭血粉丝汤、牛肉锅贴、梅花糕和糖芋苗，人均约40至70元。随后从老门东牌坊进入，沿三条营、箍桶巷一带慢慢游览，欣赏白墙黛瓦、青石巷和传统民居，途中可找茶馆休息。街区通常免费开放，具体商户营业时间待当天确认。"},{"title":"箍桶巷至夫子庙步行路线","type":"TRANSIT","startTime":"16:30","durationMinutes":25,"notes":"从老门东牌坊向北步行，经箍桶巷一带前往夫子庙核心景区，预计15至25分钟，不必再乘地铁。"},{"title":"夫子庙秦淮风光带","type":"SIGHTSEEING","startTime":"16:55","durationMinutes":185,"notes":"第三站。建议依次游览文德桥、天下文枢牌坊、泮池、大照壁及秦淮河沿岸。先欣赏傍晚街景，18:00左右安排晚餐，可尝盐水鸭、鸭油酥烧饼和秦淮小吃，人均约50至80元。天黑后返回文德桥附近欣赏灯影与河面倒影。公共街区通常免费，大成殿、游船等项目另收费；如想坐船，可在景区官方售票处查询当天票价、余票及末班时间，未提前核实，不作为必选项目。"},{"title":"南京地铁夫子庙站","type":"TRANSIT","startTime":"20:00","durationMinutes":20,"notes":"步行前往夫子庙地铁站，结束一日游。可乘3号线返回南京南站或南京站。若当天乘高铁离开，建议至少提前90分钟结束游览，并另行预留取行李时间；地铁末班时间以南京地铁当日公告为准。"}]}]}"""
        val result=buildJsonObject{
            put("output",buildJsonArray{
                add(buildJsonObject{put("type","web_search_call")})
                add(buildJsonObject{
                    put("type","message")
                    put("content",buildJsonArray{
                        add(buildJsonObject{put("type","output_text"); put("text",payload)})
                    })
                })
            })
        }
        val text=cloudText(result)
        assertEquals(payload,text)
        val draft=cloudDraft(text)
        assertEquals(7,draft.days.single().items.size)
        assertEquals("南京博物院",draft.days.single().items[1].title)
        assertTrue(runCatching{cloudDraft(text.replace("09:00","08:45"))}.isFailure)
    }
}