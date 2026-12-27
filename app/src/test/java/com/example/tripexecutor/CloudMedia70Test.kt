package com.example.tripexecutor.provider

import org.junit.Assert.*
import org.junit.Test

class CloudMedia70Test {
    @Test fun reviewedOsmPhotosSurviveConflictingLocalGalleryIdWithoutCitywideAliases(){
        val temple=OpenEvidence("Q3517481",24.917327,118.581074,1,
            name="开元寺",city="泉州",placeId="w229531797")
        val key="泉州|开元寺"
        assertTrue(temple.permitsImportedImage(key,"Q1721819"))
        assertTrue(temple.permitsImportedImage("泉州市|大开元寺","Q1721819"))
        assertFalse(temple.permitsImportedImage(key,"Q3517481"))
        assertFalse(temple.permitsImportedImage("泉州|开元寺西塔","Q1721819"))
        assertFalse(temple.permitsImportedImage("正定|开元寺","Q1721819"))
        for(unrelated in listOf(temple.copy(placeId="r8189638"),temple.copy(lat=38.139902),
            temple.copy(city="正定"),temple.copy(role=PlaceRole.ENTRANCE),temple.copy(entity="Q6646388")))
            assertFalse(unrelated.permitsImportedImage(key,"Q1721819"))
        val palace=OpenEvidence("Q5146118",39.917431,116.390782,1,
            name="故宫博物院",city="北京市",placeId="n3884441391")
        assertTrue(palace.permitsImportedImage("北京|故宫博物院","Q2047427"))
        assertFalse(palace.permitsImportedImage("北京|故宫博物院","Q5146118"))
        assertFalse(palace.permitsImportedImage("沈阳|故宫","Q2047427"))
    }
}
