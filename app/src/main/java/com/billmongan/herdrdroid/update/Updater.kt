package com.billmongan.herdrdroid.update

import android.content.pm.PackageInstaller
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The update dialog, when one shows. */
sealed interface UpdateDialogState {
    /** "HerdrDroid X.Y.Z is available", with Update and Not now. */
    data class Available(val release: ReleaseInfo) : UpdateDialogState
    data class Downloading(val release: ReleaseInfo, val done: Long, val total: Long, val label: String? = null) : UpdateDialogState
    /** "Install unknown apps" is off for HerdrDroid; the verified APK waits in the cache. */
    data class NeedsPermission(val release: ReleaseInfo) : UpdateDialogState
    data class Installing(val release: ReleaseInfo) : UpdateDialogState
    data class Failed(val message: String) : UpdateDialogState
}

/** A bounded reconstruction session (2.3.10). The app supplies the buffer, so it bounds the
 *  output, hashes it and stops on cancellation; the native side only fills the buffer. */
interface PatchSession : AutoCloseable {
    /** The frame's recorded content size, or -1 when the frame does not record one. */
    val declaredSize: Long
    /** The next chunk, 0 at the end of the frame. Throws IOException when the frame is unreadable. */
    fun read(buffer: ByteArray): Int
    override fun close()
}

/** Makes a [PatchSession] for a patch and its prefix. Tests substitute a fake. */
interface PatchReconstructor {
    fun open(prefix: File, patch: File, maxWindow: Long): PatchSession
}

/** The real reconstructor: zstd prefix mode through the bundled libzstdpatch. */
object ZstdPatchReconstructor : PatchReconstructor {
    override fun open(prefix: File, patch: File, maxWindow: Long): PatchSession =
        ZstdPatchReader(prefix, patch, maxWindow)
}

/**
 * Checks for a newer release once per launch or when requested.
 * An accepted offer downloads and verifies the APK before opening Android's installer.
 * 2.3.10: when the release carries a zstd patch for the installed version, that smaller download
 * is rebuilt and checked first; any failure falls back to the full APK once.
 */
class Updater(
    private val prefs: UpdatePrefs,
    private val http: UpdateHttp,
    private val platform: UpdatePlatform,
    private val scope: CoroutineScope,
    cacheDir: File,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val reconstructor: PatchReconstructor = ZstdPatchReconstructor,
) {
    private val dir = File(cacheDir, "updates")
    private val userAgent = updateUserAgent(platform.installedVersionName)

    var checkOnLaunch by mutableStateOf(prefs.checkOnLaunch)
        private set
    var lastCheckAt by mutableStateOf(prefs.lastCheckAt)
        private set
    var checking by mutableStateOf(false)
        private set
    /** The result of Check for updates now, shown under the button. */
    var note by mutableStateOf<String?>(null)
        private set
    var dialog by mutableStateOf<UpdateDialogState?>(null)
        private set

    /** The newer release that the last check found, which [offer] offers again. */
    var newer by mutableStateOf<ReleaseInfo?>(null)
        private set
    /** Whether the check at this start asked about a new app: then nothing else is asked at this start. */
    var asked by mutableStateOf(false)
        private set

    val installedVersion: String get() = platform.installedVersionName

    @Volatile private var cancelled = false
    private val startupCleanup: Job
    private var job: Job? = null
    private var pending: File? = null
    private var launchChecked = false

    /** Kept so [release] can tell whether the installer's results still come here. */
    private val events: (Int, String?) -> Unit = ::installResult

    init {
        UpdateEvents.listener = events
        // Preserve the interrupted rebuild marker until the next explicit download.
        startupCleanup = scope.launch(io) {
            runCatching { dir.listFiles()?.forEach { if (it.name != PATCH_MARKER) it.delete() } }
        }
    }

    fun changeCheckOnLaunch(on: Boolean) {
        checkOnLaunch = on
        prefs.checkOnLaunch = on
    }

    /** Recomposition, re-unlock and Activity recreation share the same launch check. */
    fun checkAtLaunch() {
        if (launchChecked) return
        launchChecked = true
        if (checking || !prefs.checkOnLaunch || !platform.hasNetwork()) return
        scope.launch { check(manual = false) }
    }

    fun checkNow() {
        if (checking) return
        scope.launch { check(manual = true) }
    }

    /** One check. A failed launch check stays quiet; a failed manual one says why. */
    suspend fun check(manual: Boolean) {
        if (checking) return
        if (!platform.hasNetwork()) {
            if (manual) note = "No network connection. Try again when online."
            return
        }
        checking = true
        if (manual) note = null
        val now = platform.now()
        try {
            val read = withContext(io) { parseRelease(http.getText(LATEST_RELEASE_URL, userAgent)) }
            prefs.lastCheckAt = now
            lastCheckAt = now
            val installed = AppVersion.parse(platform.installedVersionName)
            when (read) {
                is ReleaseRead.Skipped -> if (manual) note = "No update to install. ${read.reason}"
                is ReleaseRead.Found -> {
                    val newer = installed != null && read.release.version > installed
                    this.newer = read.release.takeIf { newer }
                    if (UpdateSchedule.shouldOffer(read.release.version, installed, prefs.skippedVersion, manual) && !busy()) {
                        dialog = UpdateDialogState.Available(read.release)
                        if (!manual) asked = true
                    }
                    if (manual) note = if (newer) "HerdrDroid ${read.release.version} is available."
                    else "HerdrDroid ${platform.installedVersionName} is up to date."
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (manual) note = "Couldn't check for updates: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            checking = false
        }
    }

    fun offer() { newer?.let { if (!busy()) dialog = UpdateDialogState.Available(it) } }

    private fun busy() = dialog.let { it is UpdateDialogState.Downloading || it is UpdateDialogState.NeedsPermission || it is UpdateDialogState.Installing }

    /** Not now: the launch check skips this version until a newer one is out. */
    fun notNow() {
        (dialog as? UpdateDialogState.Available)?.let { prefs.skippedVersion = it.release.version.toString() }
        dialog = null
    }

    fun update() {
        val release = (dialog as? UpdateDialogState.Available)?.release ?: return
        job = scope.launch { download(release) }
    }

    suspend fun download(release: ReleaseInfo) {
        if (!platform.hasNetwork()) {
            dialog = UpdateDialogState.Failed("No network connection. Try again when online.")
            return
        }
        cancelled = false
        startupCleanup.join()
        val rebuilt = withContext(io) {
            if (recoverInterruptedPatch()) null
            else fetchPatchPlan(release)?.let { downloadPatch(release, it) }
        }
        if (cancelled) { dialog = null; return }
        if (rebuilt != null) {
            pending = rebuilt
            if (!platform.canInstall()) {
                dialog = UpdateDialogState.NeedsPermission(release)
                return
            }
            install(release)
            return
        }
        downloadFull(release)
    }

    /** The full APK, the path both a failed patch and no patch at all take. */
    private suspend fun downloadFull(release: ReleaseInfo) {
        val file = File(dir, release.apkName)
        dialog = UpdateDialogState.Downloading(release, 0, release.apkSize)
        try {
            withContext(io) {
                dir.mkdirs()
                dir.listFiles()?.forEach { it.delete() }
                var shown = -1L
                http.download(release.apkUrl, userAgent, file, release.apkSize, { n ->
                    // One step per percent, not one per buffer.
                    val step = n * 100 / release.apkSize
                    if (step != shown) { shown = step; dialog = UpdateDialogState.Downloading(release, n, release.apkSize) }
                }, { cancelled })
            }
            if (cancelled) { discard(file); dialog = null; return }
            pending = file
            if (!platform.canInstall()) {
                dialog = UpdateDialogState.NeedsPermission(release)
                return
            }
            install(release)
        } catch (e: CancellationException) {
            discard(file)
            dialog = null
            throw e
        } catch (e: Exception) {
            discard(file)
            dialog = if (cancelled) null else UpdateDialogState.Failed("The download failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /**
     * A marker left by a rebuild that never finished (the app was killed, the process died). Its
     * presence means this explicit attempt uses the full APK; nothing is downloaded by itself.
     */
    private fun recoverInterruptedPatch(): Boolean {
        val marker = File(dir, PATCH_MARKER)
        if (!marker.exists()) return false
        runCatching { dir.listFiles()?.forEach { it.delete() } }
        return true
    }

    /** Reads the release's metadata asset and picks the patch for the installed version, applying
     *  every bound before anything is downloaded. Null means the full APK. */
    private fun fetchPatchPlan(release: ReleaseInfo): UpdatePatch? {
        val name = release.metadataName ?: return null
        val url = release.metadataUrl ?: return null
        if (release.metadataSize <= 0 || release.metadataSize > MAX_METADATA_BYTES) return null
        val metaFile = File(dir, name)
        return try {
            dir.mkdirs()
            http.download(url, userAgent, metaFile, MAX_METADATA_BYTES, {}, { cancelled })
            if (cancelled) { metaFile.delete(); return null }
            val metadata = parseUpdateMetadata(metaFile.readText())
            metaFile.delete()
            if (metadata == null || metadata.apkName != release.apkName || metadata.apkSize != release.apkSize) return null
            choosePatch(metadata, release)
        } catch (e: Exception) {
            runCatching { metaFile.delete() }
            null
        }
    }

    private fun choosePatch(metadata: UpdateMetadata, release: ReleaseInfo): UpdatePatch? {
        val installed = AppVersion.parse(platform.installedVersionName) ?: return null
        val patch = metadata.patches.firstOrNull { it.from == installed } ?: return null
        if (patch.to != release.version) return null
        if (patch.size <= 0 || patch.size > MAX_PATCH_BYTES || patch.size > release.apkSize) return null
        if (patch.window <= 0 || patch.window > MAX_DECODER_WINDOW) return null
        if (patch.targetSize != release.apkSize) return null
        if (patch.targetSha256 != metadata.apkSha256) return null
        val source = platform.installedApkPath?.let { File(it) } ?: return null
        if (!source.isFile) return null
        if (source.length() != patch.sourceSize) return null
        if (AndroidUpdatePlatform.sha256File(source) != patch.sourceSha256) return null
        val needed = patch.sourceSize + patch.size + patch.targetSize + MIN_PATCH_FREE_DISK
        if (platform.freeDiskBytes() < needed) return null
        if (platform.availableMemoryBytes() < requiredPatchMemory(patch)) return null
        return patch
    }

    /** Downloads the patch, rebuilds the APK and checks it. Any failure returns null, so the caller
     *  downloads the full APK once. The temp files are removed on every path. */
    private fun downloadPatch(release: ReleaseInfo, patch: UpdatePatch): File? {
        val patchFile = File(dir, patch.name)
        val target = File(dir, "rebuilt-${release.apkName}")
        val marker = File(dir, PATCH_MARKER)
        var ok = false
        try {
            dir.mkdirs()
            dir.listFiles()?.forEach { it.delete() }
            http.download(patch.url, userAgent, patchFile, patch.size, { n ->
                dialog = UpdateDialogState.Downloading(release, n, patch.size, "Downloading the smaller update")
            }, { cancelled })
            if (cancelled) return null
            if (patchFile.length() != patch.size) return null
            if (AndroidUpdatePlatform.sha256File(patchFile) != patch.sha256) return null
            // The marker is written before decoding: a rebuild that never finishes is detected next time.
            marker.writeText(patch.name)
            val rebuilt = reconstruct(release, patch, patchFile, target)
            marker.delete()
            if (!rebuilt) return null
            if (cancelled) return null
            if (target.length() != patch.targetSize) return null
            if (AndroidUpdatePlatform.sha256File(target) != patch.targetSha256) return null
            patchFile.delete()
            ok = true
            return target
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        } finally {
            if (!ok) {
                runCatching { patchFile.delete() }
                runCatching { target.delete() }
                runCatching { marker.delete() }
            }
        }
    }

    /** Streams the patch into [target], bounding the output and checking cancellation each chunk. */
    private fun reconstruct(release: ReleaseInfo, patch: UpdatePatch, patchFile: File, target: File): Boolean {
        val prefix = platform.installedApkPath?.let { File(it) } ?: return false
        var total = 0L
        return try {
            reconstructor.open(prefix, patchFile, MAX_DECODER_WINDOW).use { session ->
                if (session.declaredSize >= 0 && session.declaredSize != patch.targetSize) return false
                val buffer = ByteArray(1 shl 16)
                target.outputStream().use { out ->
                    while (true) {
                        if (cancelled) return false
                        dialog = UpdateDialogState.Downloading(release, total, patch.targetSize, "Rebuilding the update")
                        val n = session.read(buffer)
                        if (n <= 0) break
                        total += n
                        if (total > patch.targetSize) return false
                        out.write(buffer, 0, n)
                    }
                }
                total == patch.targetSize
            }
        } catch (e: Exception) {
            false
        }
    }

    /** Verifies the cached APK, then hands it to the installer. The file is deleted either way. */
    private suspend fun install(release: ReleaseInfo) {
        val file = pending ?: return
        pending = null
        try {
            val verdict = withContext(io) {
                verifyApk(platform.readArchive(file), file.length(), release.apkSize, platform.installedVersionCode, platform.installedSigners())
            }
            if (verdict is Verdict.Refused) {
                discard(file)
                dialog = UpdateDialogState.Failed(verdict.reason)
                return
            }
            dialog = UpdateDialogState.Installing(release)
            withContext(io) { platform.install(file) }
        } catch (e: CancellationException) {
            discard(file)
            throw e
        } catch (e: Exception) {
            discard(file)
            dialog = UpdateDialogState.Failed("Android's installer refused the update: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun cancel() {
        cancelled = true
        job?.cancel()
        pending?.let { discard(it) }
        pending = null
        dialog = null
    }

    fun openInstallSettings() = runCatching { platform.openInstallPermissionSettings() }.onFailure {
        dialog = UpdateDialogState.Failed("Couldn't open Android's settings. Allow HerdrDroid under Install unknown apps, then try again.")
    }

    /** Back from Android's settings: continue the install once it's allowed. */
    fun onResume() {
        val waiting = dialog as? UpdateDialogState.NeedsPermission ?: return
        if (pending == null || !platform.canInstall()) return
        job = scope.launch { install(waiting.release) }
    }

    fun dismiss() {
        if (dialog is UpdateDialogState.Downloading || dialog is UpdateDialogState.NeedsPermission) return cancel()
        dialog = null
    }

    /** From Android's installer. A success replaces this app, so it rarely arrives. */
    fun installResult(status: Int, message: String?) {
        dialog = when (status) {
            // 2.3.2: Android's installer is on screen, so ours has nothing more to say.
            PackageInstaller.STATUS_PENDING_USER_ACTION -> dialog.takeUnless { it is UpdateDialogState.Installing }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> null
            else -> UpdateDialogState.Failed("The update wasn't installed" + (message?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "."))
        }
    }

    private fun discard(file: File) { runCatching { file.delete() } }

    /** 2.2.8: the owner is gone; a later updater may already have taken the installer's results. */
    fun release() {
        job?.cancel()
        if (UpdateEvents.listener === events) UpdateEvents.listener = null
    }

    companion object {
        /** A patch is never more than 30 MB, and never more than the APK it rebuilds. */
        const val MAX_PATCH_BYTES = 30L * 1024 * 1024
        /** The decoder's window limit, from the design's container measurement. */
        const val MAX_DECODER_WINDOW = 128L * 1024 * 1024
        /** The rebuild needs the prefix, the patch, the target and room to install. */
        const val MIN_PATCH_FREE_DISK = 50L * 1024 * 1024
        /** Headroom on top of the decoder window and the mmap-ed prefix, for the output buffer and
         *  the decoder's own state. */
        const val MIN_PATCH_MEMORY_HEADROOM = 32L * 1024 * 1024
        const val PATCH_MARKER = "patch-attempt"
    }

    /** The memory a patch can take at worst: its decoder window plus the mmap-ed prefix APK, with
     *  headroom. Derived from the chosen patch, not a flat figure, so a larger window means a larger
     *  guard rather than a missed save. */
    private fun requiredPatchMemory(patch: UpdatePatch): Long =
        patch.window + patch.sourceSize + MIN_PATCH_MEMORY_HEADROOM
}
