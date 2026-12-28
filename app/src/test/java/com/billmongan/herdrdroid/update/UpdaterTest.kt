package com.billmongan.herdrdroid.update

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/**
 * 2.1.4 in-app updates, end to end with a fake network and a fake Android: when it checks, what
 * it offers, Not now, the download and every check before the installer.
 */
class UpdaterTest {
    @get:Rule val tmp = TemporaryFolder()

    private class MemPrefs : UpdatePrefs {
        override var checkOnLaunch = true
        override var lastCheckAt = 0L
        override var skippedVersion: String? = null
    }

    private class FakeHttp : UpdateHttp {
        val gets = mutableListOf<Pair<String, String>>()
        val downloads = mutableListOf<String>()
        val metadataDownloads = mutableListOf<String>()
        var body: String = ""
        var fail: IOException? = null
        var apk = ByteArray(1000) { 7 }
        var onDownload: (() -> Unit)? = null
        val bodies = mutableMapOf<String, ByteArray>()

        override fun getText(url: String, userAgent: String): String {
            gets += url to userAgent
            fail?.let { throw it }
            return body
        }

        override fun download(url: String, userAgent: String, dest: File, maxBytes: Long, progress: (Long) -> Unit, cancelled: () -> Boolean) {
            if (url.endsWith("-updates.json")) metadataDownloads += url else downloads += url
            onDownload?.invoke()
            if (cancelled()) return
            val bytes = bodies[url] ?: apk
            dest.writeBytes(bytes)
            progress(bytes.size.toLong())
        }
    }

    private class FakePlatform : UpdatePlatform {
        override val installedVersionName = "2.1.4"
        override val installedVersionCode = 117L
        var signers = setOf(RELEASE_SIGNER_SHA256)
        var archive: ArchiveFacts? = ArchiveFacts(UPDATE_PACKAGE, 118, setOf(RELEASE_SIGNER_SHA256))
        var online = true
        var allowed = true
        var clock = 1_800_000_000_000L
        val installed = mutableListOf<String>()
        var settingsOpened = 0
        var installedApk: File? = null
        var freeDisk = Long.MAX_VALUE
        var memory = Long.MAX_VALUE
        override fun installedSigners() = signers
        override fun readArchive(file: File) = archive
        override fun hasNetwork() = online
        override fun canInstall() = allowed
        override val installedApkPath: String? get() = installedApk?.absolutePath
        override fun freeDiskBytes() = freeDisk
        override fun availableMemoryBytes() = memory
        override fun openInstallPermissionSettings() { settingsOpened++ }
        override fun install(file: File) { installed += file.name; file.delete() }
        override fun now() = clock
    }

    private val prefs = MemPrefs()
    private val http = FakeHttp()
    private val platform = FakePlatform()
    private val cache by lazy { tmp.newFolder("cache") }
    /** Cancelled after each test so no download or check outlives it. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private lateinit var updater: Updater

    @Before fun newUpdater() {
        updater = Updater(prefs, http, platform, scope, cache, io = Dispatchers.Unconfined)
    }

    /** A reconstructor that writes a fixed target, so the patch path can be tested without the
     *  native library. [declared] is the frame's recorded content size. */
    private class FakeReconstructor(
        private val target: ByteArray,
        private val declared: Long = -1,
        private val fail: Boolean = false,
        private val beforeRead: (() -> Unit)? = null,
    ) : PatchReconstructor {
        var opened = 0
        override fun open(prefix: File, patch: File, maxWindow: Long): PatchSession {
            opened++
            return object : PatchSession {
                var sent = 0
                override val declaredSize: Long get() = declared
                override fun read(buffer: ByteArray): Int {
                    beforeRead?.invoke()
                    if (fail) throw IOException("rebuild failed")
                    if (sent >= target.size) return 0
                    val n = minOf(buffer.size, target.size - sent)
                    System.arraycopy(target, sent, buffer, 0, n)
                    sent += n
                    return n
                }
                override fun close() {}
            }
        }
    }

    @After fun cancelScope() = scope.cancel()

    private fun releaseJson(ver: String = "2.1.5", size: Long = 1000) =
        """{"tag_name":"v$ver","draft":false,"prerelease":false,"assets":[
           {"name":"HerdrDroid-$ver.apk","size":$size,"browser_download_url":"https://github.com/BillJr99/HerdrDroid/releases/download/v$ver/HerdrDroid-$ver.apk"},
           {"name":"HerdrDroid.apk","size":$size,"browser_download_url":"https://github.com/BillJr99/HerdrDroid/releases/download/v$ver/HerdrDroid.apk"}]}"""

    private fun cachedApks() = File(cache, "updates").listFiles().orEmpty().toList()

    @Test fun noNetworkCallWhenTheSwitchIsOffAndTheButtonIsNotPressed() {
        prefs.checkOnLaunch = false
        http.body = releaseJson()
        updater.checkAtLaunch()
        updater.onResume()
        updater.checkAtLaunch()
        platform.clock += 86_400_000L
        updater.checkAtLaunch()
        assertTrue(http.gets.isEmpty())
        assertTrue(http.downloads.isEmpty())
        assertNull(updater.dialog)
    }

    @Test fun theLaunchCheckAsksGitHubOnceAcrossResumes() {
        http.body = releaseJson()
        updater.checkAtLaunch()
        assertEquals(listOf(LATEST_RELEASE_URL to "HerdrDroid/2.1.4"), http.gets)
        assertEquals(platform.clock, updater.lastCheckAt)
        updater.notNow()
        platform.clock += 86_400_000L
        updater.onResume()
        updater.checkAtLaunch()
        assertEquals(1, http.gets.size)
    }

    @Test fun anOfflineLaunchAndManualCheckMakeNoRequest() {
        platform.online = false
        updater.checkAtLaunch()
        assertNull(updater.note)
        updater.checkNow()
        assertEquals("No network connection. Try again when online.", updater.note)
        assertTrue(http.gets.isEmpty())
        platform.online = true
        http.body = releaseJson()
        updater.onResume()
        updater.checkAtLaunch()
        assertTrue(http.gets.isEmpty())
        updater.checkNow()
        assertEquals(1, http.gets.size)
        assertTrue(updater.dialog is UpdateDialogState.Available)
    }

    @Test fun aFailedLaunchCheckIsSilentAndAFailedButtonSaysWhy() = runBlocking {
        http.fail = IOException("no route")
        updater.checkAtLaunch()
        assertNull(updater.note)
        assertNull(updater.dialog)
        assertEquals(0L, updater.lastCheckAt)
        updater.onResume()
        updater.checkAtLaunch()
        assertEquals(1, http.gets.size)
        updater.check(manual = true)
        assertTrue(updater.note!!.startsWith("Couldn't check for updates"))
        assertNull(updater.dialog)
    }

    @Test fun aNewerReleaseIsOfferedAndAnOlderOrEqualOneIsNot() = runBlocking {
        http.body = releaseJson("2.1.4")
        updater.check(manual = true)
        assertNull(updater.dialog)
        assertEquals("HerdrDroid 2.1.4 is up to date.", updater.note)
        http.body = releaseJson("2.1.5")
        updater.check(manual = true)
        assertEquals("2.1.5", (updater.dialog as UpdateDialogState.Available).release.version.toString())
    }

    @Test fun notNowSkipsThatVersionUntilTheNextOne() = runBlocking {
        http.body = releaseJson("2.1.5")
        updater.check(manual = false)
        updater.notNow()
        assertEquals("2.1.5", prefs.skippedVersion)
        assertNull(updater.dialog)
        updater.check(manual = false)
        assertNull(updater.dialog)
        // The button still offers it.
        updater.check(manual = true)
        assertTrue(updater.dialog is UpdateDialogState.Available)
        updater.dismiss()
        http.body = releaseJson("2.2.0")
        updater.check(manual = false)
        assertEquals("2.2.0", (updater.dialog as UpdateDialogState.Available).release.version.toString())
    }

    @Test fun aDraftOrAMissingApkOffersNothing() = runBlocking {
        http.body = releaseJson().replace("\"draft\":false", "\"draft\":true")
        updater.check(manual = true)
        assertNull(updater.dialog)
        http.body = """{"tag_name":"v2.1.5","draft":false,"prerelease":false,"assets":[]}"""
        updater.check(manual = true)
        assertNull(updater.dialog)
        assertTrue(updater.note!!.startsWith("No update to install."))
        assertTrue(http.downloads.isEmpty())
    }

    private suspend fun offerAndUpdate() {
        http.body = releaseJson()
        updater.check(manual = true)
        assertTrue(updater.dialog is UpdateDialogState.Available)
        updater.update()
    }

    // 2.3.2: once Android's installer is on screen, the app's own dialog has nothing more to say.
    @Test fun theDialogClosesWhenAndroidsInstallerOpens() = runBlocking {
        offerAndUpdate()
        updater.installResult(android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION, null)
        assertNull(updater.dialog)
    }

    @Test fun aVerifiedApkGoesToTheInstallerAndLeavesNoCachedFile() = runBlocking {
        offerAndUpdate()
        assertEquals(listOf("https://github.com/BillJr99/HerdrDroid/releases/download/v2.1.5/HerdrDroid-2.1.5.apk"), http.downloads)
        assertEquals(listOf("HerdrDroid-2.1.5.apk"), platform.installed)
        assertTrue(updater.dialog is UpdateDialogState.Installing)
        assertTrue(cachedApks().isEmpty())
    }

    private fun assertRefused() {
        assertTrue(platform.installed.isEmpty())
        assertTrue(updater.dialog is UpdateDialogState.Failed)
        assertTrue(cachedApks().isEmpty())
    }

    @Test fun aWrongSignerIsNotInstalled() = runBlocking {
        platform.archive = platform.archive!!.copy(signers = setOf("ab".repeat(32)))
        offerAndUpdate()
        assertRefused()
    }

    @Test fun theInstalledAppsOwnSignerIsWhatCounts() = runBlocking {
        // The APK carries the release signer, but this build is signed with another key.
        platform.signers = setOf("cd".repeat(32))
        offerAndUpdate()
        assertRefused()
    }

    @Test fun aLowerVersionCodeIsNotInstalled() = runBlocking {
        platform.archive = platform.archive!!.copy(versionCode = 116)
        offerAndUpdate()
        assertRefused()
    }

    @Test fun aWrongPackageIsNotInstalled() = runBlocking {
        platform.archive = platform.archive!!.copy(packageName = "com.example.other")
        offerAndUpdate()
        assertRefused()
    }

    @Test fun aSizeMismatchIsNotInstalled() = runBlocking {
        http.apk = ByteArray(999)
        offerAndUpdate()
        assertRefused()
    }

    @Test fun aFailedDownloadShowsWhyAndLeavesNoFile() = runBlocking {
        http.onDownload = { throw IOException("reset") }
        offerAndUpdate()
        assertRefused()
    }

    @Test fun cancelStopsTheDownloadAndDiscardsIt() = runBlocking {
        http.onDownload = { updater.cancel() }
        offerAndUpdate()
        assertNull(updater.dialog)
        assertTrue(platform.installed.isEmpty())
        assertTrue(cachedApks().isEmpty())
    }

    @Test fun withoutInstallPermissionItSendsTheUserToSettingsThenContinues() = runBlocking {
        platform.allowed = false
        offerAndUpdate()
        assertTrue(updater.dialog is UpdateDialogState.NeedsPermission)
        updater.openInstallSettings()
        assertEquals(1, platform.settingsOpened)
        // Back without allowing it: still waiting.
        updater.onResume()
        assertTrue(updater.dialog is UpdateDialogState.NeedsPermission)
        platform.allowed = true
        updater.onResume()
        assertEquals(listOf("HerdrDroid-2.1.5.apk"), platform.installed)
        assertTrue(cachedApks().isEmpty())
    }

    @Test fun cancellingAtThePermissionStepDiscardsTheApk() = runBlocking {
        platform.allowed = false
        offerAndUpdate()
        assertEquals(1, cachedApks().size)
        updater.dismiss()
        assertNull(updater.dialog)
        assertTrue(cachedApks().isEmpty())
    }

    @Test fun installerResultsCloseOrExplain() {
        updater.installResult(android.content.pm.PackageInstaller.STATUS_FAILURE_ABORTED, null)
        assertNull(updater.dialog)
        updater.installResult(android.content.pm.PackageInstaller.STATUS_FAILURE_CONFLICT, "conflict")
        assertEquals("The update wasn't installed: conflict", (updater.dialog as UpdateDialogState.Failed).message)
    }

    @Test fun releasingAnOldUpdaterKeepsInstallerResultsWithTheReplacement() {
        val previousListener = UpdateEvents.listener
        try {
            val old = updater
            val replacement = Updater(
                prefs, http, platform, scope, tmp.newFolder("replacement"), io = Dispatchers.Unconfined
            )
            old.release()

            UpdateEvents.post(android.content.pm.PackageInstaller.STATUS_FAILURE_CONFLICT, "conflict")
            assertNull(old.dialog)
            assertEquals(UpdateDialogState.Failed("The update wasn't installed: conflict"), replacement.dialog)

            replacement.release()
            assertNull(UpdateEvents.listener)
        } finally {
            UpdateEvents.listener = previousListener
        }
    }

    @Test fun aLeftoverApkIsClearedWhenTheAppStarts() {
        File(cache, "updates").apply { mkdirs() }.resolve("HerdrDroid-2.1.5.apk").writeBytes(ByteArray(10))
        newUpdater()
        assertTrue(cachedApks().isEmpty())
    }

    // 2.3.10: the smaller patch download, its bounds and its fallback.

    private fun sha(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun patchReleaseJson(
        version: String = "2.1.5",
        apkSize: Long = 1000,
        metadataName: String? = "HerdrDroid-${version}-updates.json",
        metadataSize: Long = 10,
        patchName: String? = "HerdrDroid-2.1.4-to-${version}.zst",
        patchSize: Long = 400,
    ): String {
        val prefix = "https://github.com/BillJr99/HerdrDroid/releases/download/v$version"
        val assets = mutableListOf(
            """{"name":"HerdrDroid-${version}.apk","size":$apkSize,"browser_download_url":"$prefix/HerdrDroid-${version}.apk"}""",
            """{"name":"HerdrDroid.apk","size":$apkSize,"browser_download_url":"$prefix/HerdrDroid.apk"}""",
        )
        if (metadataName != null) {
            assets += """{"name":"$metadataName","size":$metadataSize,"browser_download_url":"$prefix/$metadataName"}"""
        }
        if (patchName != null) {
            assets += """{"name":"$patchName","size":$patchSize,"browser_download_url":"$prefix/$patchName"}"""
        }
        return """{"tag_name":"v$version","draft":false,"prerelease":false,"assets":[${assets.joinToString(",")}]}"""
    }

    private fun metadataJson(
        version: String = "2.1.5",
        apkSize: Long = 1000,
        apkSha: String,
        patchName: String = "HerdrDroid-2.1.4-to-${version}.zst",
        patchSize: Long = 400,
        patchSha: String,
        sourceSize: Long = 900,
        sourceSha: String,
        targetSize: Long = 1000,
        targetSha: String = apkSha,
        window: Long = 65536,
        from: String = "2.1.4",
    ): String = """{"version":"$version","apk":{"name":"HerdrDroid-${version}.apk","size":$apkSize,"sha256":"$apkSha"},
        "patches":[{"from":"$from","to":"$version","name":"$patchName","url":"https://github.com/BillJr99/HerdrDroid/releases/download/v$version/$patchName",
        "size":$patchSize,"sha256":"$patchSha","sourceSize":$sourceSize,"sourceSha256":"$sourceSha",
        "targetSize":$targetSize,"targetSha256":"$targetSha","window":$window}]}"""

    /** Serves the metadata and the patch, and offers the release. [reconstructor] rebuilds [target]. */
    private suspend fun offerPatch(
        reconstructor: PatchReconstructor,
        source: ByteArray = ByteArray(900) { 1 },
        target: ByteArray = ByteArray(1000) { 2 },
        patch: ByteArray = ByteArray(400) { 3 },
        metadata: String = metadataJson(
            apkSha = sha(target), patchSha = sha(patch), sourceSha = sha(source),
        ),
        version: String = "2.1.5",
        doUpdate: Boolean = true,
        io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Unconfined,
        hook: ((Updater) -> Unit)? = null,
    ) {
        val sourceFile = tmp.newFile("installed-${System.nanoTime()}.apk").apply { writeBytes(source) }
        platform.installedApk = sourceFile
        platform.archive = ArchiveFacts(UPDATE_PACKAGE, 118, setOf(RELEASE_SIGNER_SHA256))
        http.body = patchReleaseJson(version = version)
        val prefix = "https://github.com/BillJr99/HerdrDroid/releases/download/v$version"
        http.bodies["$prefix/HerdrDroid-${version}-updates.json"] = metadata.toByteArray()
        http.bodies["$prefix/HerdrDroid-2.1.4-to-${version}.zst"] = patch
        updater = Updater(prefs, http, platform, scope, cache, io = io, reconstructor = reconstructor)
        hook?.invoke(updater)
        updater.check(manual = true)
        assertTrue(updater.dialog is UpdateDialogState.Available)
        if (doUpdate) {
            http.downloads.clear()
            updater.update()
        }
    }

    @Test fun aPatchForTheInstalledVersionIsRebuiltAndInstalled() = runBlocking {
        val target = ByteArray(1000) { 2 }
        offerPatch(FakeReconstructor(target, declared = 1000))
        assertEquals(listOf("https://github.com/BillJr99/HerdrDroid/releases/download/v2.1.5/HerdrDroid-2.1.4-to-2.1.5.zst"), http.downloads)
        assertEquals(listOf("rebuilt-HerdrDroid-2.1.5.apk"), platform.installed)
        assertTrue(updater.dialog is UpdateDialogState.Installing)
        assertTrue(cachedApks().isEmpty())
    }

    @Test fun aPatchForAnotherInstalledVersionIsIgnored() = runBlocking {
        offerPatch(FakeReconstructor(ByteArray(1000) { 2 }), metadata = metadataJson(
            apkSha = sha(ByteArray(1000) { 2 }), patchSha = sha(ByteArray(400) { 3 }),
            sourceSha = sha(ByteArray(900) { 1 }), from = "2.1.3",
        ))
        assertFalse(http.downloads.any { it.endsWith(".zst") })
        assertEquals(listOf("https://github.com/BillJr99/HerdrDroid/releases/download/v2.1.5/HerdrDroid-2.1.5.apk"), http.downloads)
        assertEquals(listOf("HerdrDroid-2.1.5.apk"), platform.installed)
    }

    @Test fun anOverBoundPatchIsIgnored() = runBlocking {
        val target = ByteArray(1000) { 2 }
        val patch = ByteArray(400) { 3 }
        val source = ByteArray(900) { 1 }
        for (metadata in listOf(
            metadataJson(apkSha = sha(target), patchSha = sha(patch), sourceSha = sha(source), window = 200L * 1024 * 1024),
            metadataJson(apkSha = sha(target), patchSha = sha(patch), sourceSha = sha(source), targetSize = 1001),
            metadataJson(apkSha = sha(target), patchSha = sha(patch), sourceSha = sha(source), targetSha = "a".repeat(64)),
        )) {
            http.downloads.clear()
            platform.installed.clear()
            offerPatch(FakeReconstructor(target), metadata = metadata)
            assertFalse(http.downloads.any { it.endsWith(".zst") })
        }
    }

    @Test fun aSourceThatDoesNotMatchTheInstalledApkIsIgnored() = runBlocking {
        val target = ByteArray(1000) { 2 }
        val patch = ByteArray(400) { 3 }
        offerPatch(FakeReconstructor(target), metadata = metadataJson(
            apkSha = sha(target), patchSha = sha(patch), sourceSha = sha(ByteArray(900) { 9 }),
        ))
        assertFalse(http.downloads.any { it.endsWith(".zst") })
    }

    @Test fun aPatchThatFailsToRebuildFallsBackToTheFullApkOnce() = runBlocking {
        val target = ByteArray(1000) { 2 }
        offerPatch(FakeReconstructor(target, fail = true))
        assertEquals(
            listOf(
                "https://github.com/BillJr99/HerdrDroid/releases/download/v2.1.5/HerdrDroid-2.1.4-to-2.1.5.zst",
                "https://github.com/BillJr99/HerdrDroid/releases/download/v2.1.5/HerdrDroid-2.1.5.apk",
            ),
            http.downloads,
        )
        assertEquals(listOf("HerdrDroid-2.1.5.apk"), platform.installed)
        assertTrue(cachedApks().isEmpty())
    }

    @Test fun aRebuildThatWritesTooMuchIsRejected() = runBlocking {
        val target = ByteArray(1001) { 2 }
        offerPatch(FakeReconstructor(target, declared = 1001))
        assertTrue(http.downloads.any { it.endsWith(".zst") })
        assertEquals(listOf("HerdrDroid-2.1.5.apk"), platform.installed)
    }

    @Test fun aPatchWhoseHashDiffersFromTheMetadataIsRejected() = runBlocking {
        offerPatch(
            FakeReconstructor(ByteArray(1000) { 2 }),
            patch = ByteArray(400) { 4 },
            metadata = metadataJson(
                apkSha = sha(ByteArray(1000) { 2 }), patchSha = sha(ByteArray(400) { 3 }),
                sourceSha = sha(ByteArray(900) { 1 }),
            ),
        )
        assertEquals(
            listOf(
                "https://github.com/BillJr99/HerdrDroid/releases/download/v2.1.5/HerdrDroid-2.1.4-to-2.1.5.zst",
                "https://github.com/BillJr99/HerdrDroid/releases/download/v2.1.5/HerdrDroid-2.1.5.apk",
            ),
            http.downloads,
        )
    }

    @Test fun cancellingDuringTheRebuildStopsAndDoesNotFallBack() = runBlocking {
        var made: Updater? = null
        offerPatch(FakeReconstructor(ByteArray(1000) { 2 }, beforeRead = { made?.cancel() }), hook = { made = it })
        assertNull(updater.dialog)
        assertTrue(platform.installed.isEmpty())
        assertFalse(http.downloads.any { it.endsWith("HerdrDroid-2.1.5.apk") })
        assertTrue(cachedApks().isEmpty())
    }

    @Test fun patchReconstructionUsesTheIoDispatcher() = runBlocking {
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
        pool.asCoroutineDispatcher().use { io ->
            val worker = pool.submit<Thread> { Thread.currentThread() }.get()
            val reads = mutableListOf<Thread>()
            offerPatch(FakeReconstructor(ByteArray(1000) { 2 }, beforeRead = {
                reads.add(Thread.currentThread())
            }), doUpdate = false, io = io)
            updater.download(checkNotNull(updater.newer))
            assertTrue(reads.isNotEmpty())
            assertTrue("Every patch chunk must run on the IO worker", reads.all { it === worker })
            assertEquals(listOf("rebuilt-HerdrDroid-2.1.5.apk"), platform.installed)
        }
    }

    @Test fun restartKeepsTheMarkerUntilTheFirstUpdateOnly() = runBlocking {
        val dir = File(cache, "updates").apply { mkdirs() }
        val marker = dir.resolve("patch-attempt").apply { writeText("interrupted") }
        val partial = dir.resolve("rebuilt-partial.apk").apply { writeText("partial") }
        val decoder = FakeReconstructor(ByteArray(1000) { 2 })
        offerPatch(decoder, doUpdate = false)
        assertFalse(partial.exists())
        assertTrue(marker.exists())
        val release = checkNotNull(updater.newer)
        updater.download(release)
        assertEquals(0, decoder.opened)
        assertEquals(listOf("HerdrDroid-2.1.5.apk"), platform.installed)
        assertFalse(marker.exists())
        updater.download(release)
        assertEquals(1, decoder.opened)
    }

    @Test fun anInterruptedRebuildMarkerForcesTheFullApk() = runBlocking {
        offerPatch(FakeReconstructor(ByteArray(1000) { 2 }), doUpdate = false)
        File(cache, "updates").apply { mkdirs() }.resolve("patch-attempt").writeText("leftover")
        updater.update()
        assertFalse(http.downloads.any { it.endsWith(".zst") })
        assertEquals(listOf("https://github.com/BillJr99/HerdrDroid/releases/download/v2.1.5/HerdrDroid-2.1.5.apk"), http.downloads)
        assertEquals(listOf("HerdrDroid-2.1.5.apk"), platform.installed)
    }

    @Test fun lowDiskOrMemorySkipsThePatch() = runBlocking {
        val target = ByteArray(1000) { 2 }
        platform.freeDisk = 1L
        offerPatch(FakeReconstructor(target))
        assertFalse(http.downloads.any { it.endsWith(".zst") })
        platform.freeDisk = Long.MAX_VALUE
        http.downloads.clear()
        platform.memory = 1L
        offerPatch(FakeReconstructor(target))
        assertFalse(http.downloads.any { it.endsWith(".zst") })
    }

    @Test fun missingMetadataFallsBackToTheFullApk() = runBlocking {
        offerPatch(FakeReconstructor(ByteArray(1000) { 2 }), metadata = "not json")
        assertFalse(http.downloads.any { it.endsWith(".zst") })
        assertEquals(listOf("https://github.com/BillJr99/HerdrDroid/releases/download/v2.1.5/HerdrDroid-2.1.5.apk"), http.downloads)
    }

    @Test fun aPatchNameThatDoesNotMatchItsDownloadIsIgnored() = runBlocking {
        val target = ByteArray(1000) { 2 }
        val patch = ByteArray(400) { 3 }
        val source = ByteArray(900) { 1 }
        val metadata = metadataJson(apkSha = sha(target), patchSha = sha(patch), sourceSha = sha(source))
            .replace("\"name\":\"HerdrDroid-2.1.4-to-2.1.5.zst\"", "\"name\":\"../../databases/x\"")
        offerPatch(FakeReconstructor(target), metadata = metadata)
        assertFalse(http.downloads.any { it.endsWith(".zst") })
        assertEquals(listOf("https://github.com/BillJr99/HerdrDroid/releases/download/v2.1.5/HerdrDroid-2.1.5.apk"), http.downloads)
    }

    @Test fun theMemoryGuardCoversTheDecoderWindowAndThePrefix() = runBlocking {
        val target = ByteArray(1000) { 2 }
        val patch = ByteArray(400) { 3 }
        val source = ByteArray(900) { 1 }
        // Today's flat MIN_PATCH_MEMORY: the window plus the prefix no longer fit under it.
        platform.memory = 160L * 1024 * 1024
        offerPatch(
            FakeReconstructor(target),
            metadata = metadataJson(
                apkSha = sha(target), patchSha = sha(patch), sourceSha = sha(source),
                window = Updater.MAX_DECODER_WINDOW,
            ),
        )
        assertFalse(http.downloads.any { it.endsWith(".zst") })
    }
}
