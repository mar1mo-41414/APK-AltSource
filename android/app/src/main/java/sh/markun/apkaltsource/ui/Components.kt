package sh.markun.apkaltsource.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import sh.markun.apkaltsource.Busy
import sh.markun.apkaltsource.data.AppItem

@Composable
fun CircleIconButton(icon: ImageVector, desc: String, onClick: () -> Unit) {
    Box(
        Modifier.size(52.dp).clip(CircleShape).background(Surface1).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, desc, tint = Color.White) }
}

@Composable
fun IconBox(url: String?, size: Int, corner: Int, fallback: String) {
    val shape = RoundedCornerShape(corner.dp)
    // 頭文字を下に敷き、画像が読めた時だけ上に重なる (適応型XMLアイコンのみのAPKは404になるため)
    Box(Modifier.size(size.dp).clip(shape).background(Surface2), contentAlignment = Alignment.Center) {
        Text(fallback.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size / 2.5).sp)
        if (url != null) {
            AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

enum class AppAction { Install, Update, Open }

@Composable
fun AppCard(
    app: AppItem, action: AppAction, busy: Busy?,
    onInstall: () -> Unit, onOpen: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(CardBlue).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBox(app.iconUrl, 64, 16, app.name)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(app.name, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${app.version} • ${app.packageName}", color = CardBlueText, fontSize = 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(app.packageName, color = CardBlueText, fontSize = 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        PillButton(
            label = when (busy) {
                is Busy.Downloading -> if (busy.progress >= 0) "${(busy.progress * 100).toInt()}%" else "…"
                Busy.Installing -> "処理中"
                null -> when (action) { AppAction.Install -> "インストール"; AppAction.Update -> "更新"; AppAction.Open -> "開く" }
            },
            enabled = busy == null,
            onClick = if (action == AppAction.Open) onOpen else onInstall,
        )
    }
}

@Composable
fun PillButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(if (enabled) Accent else Accent.copy(alpha = 0.5f))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
}
