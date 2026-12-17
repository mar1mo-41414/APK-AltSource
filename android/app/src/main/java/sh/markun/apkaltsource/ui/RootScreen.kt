package sh.markun.apkaltsource.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import sh.markun.apkaltsource.MainViewModel

private enum class Tab(val label: String, val icon: ImageVector) {
    Sources("ソース", Icons.Default.LibraryBooks),
    Apps("アプリ", Icons.Default.Layers),
    Settings("設定", Icons.Default.Settings),
}

@Composable
fun RootScreen(vm: MainViewModel) {
    var tab by remember { mutableStateOf(Tab.Sources) }
    var showAdd by remember { mutableStateOf(false) }
    val snack = remember { SnackbarHostState() }

    LaunchedEffect(vm.message) {
        vm.message?.let { snack.showSnackbar(it); vm.consumeMessage() }
    }

    Box(Modifier.fillMaxSize().background(Bg)) {
        when (tab) {
            Tab.Sources -> SourcesScreen(vm) { showAdd = true }
            Tab.Apps -> AppsScreen(vm)
            Tab.Settings -> SettingsScreen(vm)
        }
        // フローティングのピル型タブバー
        NavigationBar(
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp).clip(RoundedCornerShape(36.dp)).height(76.dp),
            containerColor = Surface1.copy(alpha = 0.96f),
            windowInsets = WindowInsets(0),
        ) {
            Tab.entries.forEach { t ->
                NavigationBarItem(
                    selected = tab == t, onClick = { tab = t },
                    icon = { Icon(t.icon, t.label) }, label = { Text(t.label) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = Accent, selectedTextColor = Accent,
                        unselectedIconColor = Color.White, unselectedTextColor = Color.White,
                        indicatorColor = Surface2,
                    ),
                )
            }
        }
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 110.dp))
        if (showAdd) AddSourceSheet(vm) { showAdd = false }
    }
}
