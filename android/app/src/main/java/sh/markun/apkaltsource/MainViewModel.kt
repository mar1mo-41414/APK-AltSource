package sh.markun.apkaltsource

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import sh.markun.apkaltsource.data.AppItem
import sh.markun.apkaltsource.data.InstallEvents
import sh.markun.apkaltsource.data.Installer
import sh.markun.apkaltsource.data.SourceEntry
import sh.markun.apkaltsource.data.SourceRepository

/** 個々のアプリのインストール処理状態 */
sealed interface Busy {
    /** progress<0 は不定 */
    data class Downloading(val progress: Float) : Busy
    data object Installing : Busy
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = SourceRepository(app)

    val sources = mutableStateListOf<SourceEntry>()
    val expanded = mutableStateMapOf<String, Boolean>()
    val busy = mutableStateMapOf<String, Busy>()
    /** packageName -> versionCode (インストール済みのみ) */
    val installed = mutableStateMapOf<String, Long>()
    var message by mutableStateOf<String?>(null)

    init {
        repo.urls().forEach { sources += SourceEntry(it, repo.cached(it)) }
        refreshInstalled()
        refreshAll()
        viewModelScope.launch {
            InstallEvents.flow.collect { r ->
                r.packageName?.let { busy.remove(it) }
                if (!r.success && r.message != null && r.message != "Install canceled") message = "インストール失敗: ${r.message}"
                busy.clear()
                refreshInstalled()
            }
        }
    }

    // ---- sources ----
    private fun update(url: String, f: (SourceEntry) -> SourceEntry) {
        val i = sources.indexOfFirst { it.url == url }
        if (i >= 0) sources[i] = f(sources[i])
    }

    fun refresh(url: String) {
        update(url) { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            runCatching { repo.fetch(url) }
                .onSuccess { s -> update(url) { it.copy(source = s, loading = false, error = null) } }
                .onFailure { e -> update(url) { it.copy(loading = false, error = e.message ?: e.javaClass.simpleName) } }
        }
    }

    fun refreshAll() {
        viewModelScope.launch {
            sources.map { it.url }.map { async { refresh(it) } }.awaitAll()
        }
        refreshInstalled()
    }

    fun addSource(raw: String): Boolean {
        val url = raw.trim()
        if (!(url.startsWith("http://") || url.startsWith("https://"))) {
            message = "http:// か https:// で始まるURLを入力してください"
            return false
        }
        if (sources.any { it.url == url }) {
            message = "既に追加されています"
            return false
        }
        sources += SourceEntry(url)
        repo.saveUrls(sources.map { it.url })
        refresh(url)
        return true
    }

    fun removeSource(url: String) {
        sources.removeAll { it.url == url }
        repo.saveUrls(sources.map { it.url })
        repo.forget(url)
    }

    // ---- installed state ----
    fun refreshInstalled() {
        val pm = getApplication<Application>().packageManager
        val pkgs = sources.flatMap { it.source?.apps.orEmpty() }.map { it.packageName }.toSet()
        installed.clear()
        for (p in pkgs) {
            runCatching { pm.getPackageInfo(p, 0) }.onSuccess { installed[p] = it.longVersionCode }
        }
    }

    fun isUpdatable(a: AppItem): Boolean {
        val cur = installed[a.packageName] ?: return false
        return a.versionCode > cur
    }

    fun open(a: AppItem) {
        val ctx = getApplication<Application>()
        ctx.packageManager.getLaunchIntentForPackage(a.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { ctx.startActivity(it) }
            ?: run { message = "起動できません" }
    }

    // ---- install ----
    fun install(a: AppItem) {
        val ctx = getApplication<Application>()
        if (!Installer.canInstall(ctx)) {
            message = "「不明なアプリのインストール」を許可してください"
            Installer.openUnknownSourcesSettings(ctx)
            return
        }
        if (busy.containsKey(a.packageName)) return
        busy[a.packageName] = Busy.Downloading(0f)
        viewModelScope.launch {
            runCatching {
                val f = Installer.download(ctx, a) { p -> busy[a.packageName] = Busy.Downloading(p) }
                busy[a.packageName] = Busy.Installing
                Installer.install(ctx, f, a.packageName)
            }.onSuccess { note ->
                if (note != null) message = "${a.name}: $note"
            }.onFailure {
                busy.remove(a.packageName)
                message = "${a.name}: ${it.message ?: it.javaClass.simpleName}"
            }
        }
    }

    fun consumeMessage() { message = null }
}
