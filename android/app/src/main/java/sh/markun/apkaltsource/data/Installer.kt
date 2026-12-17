package sh.markun.apkaltsource.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withContext
import android.os.Build
import android.os.LocaleList
import java.io.File
import java.util.zip.ZipFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** インストール結果の通知 (Receiver → ViewModel) */
object InstallEvents {
    data class Result(val packageName: String?, val success: Boolean, val message: String?)
    val flow = MutableSharedFlow<Result>(extraBufferCapacity = 16)
}

object Installer {
    private const val ACTION = "sh.markun.apkaltsource.INSTALL_RESULT"

    private val BUNDLE_EXTS = listOf(".xapk", ".apks", ".apkm")

    /** URL が split APK バンドルなら拡張子 (".xapk" 等)、通常の APK なら ".apk" */
    fun bundleExt(url: String): String {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return BUNDLE_EXTS.firstOrNull { path.endsWith(it) } ?: ".apk"
    }

    fun isBundle(url: String) = bundleExt(url) != ".apk"

    fun canInstall(ctx: Context) = ctx.packageManager.canRequestPackageInstalls()

    fun openUnknownSourcesSettings(ctx: Context) {
        ctx.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** APK を cache にダウンロード。progress は 0f..1f (サイズ不明時は -1f) */
    suspend fun download(
        ctx: Context, app: AppItem, progress: (Float) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "apks").apply { mkdirs() }
        val out = File(dir, app.packageName + bundleExt(app.downloadUrl))
        val conn = URL(app.downloadUrl).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 30_000
        try {
            if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: app.size
            val md = MessageDigest.getInstance("SHA-256")
            var done = 0L
            var last = 0L
            conn.inputStream.use { input ->
                out.outputStream().use { os ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        os.write(buf, 0, n)
                        md.update(buf, 0, n)
                        done += n
                        if (done - last > 256 * 1024) {
                            last = done
                            progress(if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else -1f)
                        }
                    }
                }
            }
            app.sha256?.let { expect ->
                val got = md.digest().joinToString("") { "%02x".format(it) }
                if (!got.equals(expect, ignoreCase = true)) {
                    out.delete()
                    error("SHA-256 が一致しません")
                }
            }
            out
        } finally {
            conn.disconnect()
        }
    }

    /**
     * PackageInstaller セッションで APK (またはバンドル) をコミット。結果は InstallReceiver 経由。
     * 戻り値はユーザーに伝えたい注意 (OBB 未対応など)。無ければ null。
     */
    suspend fun install(ctx: Context, file: File, packageName: String): String? = withContext(Dispatchers.IO) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(packageName)
        val id = pi.createSession(params)
        var note: String? = null
        try {
            pi.openSession(id).use { session ->
                if (file.name.endsWith(".apk")) {
                    writeApk(session, "base.apk", file)
                } else {
                    note = writeBundle(ctx, session, file)
                }
                val intent = Intent(ctx, InstallReceiver::class.java).setAction(ACTION)
                val pending = PendingIntent.getBroadcast(
                    ctx, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(pending.intentSender)
            }
        } catch (e: Exception) {
            runCatching { pi.abandonSession(id) }
            throw e
        } finally {
            file.delete() // セッションに書き込み済み (バンドルは大きいので残さない)
        }
        note
    }

    private fun writeApk(session: PackageInstaller.Session, name: String, apk: File) {
        apk.inputStream().use { input ->
            session.openWrite(name, 0, apk.length()).use { os ->
                input.copyTo(os)
                session.fsync(os)
            }
        }
    }

    /** バンドルから端末に合う分割だけを選び、ZIP を展開せずセッションへ流し込む */
    private fun writeBundle(ctx: Context, session: PackageInstaller.Session, bundle: File): String? {
        ZipFile(bundle).use { zip ->
            val names = zip.entries().asSequence().filter { !it.isDirectory }.map { it.name }.toList()
            // bundletool の .apks は SDK 別バリアントがあるので toc.pb で絞る
            val allowed = zip.getEntry("toc.pb")?.let { e ->
                BundleToc.pathsFor(zip.getInputStream(e).use { it.readBytes() }, Build.VERSION.SDK_INT)?.toSet()
            }
            val sel = SplitSelector.select(
                allowed = allowed,
                entries = names,
                abis = Build.SUPPORTED_ABIS.toList(),
                densityDpi = ctx.resources.displayMetrics.densityDpi,
                languages = LocaleList.getDefault().let { l -> (0 until l.size()).map { l.get(it).language } },
            )
            if (sel.entries.isEmpty()) error(sel.warnings.joinToString().ifEmpty { "APKが見つかりません" })
            sel.entries.forEachIndexed { i, name ->
                val e = zip.getEntry(name)
                zip.getInputStream(e).use { input ->
                    session.openWrite("split_$i.apk", 0, e.size).use { os ->
                        input.copyTo(os)
                        session.fsync(os)
                    }
                }
            }
            val notes = sel.warnings.toMutableList()
            if (names.any { it.contains("obb", ignoreCase = true) || it.startsWith("Android/") }) {
                notes += "OBBは未対応のため入りません"
            }
            return notes.joinToString(" / ").ifEmpty { null }
        }
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val pkg = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (confirm != null) context.startActivity(confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> InstallEvents.flow.tryEmit(InstallEvents.Result(pkg, true, null))
            else -> InstallEvents.flow.tryEmit(InstallEvents.Result(pkg, false, msg))
        }
    }
}
