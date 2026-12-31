package dev.wkim.dama

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import dev.wkim.dama.core.Fetch
import dev.wkim.dama.core.HttpException
import dev.wkim.dama.core.Release
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 앱 업데이트 상태. 값은 메인 스레드에서만 바꾼다. */
object Updates {
    enum class Step { IDLE, CHECKING, LATEST, AVAILABLE, DOWNLOADING, READY, INSTALLING }

    private const val API = "https://api.github.com/repos/williamEKim/dama/releases/latest"
    private const val RELEASE = "release"
    private const val CHECKED = "checkedAt"
    private const val AUTO = "auto"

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
    fun file(context: Context, release: Release) = File(folder(context), "dama-${release.version}.apk")

    fun version(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    /** 앱이 켜질 때 지난번에 찾은 새 버전을 되살린다. 이미 설치했으면 받은 파일을 지운다. */
    fun start(context: Context) {
        val saved = prefs(context).getString(RELEASE, null)?.let { runCatching { Release.load(it) }.getOrNull() }
        if (saved != null && saved.isNewerThan(version(context))) {
            release = saved
            step = if (file(context, saved).exists()) Step.READY else Step.AVAILABLE
        } else {
            prefs(context).edit().remove(RELEASE).apply()
            folder(context).deleteRecursively()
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
        if (step in listOf(Step.CHECKING, Step.DOWNLOADING, Step.INSTALLING)) return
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
                            file(app, found).exists() -> Step.READY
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

    /** 서비스의 백그라운드 스레드에서 부른다. 검증까지 끝나야 .apk 이름이 된다. */
    fun download(context: Context, release: Release, keepGoing: () -> Boolean, onPercent: (Int) -> Unit) {
        val done = file(context, release)
        val part = File(done.path + ".part")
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
                return
            }
            val expected = Release.sum(Fetch.text(release.sumsUrl)) ?: throw IOException("checksum is missing")
            if (Fetch.sha256(part) != expected) {
                part.delete()
                throw IOException("checksum does not match")
            }
            if (!part.renameTo(done)) throw IOException("cannot keep the downloaded file")
            main.post { set(Step.READY) }
        } catch (e: Exception) {
            main.post { set(Step.AVAILABLE, Failure(R.string.error_app_update, e.message)) }
        }
    }

    /** 받은 APK를 시스템 설치 관리자에 넘긴다. 서명이 다르면 시스템이 거부한다. */
    fun install(context: Context) {
        val app = context.applicationContext
        val apk = release?.let { file(app, it) } ?: return
        if (step == Step.INSTALLING) return
        if (!apk.exists()) {
            set(Step.AVAILABLE)
            return
        }
        set(Step.INSTALLING)
        worker.execute {
            try {
                val installer = app.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(app.packageName)
                params.setSize(apk.length())
                val id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    session.openWrite("dama", 0, apk.length()).use { out ->
                        apk.inputStream().use { it.copyTo(out, 1 shl 16) }
                        session.fsync(out)
                    }
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    val result = PendingIntent.getBroadcast(app, id, Intent(app, InstallReceiver::class.java), flags)
                    session.commit(result.intentSender)
                }
            } catch (e: Exception) {
                main.post { set(Step.READY, Failure(R.string.error_install, e.message)) }
            }
        }
    }

    fun installEnded(message: String?) = set(Step.READY, message?.let { Failure(R.string.error_install, it) })

    private fun set(value: Step, problem: Failure? = null) {
        step = value
        failure = problem
        changed()
    }

    private fun changed() = listeners.toList().forEach { it() }
}

/** 설치 관리자의 응답을 받는다. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm == null) Updates.installEnded("no confirmation screen")
                else context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updates.installEnded(null)
            else -> Updates.installEnded(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unknown")
        }
    }
}
