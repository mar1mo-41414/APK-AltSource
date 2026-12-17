package sh.markun.apkaltsource.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sh.markun.apkaltsource.BuildConfig
import sh.markun.apkaltsource.MainViewModel
import sh.markun.apkaltsource.data.Installer

@Composable
fun SettingsScreen(vm: MainViewModel) {
    val ctx: Context = LocalContext.current
    Column(
        Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 16.dp).padding(top = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("設定", color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Bold)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Surface1).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("インストール許可", color = Muted, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            val ok = Installer.canInstall(ctx)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (ok) "不明なアプリのインストール: 許可済み" else "不明なアプリのインストール: 未許可",
                    color = Color.White, fontSize = 16.sp, modifier = Modifier.weight(1f))
                if (!ok) PillButton("許可する") { Installer.openUnknownSourcesSettings(ctx) }
            }
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Surface1).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("このアプリについて", color = Muted, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text("APKソース  v${BuildConfig.VERSION_NAME}", color = Color.White, fontSize = 16.sp)
            Text("AltSource形式のソースからAPKを配布・インストールします", color = Muted, fontSize = 14.sp)
        }
    }
}
