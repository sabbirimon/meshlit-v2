package com.meshlit.updates

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AndroidAppUpdatesTest {
    private val sha = "01".repeat(32)
    private fun release(tag: String, date: String, vararg names: String, draft: Boolean = false) = buildJsonObject {
        put("tag_name",tag); put("published_at",date); put("draft",draft); put("prerelease",true)
        put("assets",buildJsonArray { for (name in names) add(buildJsonObject {
            put("name",name); put("size",1200); put("digest","sha256:$sha"); put("state","uploaded")
            put("browser_download_url","$RELEASE_SECTION/download/$tag/$name")
        }) })
    }

    @Test fun newestMatchingAndroidAssetSkipsDesktopDraftOtherFlavorAndAbi() {
        val items = JsonArray(listOf(release("desktop","2026-12-08T00:00:00Z","Meshlit.zip"),
            release("hidden","2026-12-07T00:00:00Z","Meshlit-v2-arm64-debug.apk",draft=true),
            release("wrong","2026-12-06T00:00:00Z","Meshlit-v1-arm64-debug.apk","Meshlit-Core-arm64.apk"),
            release("right","2026-12-05T00:00:00Z","Meshlit-v2-universal.apk","Meshlit-v2-arm64.apk")))
        val selected=selectAndroidRelease(items.toString(),listOf("arm64-v8a"),true,true)!!
        assertEquals("right",selected.tag)
        assertEquals("Meshlit-v2-arm64.apk",selected.name)
        assertEquals(sha,selected.sha256)
        assertTrue(selected.afterPrivateBaseline)
        assertEquals("Meshlit-v2-universal.apk",selectAndroidRelease(items.toString(),listOf("x86_64"),true,true)?.name)
    }

    @Test fun oldPublicApkCanBeShownButCannotReplacePrivateCheckpoint() {
        val name="Meshlit-Android-arm64-debug.apk"
        val body=JsonArray(listOf(release("v2.0.49-studio.4","2026-11-24T15:05:06Z",name))).toString()
        assertFalse(selectAndroidRelease(body,listOf("arm64-v8a"),true,true)!!.afterPrivateBaseline)
        assertNull(selectAndroidRelease(body,listOf("arm64-v8a"),true,false))
        assertNull(selectAndroidRelease(body.replace("sha256:$sha","missing"),listOf("arm64-v8a"),true,true))
        assertNull(selectAndroidRelease(body.replace("github.com/sabbirimon","github.com/another"),listOf("arm64-v8a"),true,true))
    }

    @Test fun packageVersionAndCurrentSignersMustAllMatch() {
        fun verify(pkg:String="com.meshlit.v2.debug",code:Long=49,signers:Set<String> = setOf("ours")) =
            requireNewerMatchingPackage("com.meshlit.v2.debug",pkg,48,code,setOf("ours"),signers)
        verify()
        assertThrows(IllegalArgumentException::class.java){ verify(code=48) }
        assertThrows(IllegalArgumentException::class.java){ verify(code=47) }
        assertThrows(IllegalArgumentException::class.java){ verify(pkg="com.meshlit.debug") }
        assertThrows(IllegalArgumentException::class.java){ verify(signers=setOf("other")) }
    }
}
