package sh.markun.apkaltsource.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sh.markun.apkaltsource.MainViewModel
import sh.markun.apkaltsource.data.SourceEntry

@Composable
fun SourcesScreen(vm: MainViewModel, onAdd: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val anyLoading = vm.sources.any { it.loading }

    LazyColumn(
        Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 130.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                CircleIconButton(Icons.Default.Refresh, "更新") { vm.refreshAll() }
                CircleIconButton(Icons.Default.Add, "ソースを追加", onAdd)
            }
        }
        item { Text("ソース", color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp)) }
        if (anyLoading) item { LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent) }
        item { SearchField(query) { query = it } }

        if (vm.sources.isEmpty()) {
            item { Text("右上の + からソースを追加してください", color = Muted, modifier = Modifier.padding(top = 24.dp)) }
        }
        vm.sources.forEach { entry ->
            val open = vm.expanded[entry.url] ?: true
            item(key = "h:${entry.url}") { SourceHeader(entry, open, vm) }
            if (open) {
                entry.error?.let { err ->
                    item(key = "e:${entry.url}") { Text("取得失敗: $err", color = Danger, fontSize = 14.sp) }
                }
                val apps = entry.source?.apps.orEmpty().filter {
                    query.isBlank() || it.name.contains(query, true) || it.packageName.contains(query, true)
                }
                items(apps, key = { "a:${entry.url}:${it.packageName}" }) { app ->
                    // ソース画面は常に「インストール」。インストール済みなら上書き更新になる
                    AppCard(
                        app = app,
                        action = AppAction.Install,
                        busy = vm.busy[app.packageName],
                        onInstall = { vm.install(app) },
                        onOpen = { vm.open(app) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).background(Surface1).padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.Search, null, tint = Muted)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text("検索", color = Muted, fontSize = 18.sp)
            BasicTextField(
                value, onChange, singleLine = true,
                textStyle = TextStyle(color = Color.White, fontSize = 18.sp),
                cursorBrush = SolidColor(Accent), modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SourceHeader(entry: SourceEntry, open: Boolean, vm: MainViewModel) {
    var menu by remember { mutableStateOf(false) }
    val src = entry.source
    Column {
        Row(Modifier.fillMaxWidth().clickable { vm.expanded[entry.url] = !open }, verticalAlignment = Alignment.CenterVertically) {
            Icon(if (open) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowRight, null, tint = Muted)
            Spacer(Modifier.width(8.dp))
            IconBox(src?.iconUrl, 40, 10, src?.name ?: entry.url)
            Spacer(Modifier.width(12.dp))
            Text(src?.name ?: entry.url, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreHoriz, "メニュー", tint = Muted) }
                DropdownMenu(menu, { menu = false }, containerColor = Surface1) {
                    DropdownMenuItem(
                        text = { Text("更新", color = Color.White) },
                        leadingIcon = { Icon(Icons.Default.Refresh, null, tint = Color.White) },
                        onClick = { menu = false; vm.refresh(entry.url) },
                    )
                    DropdownMenuItem(
                        text = { Text("ソースを削除", color = Danger) },
                        leadingIcon = { Icon(Icons.Default.Delete, null, tint = Danger) },
                        onClick = { menu = false; vm.removeSource(entry.url) },
                    )
                }
            }
        }
        if (!src?.subtitle.isNullOrBlank()) Text(src!!.subtitle, color = Muted, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
    }
}
