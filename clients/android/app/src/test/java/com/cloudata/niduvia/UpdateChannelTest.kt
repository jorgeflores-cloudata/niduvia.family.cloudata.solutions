package com.cloudata.niduvia

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class UpdateChannelTest {
    private fun asset(version:String,tag:String,name:String="Faro-$version-android-pilot.apk") = JSONObject()
        .put("name",name).put("state","uploaded").put("size",100)
        .put("browser_download_url","https://github.com/jorgeflores-cloudata/niduvia.family.cloudata.solutions/releases/download/$tag/$name")
    private fun release(tag:String,version:String,prerelease:Boolean=true,draft:Boolean=false)=JSONObject()
        .put("tag_name",tag).put("prerelease",prerelease).put("draft",draft).put("assets",JSONArray().put(asset(version,tag)))
    @Test fun versionsCompareNumerically() {
        assertTrue(NumericVersion.parse("1.10.0")!! > NumericVersion.parse("1.9.99")!!)
        assertTrue(NumericVersion.parse("2.0.0")!! > NumericVersion.parse("1.99.99")!!)
        assertEquals(NumericVersion(1,0,2),NumericVersion.parse("1.0.2"))
    }
    @Test fun choosesApkVersionNotProductReleaseVersion() {
        val result=UpdateChannel.select(JSONArray().put(release("v9.0.0","1.1.0")).put(release("v2.0.0","1.3.0")),"1.0.2")!!
        assertEquals("1.3.0",result.version.toString()); assertEquals("v2.0.0",result.releaseTag)
    }
    @Test fun includesPrereleasesAndConstructsOfficialAssetUrl() {
        val result=UpdateChannel.select(JSONArray().put(release("v1.0.4","1.0.3",prerelease=true)),"1.0.2")!!
        assertEquals("https://github.com/jorgeflores-cloudata/niduvia.family.cloudata.solutions/releases/download/v1.0.4/Faro-1.0.3-android-pilot.apk",result.downloadUrl)
    }
    @Test fun readsLegacyAssetsForCompatibility() {
        val legacy=release("v1.0.2","1.0.2").put("assets",JSONArray().put(asset("1.0.2","v1.0.2","Niduvia-1.0.2-android-pilot.apk")))
        val result=UpdateChannel.select(JSONArray().put(legacy),"1.0.1")!!
        assertEquals("Niduvia-1.0.2-android-pilot.apk",result.fileName)
    }
    @Test fun sameVersionPrefersFaroEvenWithOlderProductTag() {
        val legacy=release("v9.0.0","1.0.4").put("assets",JSONArray().put(asset("1.0.4","v9.0.0","Niduvia-1.0.4-android-pilot.apk")))
        val faro=release("v1.0.4","1.0.4")
        for(releases in listOf(JSONArray().put(legacy).put(faro),JSONArray().put(faro).put(legacy))) {
            val result=UpdateChannel.select(releases,"1.0.3")!!
            assertEquals("Faro-1.0.4-android-pilot.apk",result.fileName)
            assertEquals("v1.0.4",result.releaseTag)
        }
    }
    @Test fun sameReleasePrefersFaroRegardlessOfAssetOrder() {
        for(legacyFirst in listOf(true,false)) {
            val faro=asset("1.0.4","v1.0.4")
            val legacy=asset("1.0.4","v1.0.4","Niduvia-1.0.4-android-pilot.apk")
            val assets=if(legacyFirst) JSONArray().put(legacy).put(faro) else JSONArray().put(faro).put(legacy)
            val releases=JSONArray().put(release("v1.0.4","1.0.4").put("assets",assets))
            assertEquals("Faro-1.0.4-android-pilot.apk",UpdateChannel.select(releases,"1.0.3")!!.fileName)
        }
    }
    @Test fun skipsDraftsAndNonCanonicalTags() {
        val releases=JSONArray().put(release("v2.0.0","2.0.0",draft=true)).put(release("latest","3.0.0")).put(release("v4.0.0-rc1","4.0.0"))
        assertNull(UpdateChannel.select(releases,"1.0.2"))
    }
    @Test fun excludesWindowsUnsignedAndOtherProductAssets() {
        val r=release("v2.0.0","2.0.0")
        r.put("assets",JSONArray().put(asset("2.0.0","v2.0.0","Faro-Setup-2.0.0-win-x64.exe"))
            .put(asset("2.0.0","v2.0.0","Faro-2.0.0-android-unsigned.apk"))
            .put(asset("2.0.0","v2.0.0","Other-2.0.0-android-pilot.apk")))
        assertNull(UpdateChannel.select(JSONArray().put(r),"1.0.2"))
    }
    @Test fun rejectsForeignOrHttpDownloadMetadata() {
        val a=release("v2.0.0","2.0.0")
        a.getJSONArray("assets").getJSONObject(0).put("browser_download_url","https://attacker.invalid/Faro-2.0.0-android-pilot.apk")
        val b=release("v3.0.0","3.0.0")
        b.getJSONArray("assets").getJSONObject(0).put("browser_download_url","http://github.com/jorgeflores-cloudata/niduvia.family.cloudata.solutions/releases/download/v3.0.0/Faro-3.0.0-android-pilot.apk")
        assertNull(UpdateChannel.select(JSONArray().put(a).put(b),"1.0.2"))
    }
    @Test fun currentAndOlderVersionsAreNotAnUpdate() {
        assertNull(UpdateChannel.select(JSONArray().put(release("v9.0.0","1.0.1")).put(release("v9.0.1","1.0.2")),"1.0.2"))
    }
    @Test fun ignoresInvalidNumericVersionsAndUnfinishedAssets() {
        assertNull(NumericVersion.parse("1.02.0")); assertNull(NumericVersion.parse("9999999999.0.0")); assertNull(NumericVersion.parse("-1.0.0"))
        val r=release("v2.0.0","2.0.0"); r.getJSONArray("assets").getJSONObject(0).put("state","new")
        assertNull(UpdateChannel.select(JSONArray().put(r),"1.0.2"))
    }
    @Test fun ignoresMissingDraftStateAndEmptyDownloads() {
        val r=release("v2.0.0","2.0.0"); r.remove("draft")
        val b=release("v3.0.0","3.0.0"); b.getJSONArray("assets").getJSONObject(0).put("size",0)
        assertNull(UpdateChannel.select(JSONArray().put(r).put(b),"1.0.2"))
    }
    @Test fun sameApkVersionPrefersLatestProductTag() {
        val result=UpdateChannel.select(JSONArray().put(release("v2.0.0","1.0.3")).put(release("v2.0.1","1.0.3")),"1.0.2")!!
        assertEquals("v2.0.1",result.releaseTag)
    }
    @Test fun capsSelectionAtTheFifteenReleaseChannelWindow() {
        val releases=JSONArray(); repeat(15) { releases.put(release("v1.0.$it","1.0.1")) }; releases.put(release("v2.0.0","2.0.0"))
        assertNull(UpdateChannel.select(releases,"1.0.2"))
    }
    @Test fun checkingDoesNotAlterReleaseData() {
        val releases=JSONArray().put(release("v1.0.3","1.0.3")); val before=releases.toString()
        UpdateChannel.select(releases,"1.0.2")
        assertEquals(before,releases.toString())
    }
}
