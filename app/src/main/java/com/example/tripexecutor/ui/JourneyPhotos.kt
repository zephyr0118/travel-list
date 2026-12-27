package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*

/** Only exact public attraction names. These captions describe a particular
 * feature inside the site, never a pin or a verified navigation entrance. */
internal fun ItemEntity.handbookSite(hint: String?): String? {
    if (type != ItemType.SIGHTSEEING && type != ItemType.ACTIVITY) return null
    if (latitude != null || longitude != null || unconfirmedCloudPlace() ||
        sourceType?.substringBefore("｜")?.trim() == "手动落点") return null
    val town = (city?.takeIf(String::isNotBlank) ?: hint)?.trim()?.removeSuffix("市")
    if (town != "北京") return null
    if (!address.isNullOrBlank() && !address.trim().startsWith("北京") && address.trim() != title.trim()) return null
    return title.trim().removePrefix("北京")
}

internal data class HandbookImage(
    val subject: String, val file: String, val caption: String, val title: String, val author: String,
    val license: String, val terms: String, val source: String, val width: Int, val height: Int, val digest: String,
) {
    val photo = Photo("asset://journey70/$file.jpg",
        "$caption · © $author · $license · Wikimedia Commons · $title · 原始缩略图，显示时缩放或裁切，沿用原许可",
        true, source, terms, width, height)
}

internal fun ItemEntity.handbookPhotos(hint: String?): List<Photo> {
    val subject = handbookSite(hint) ?: return emptyList()
    return handbookGallery[subject].orEmpty()
}

private val handbookGallery by lazy {
    val photos = handbookImages.groupBy({ it.subject }, { it.photo })
    buildMap {
        putAll(photos)
        photos["故宫博物院"]?.let { put("故宫", it) }
        photos["天坛公园"]?.let { put("天坛", it) }
    }
}

// Byte-for-byte Wikimedia Commons thumbnails, their attribution and the
// digest of the exact thumbnail distributed with this build.
internal val handbookImages = listOf<HandbookImage>(
    HandbookImage("故宫博物院", "M155869845", "太和殿",
        "Hall of Supreme Harmony (20241127120000).jpg", "N509FZ", "CC BY-SA 4.0",
        "https://creativecommons.org/licenses/by-sa/4.0/",
        "https://commons.wikimedia.org/wiki/File:Hall_of_Supreme_Harmony_(20241127120000).jpg",
        960, 640, "e62855257ce03aeedae4f116054db39871e0283d4fc2203433c98cc6a7226a2c"),
    HandbookImage("故宫博物院", "M978574", "神武门",
        "Forbidden City Beijing Shenwumen Gate.JPG", "user:kallgan", "CC BY-SA 3.0",
        "https://creativecommons.org/licenses/by-sa/3.0/",
        "https://commons.wikimedia.org/wiki/File:Forbidden_City_Beijing_Shenwumen_Gate.JPG",
        960, 720, "e0a063cbc97956ce10111013c90d788ebfafcd863569a063caa703306279a93e"),
    HandbookImage("天坛公园", "M163209963", "祈年殿",
        "Temple of Heaven 20160323 01.jpg", "Shujianyang", "CC BY-SA 4.0",
        "https://creativecommons.org/licenses/by-sa/4.0/",
        "https://commons.wikimedia.org/wiki/File:Temple_of_Heaven_20160323_01.jpg",
        960, 639, "323f52fc3bd1c422ccb67464aee60dbb865c68f7bf5aa1f1333dc8d224b57374"),
    HandbookImage("景山公园", "M112352920", "从西南望景山",
        "Jingshan from the southwest (20211107141052).jpg", "N509FZ", "CC BY-SA 4.0",
        "https://creativecommons.org/licenses/by-sa/4.0/",
        "https://commons.wikimedia.org/wiki/File:Jingshan_from_the_southwest_(20211107141052).jpg",
        960, 640, "04e3ee59f87ed1b7328a30f19a6aaac635e9e45340828520950addaa1b52a05c"),
    HandbookImage("景山公园", "M136100886", "景山公园",
        "Jingshan Park 1.jpg", "EditQ", "CC BY-SA 4.0",
        "https://creativecommons.org/licenses/by-sa/4.0/",
        "https://commons.wikimedia.org/wiki/File:Jingshan_Park_1.jpg",
        960, 720, "f9c80fb76efa583d9b4f20c9dd1a8bfa616b294c79716814f3e3967f1b2b59a3"),
    HandbookImage("什刹海", "M123735269", "什刹海日落",
        "日落下的什刹海 02.jpg", "Liuxingy", "CC BY-SA 4.0",
        "https://creativecommons.org/licenses/by-sa/4.0/",
        "https://commons.wikimedia.org/wiki/File:%E6%97%A5%E8%90%BD%E4%B8%8B%E7%9A%84%E4%BB%80%E5%88%B9%E6%B5%B7_02.jpg",
        960, 640, "53f72294ca56734c32c888c222dba34ec4627f13db09d97913781c878b12e37a"),
    HandbookImage("什刹海", "M110834695", "银锭桥西侧的游船",
        "Shichahai 014 boat west of Yinding Bridge (20211008152036).jpg", "N509FZ", "CC BY-SA 4.0",
        "https://creativecommons.org/licenses/by-sa/4.0/",
        "https://commons.wikimedia.org/wiki/File:Shichahai_014_boat_west_of_Yinding_Bridge_(20211008152036).jpg",
        960, 640, "68f92e3831645246ba08892675a74e177766d5b9c510c670743dc3c87f04b3b3"),
)
