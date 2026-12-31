package dev.wkim.dama

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import dev.wkim.dama.core.Fetch
import dev.wkim.dama.core.HttpException
import dev.wkim.dama.core.Release
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 앱 업데이트 상태. 값은 메인 스레드에서만 바꾼다.
 * 새 버전을 Download에 저장하는 데까지만 하고 설치는 사용자가 파일을 눌러서 한다.
 * 앱이 직접 설치하려면 REQUEST_INSTALL_PACKAGES 권한이 필요한데, Play 프로텍트가 유해한 앱으로 막을 수 있다.
 */
object Updates {
    enum class Step { IDLE, CHECKING, LATEST, AVAILABLE, DOWNLOADING, READY }

    private const val API = "https://api.github.com/repos/williamEKim/dama/releases/latest"
    private const val RELEASE = "release"
    private const val CHECKED = "checkedAt"
    private const val AUTO = "auto"
    private const val SAVED = "saved"
    private const val MIME = "application/vnd.android.package-archive"

    var step = Step.IDLE
        private set
    var release: Release? = null
        private set
    var percent = 0
        private set
    var failure: Failure? = null
        private set

    val listeners = LinkedHashSet<() -> Unit>()

    /** 옵션 버튼에 점을 띄울지. */
    val waiting get() = release != null

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    private fun prefs(context: Context) = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private fun folder(context: Context) = File(context.cacheDir, "update")
    fun fileName(release: Release) = "dama-${release.version}.apk"

    /** Download에 저장해 둔 새 버전이 아직 있는지. */
    fun saved(context: Context, release: Release): Boolean {
        val uri = prefs(context).getString(SAVED, null)?.let(Uri::parse) ?: return false
        val name = runCatching { Folders.nameOf(context, uri) }.getOrNull() ?: return false
        return name.startsWith("dama-${release.version}")
    }

    fun version(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    /** 앱이 켜질 때 지난번에 찾은 새 버전을 되살린다. 이미 설치했으면 Download에 받은 파일을 지운다. */
    fun start(context: Context) {
        val saved = prefs(context).getString(RELEASE, null)?.let { runCatching { Release.load(it) }.getOrNull() }
        if (saved != null && saved.isNewerThan(version(context))) {
            release = saved
            step = if (saved(context, saved)) Step.READY else Step.AVAILABLE
        } else {
            val app = context.applicationContext
            worker.execute {
                prefs(app).getString(SAVED, null)?.let {
                    runCatching { app.contentResolver.delete(Uri.parse(it), null, null) }
                }
                prefs(app).edit().remove(RELEASE).remove(SAVED).apply()
                folder(app).deleteRecursively()
            }
        }
    }

    fun auto(context: Context) = prefs(context).getBoolean(AUTO, true)
    fun setAuto(context: Context, on: Boolean) = prefs(context).edit().putBoolean(AUTO, on).apply()

    fun checkDaily(context: Context) {
        val last = prefs(context).getLong(CHECKED, 0)
        if (auto(context) && System.currentTimeMillis() - last > TimeUnit.DAYS.toMillis(1)) check(context, quiet = true)
    }

    /** [quiet]이면 실패해도 알리지 않는다. */
    fun check(context: Context, quiet: Boolean = false) {
        if (step in listOf(Step.CHECKING, Step.DOWNLOADING)) return
        val app = context.applicationContext
        val before = step
        set(Step.CHECKING)
        worker.execute {
            try {
                val found = try {
                    Release.parse(Fetch.text(API))
                } catch (e: HttpException) {
                    if (e.code == 404) null else throw e // 아직 공개한 버전이 없다
                }?.takeIf { it.isNewerThan(version(app)) }
                val edit = prefs(app).edit().putLong(CHECKED, System.currentTimeMillis())
                if (found == null) edit.remove(RELEASE) else edit.putString(RELEASE, found.save())
                edit.apply()
                main.post {
                    release = found
                    set(
                        when {
                            found == null -> Step.LATEST
                            saved(app, found) -> Step.READY
                            else -> Step.AVAILABLE
                        }
                    )
                }
            } catch (e: Exception) {
                main.post { set(before, if (quiet) null else Failure(R.string.error_check, e.message)) }
            }
        }
    }

    fun beginDownload(context: Context) {
        if (release == null || step == Step.DOWNLOADING) return
        percent = 0
        set(Step.DOWNLOADING)
        context.startForegroundService(Intent(context, UpdateService::class.java))
    }

    /** 서비스의 백그라운드 스레드에서 부른다. 검증이 끝난 파일만 Download에 저장한다. 저장했으면 true. */
    fun download(context: Context, release: Release, keepGoing: () -> Boolean, onPercent: (Int) -> Unit): Boolean {
        val part = File(folder(context), fileName(release) + ".part")
        folder(context).mkdirs()
        folder(context).listFiles()?.filter { it != part }?.forEach { it.delete() }
        try {
            var shown = -1
            val complete = Fetch.file(release.apkUrl, part, release.bytes) { have ->
                val now = (have * 100 / release.bytes).toInt().coerceIn(0, 100)
                if (now != shown) {
                    shown = now
                    main.post {
                        percent = now
                        changed()
                    }
                    onPercent(now)
                }
                keepGoing()
            }
            if (!complete) {
                main.post { set(Step.AVAILABLE) }
                return false
            }
            val expected = Release.sum(Fetch.text(release.sumsUrl)) ?: throw IOException("checksum is missing")
            if (Fetch.sha256(part) != expected) {
                part.delete()
                throw IOException("checksum does not match")
            }
            val uri = Folders.save(context, Folder.DOWNLOAD, part, fileName(release), MIME)
            part.delete()
            prefs(context).edit().putString(SAVED, uri.toString()).apply()
            main.post { set(Step.READY) }
            return true
        } catch (e: Exception) {
            main.post { set(Step.AVAILABLE, Failure(R.string.error_app_update, e.message)) }
            return false
        }
    }

    /** 받은 파일을 사용자가 지웠으면 다시 받을 수 있게 한다. */
    fun recheckSaved(context: Context) {
        val found = release ?: return
        if (step == Step.READY && !saved(context, found)) set(Step.AVAILABLE)
    }

    private fun set(value: Step, problem: Failure? = null) {
        step = value
        failure = problem
        changed()
    }

    private fun changed() = listeners.toList().forEach { it() }
}
