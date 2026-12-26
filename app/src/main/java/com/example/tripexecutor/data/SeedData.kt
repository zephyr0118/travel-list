package com.example.tripexecutor.data

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

object SeedData {
    suspend fun populate(dao: AppDao) {
        createHenanDemo(dao)
    }

    private suspend fun createHenanDemo(dao: AppDao) {
        val now = Instant.now().toString(); val tripId = UUID.randomUUID().toString(); val start = LocalDate.now().plusDays(7)
        dao.upsertTrip(TripEntity(tripId, "河南四日特种兵", TripStatus.UPCOMING, start.toString(), start.plusDays(3).toString(),
            "Asia/Shanghai", "CNY", cities = "郑州 → 开封 → 登封 → 洛阳", createdAt = now, updatedAt = now))
        val days = listOf(
            "郑州 · 城市热身" to listOf(
                DemoItem("郑州东站", ItemType.TRANSIT, "08:30", 30, 34.7587, 113.7220, "郑州东站", "郑州", Priority.MUST_GO),
                DemoItem("河南博物院", ItemType.SIGHTSEEING, "09:30", 120, 34.7634, 113.6763, "河南博物院", "郑州", Priority.MUST_GO),
                DemoItem("二七纪念塔", ItemType.SIGHTSEEING, "13:30", 60, 34.7553, 113.6654, "二七纪念塔", "郑州", Priority.PREFER),
                DemoItem("德化街夜市", ItemType.FOOD, "18:00", 90, 34.7487, 113.6634, "德化街", "郑州", Priority.MUST_GO),
            ),
            "开封 · 古都夜游" to listOf(
                DemoItem("开封府", ItemType.SIGHTSEEING, "08:30", 100, 34.7570, 114.3562, "开封府", "开封", Priority.MUST_GO),
                DemoItem("清明上河园", ItemType.SIGHTSEEING, "11:00", 180, 34.8133, 114.3504, "清明上河园", "开封", Priority.MUST_GO),
                DemoItem("鼓楼夜市", ItemType.FOOD, "18:30", 120, 34.7914, 114.3480, "开封鼓楼夜市", "开封", Priority.MUST_GO),
            ),
            "登封 · 少林问山" to listOf(
                DemoItem("少林寺", ItemType.SIGHTSEEING, "08:00", 180, 34.5088, 112.9368, "少林寺", "登封", Priority.MUST_GO),
                DemoItem("嵩山风景区", ItemType.SIGHTSEEING, "12:00", 180, 34.4975, 113.0290, "嵩山风景区", "登封", Priority.MUST_GO),
                DemoItem("嵩阳书院", ItemType.SIGHTSEEING, "16:30", 90, 34.4681, 113.0513, "嵩阳书院", "登封", Priority.PREFER),
            ),
            "洛阳 · 龙门收官" to listOf(
                DemoItem("龙门石窟", ItemType.SIGHTSEEING, "07:30", 210, 34.5478, 112.4710, "龙门石窟", "洛阳", Priority.MUST_GO),
                DemoItem("洛阳博物馆", ItemType.SIGHTSEEING, "13:30", 120, 34.6355, 112.4105, "洛阳博物馆", "洛阳", Priority.MUST_GO),
                DemoItem("洛邑古城", ItemType.SIGHTSEEING, "18:00", 120, 34.6784, 112.4810, "洛邑古城", "洛阳", Priority.PREFER),
            ),
        )
        days.forEachIndexed { index, (label, entries) ->
            val dayId = UUID.randomUUID().toString(); val city = label.substringBefore(" · ")
            dao.upsertDay(DayEntity(dayId, tripId, index + 1, start.plusDays(index.toLong()).toString(), title = label.substringAfter(" · "), primaryCity = city,
                timezoneId = "Asia/Shanghai", sortOrder = (index + 1) * 1000))
            entries.forEachIndexed { itemIndex, item ->
                dao.upsertItem(ItemEntity(UUID.randomUUID().toString(), tripId, dayId, PoolState.SCHEDULED, item.type, item.title,
                    city = item.city, address = item.address, latitude = item.lat, longitude = item.lng, startLocalTime = item.time,
                    durationMinutes = item.duration, fixedLevel = if (item.priority == Priority.MUST_GO) FixedLevel.SOFT else FixedLevel.FLEXIBLE,
                    priority = item.priority, sortOrder = (itemIndex + 1) * 1000, notes = "河南四日示例路线 · 出发前复核开放时间与客流", createdAt = now, updatedAt = now))
            }
        }
        dao.upsertChecklist(ChecklistEntity(UUID.randomUUID().toString(), tripId, text = "身份证、充电宝、舒适步行鞋", sortOrder = 1000))
        dao.upsertChecklist(ChecklistEntity(UUID.randomUUID().toString(), tripId, text = "提前查看高铁与景区预约", sortOrder = 2000))
        listOf("河南博物院" to Triple("郑州", 34.7634, 113.6763), "清明上河园" to Triple("开封", 34.8133, 114.3504), "少林寺" to Triple("登封", 34.5088, 112.9368), "龙门石窟" to Triple("洛阳", 34.5478, 112.4710)).forEach { (name, info) ->
            val (city, lat, lng) = info
            dao.upsertPlace(PlaceEntity(UUID.randomUUID().toString(), name, countryCode = "CN", city = city, address = name,
                latitude = lat, longitude = lng, tags = "河南,特种兵", sourceType = "示例路线", notes = "出发前复核预约与开放时间", suggestedDurationMinutes = 120, createdAt = now, updatedAt = now))
        }
    }
}

private data class DemoItem(val title: String, val type: ItemType, val time: String, val duration: Int, val lat: Double, val lng: Double, val address: String, val city: String, val priority: Priority)
