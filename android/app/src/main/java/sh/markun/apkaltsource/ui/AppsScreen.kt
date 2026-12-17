package sh.markun.apkaltsource.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sh.markun.apkaltsource.MainViewModel

/** インストール済み(ソース由来)アプリ。更新ありを上に */
@Composable
fun AppsScreen(vm: MainViewModel) {
    val apps = vm.sources.flatMap { it.source?.apps.orEmpty() }
        .distinctBy { it.packageName }
        .filter { vm.installed.containsKey(it.packageName) }
        .sortedWith(compareByDescending<sh.markun.apkaltsource.data.AppItem> { vm.isUpdatable(it) }.thenBy { it.name.lowercase() })

    LazyColumn(
        Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 130.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Text("アプリ", color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Bold) }
        if (apps.isEmpty()) item { Text("ソースからインストールしたアプリはまだありません", color = Muted) }
        items(apps, key = { it.packageName }) { app ->
            AppCard(
                app, if (vm.isUpdatable(app)) AppAction.Update else AppAction.Open,
                vm.busy[app.packageName], { vm.install(app) }, { vm.open(app) },
            )
        }
    }
}
