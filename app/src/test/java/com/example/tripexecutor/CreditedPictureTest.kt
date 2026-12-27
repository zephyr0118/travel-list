package com.example.tripexecutor

import com.example.tripexecutor.provider.*
import org.junit.Assert.*
import org.junit.Test

class CreditedPictureTest {
    private val picture=PublicCover("Q42","covers61/Q42.jpg","East Pavilion.jpg","Author","CC BY 4.0",
        "https://creativecommons.org/licenses/by/4.0/","https://commons.wikimedia.org/wiki/File:East_Pavilion.jpg",
        1200,"a".repeat(64),2019,"示例市","b".repeat(40),"M1")
    private val site=Site("展馆",GeoPoint(30.02,110.03),"Q42",100,"museum",area="示例区",
        entity="Q42",files=listOf(picture.title))
    private val matches=LocalResolution(site,listOf(site),PlaceIssue.READY)
    private val records=mapOf("w1" to picture)

    @Test fun aDirectoryEntryMustLinkTheExactReviewedFileAndTheSameEntity(){
        assertEquals(picture,matches.creditedPicture(records))
        assertEquals(picture,matches.copy(issue=PlaceIssue.REGION).creditedPicture(records))
        for(changed in listOf(
            site.copy(id="n2"),site.copy(entity="Q52"),site.copy(id="Q52",entity="Q52"),
            site.copy(parentId="w1"),site.copy(files=emptyList()),
            site.copy(files=listOf("Old East Pavilion.jpg")),site.copy(files=listOf("east Pavilion.jpg"))
        ))assertNull(matches.copy(chosen=changed,candidates=listOf(changed)).creditedPicture(records))
        assertNull(matches.copy(alternative=site.copy(id="n2")).creditedPicture(records))
        assertNull(matches.copy(chosen=null).creditedPicture(records))
        assertNull(matches.creditedPicture(records+("w2" to picture.copy(title="Interior.jpg"))))
        assertNull(matches.creditedPicture(records+("Q42" to picture.copy(entity="Q52"))))
    }

    @Test fun exactLocationAlwaysWinsAndCoverSelectionNeverChangesThePoint(){
        val mapEntry=site.copy(id="w1",files=emptyList(),point=GeoPoint(30.01,110.04))
        val direct=matches.copy(chosen=mapEntry,candidates=listOf(mapEntry))
        assertEquals(picture,direct.creditedPicture(records))
        assertEquals(picture,matches.creditedPicture(records))
        assertNotEquals(direct.chosen!!.point,matches.chosen!!.point)
        assertNull(direct.copy(chosen=mapEntry.copy(entity="Q53")).creditedPicture(records))
        PlaceIssue.entries.filterNot { it==PlaceIssue.READY || it==PlaceIssue.REGION }.forEach {
            assertNull(matches.copy(issue=it).creditedPicture(records))
            assertNull(direct.copy(issue=it).creditedPicture(records))
        }
    }
}
