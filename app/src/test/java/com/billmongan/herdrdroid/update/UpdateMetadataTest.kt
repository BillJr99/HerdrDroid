package com.billmongan.herdrdroid.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 2.3.10: the update metadata asset, read defensively. A malformed document means the full APK. */
class UpdateMetadataTest {
    private val sha = "a".repeat(64)
    private val otherSha = "b".repeat(64)

    private fun json(
        version: String = "2.3.10",
        apkName: String = "HerdrDroid-2.3.10.apk",
        apkSize: Long = 60_000_000,
        apkSha: String = sha,
        patchFrom: String = "2.3.9",
        patchSize: Long = 9_000_000,
        patchSha: String = otherSha,
        sourceSize: Long = 59_000_000,
        sourceSha: String = "c".repeat(64),
        targetSize: Long = 60_000_000,
        targetSha: String = sha,
        window: Long = 134_217_728,
    ) = """{"version":"$version","apk":{"name":"$apkName","size":$apkSize,"sha256":"$apkSha"},
        "patches":[{"from":"$patchFrom","to":"$version","name":"HerdrDroid-$patchFrom-to-$version.zst",
        "url":"https://github.com/BillJr99/HerdrDroid/releases/download/v$version/HerdrDroid-$patchFrom-to-$version.zst",
        "size":$patchSize,"sha256":"$patchSha","sourceSize":$sourceSize,"sourceSha256":"$sourceSha",
        "targetSize":$targetSize,"targetSha256":"$targetSha","window":$window}]}"""

    @Test fun readsTheDocument() {
        val m = parseUpdateMetadata(json())!!
        assertEquals("2.3.10", m.version.toString())
        assertEquals("HerdrDroid-2.3.10.apk", m.apkName)
        assertEquals(60_000_000L, m.apkSize)
        assertEquals(1, m.patches.size)
        val p = m.patches.single()
        assertEquals("2.3.9", p.from.toString())
        assertEquals(9_000_000L, p.size)
        assertEquals(134_217_728L, p.window)
        assertEquals(sha, p.targetSha256)
    }

    @Test fun anEmptyPatchListIsReadable() {
        val m = parseUpdateMetadata("""{"version":"2.3.10","apk":{"name":"HerdrDroid-2.3.10.apk","size":1,"sha256":"$sha"}}""")!!
        assertEquals(0, m.patches.size)
    }

    @Test fun malformedDocumentsAreRejected() {
        assertNull(parseUpdateMetadata("not json"))
        assertNull(parseUpdateMetadata("""{"version":"nightly","apk":{"name":"x","size":1,"sha256":"$sha"}}"""))
        assertNull(parseUpdateMetadata("""{"version":"2.3.10","apk":{"name":"x","size":0,"sha256":"$sha"}}"""))
        assertNull(parseUpdateMetadata("""{"version":"2.3.10","apk":{"name":"x","size":1,"sha256":"zz"}}"""))
        assertNull(parseUpdateMetadata(json(apkSha = "a".repeat(63))))
        assertNull(parseUpdateMetadata(json(apkSha = "A".repeat(64))))
    }

    @Test fun aPatchFromAnotherHostIsRejected() {
        val bad = json().replace("https://github.com/BillJr99/HerdrDroid/releases/download/", "https://example.invalid/")
        assertNull(parseUpdateMetadata(bad))
    }

    @Test fun aPatchNameThatIsNotItsOwnDownloadFileNameIsRejected() {
        val name = "\"name\":\"HerdrDroid-2.3.9-to-2.3.10.zst\""
        for (badName in listOf("../../databases/x", "/data/local/tmp/x", "..\\\\x", ".", "..")) {
            val bad = json().replace(name, "\"name\":\"$badName\"")
            assertNull(parseUpdateMetadata(bad))
        }
    }
}
