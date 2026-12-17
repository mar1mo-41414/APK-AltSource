package sh.markun.apkaltsource.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sh.markun.apkaltsource.MainViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddSourceSheet(vm: MainViewModel, onDismiss: () -> Unit) {
    var url by remember { mutableStateOf("") }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1C1D1F),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp).navigationBarsPadding().imePadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.clip(RoundedCornerShape(50)).background(Surface2).padding(horizontal = 20.dp, vertical = 14.dp)
                .let { it }, contentAlignment = Alignment.Center) {
                Text("閉じる", color = Color.White, fontSize = 18.sp, modifier = Modifier.clickableNoRipple(onDismiss))
            }
            Text("ソースを追加", color = Color.White, fontSize = 36.sp, fontWeight = FontWeight.Bold)

            Text("現在のソース", color = Muted, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 12.dp))
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Surface2).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (vm.sources.isEmpty()) Text("まだありません", color = Muted)
                vm.sources.forEach { e ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconBox(e.source?.iconUrl, 40, 10, e.source?.name ?: e.url)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(e.source?.name ?: "(未取得)", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Medium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(e.url, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            Text("手動で追加", color = Muted, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 12.dp, top = 8.dp))
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Surface2).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.padding(horizontal = 6.dp, vertical = 6.dp)) {
                    if (url.isEmpty()) Text("https://example.com/source.json", color = Muted, fontSize = 18.sp)
                    BasicTextField(
                        url, { url = it }, singleLine = true,
                        textStyle = TextStyle(color = Color.White, fontSize = 18.sp),
                        cursorBrush = SolidColor(Accent),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                val ok = url.isNotBlank()
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(50))
                        .background(if (ok) Accent else Color(0xFF444446)).padding(vertical = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("ソースを追加", color = if (ok) Color.White else Muted, fontSize = 18.sp,
                        modifier = Modifier.clickableNoRipple { if (ok && vm.addSource(url)) { url = ""; onDismiss() } })
                }
            }
        }
    }
}
