package com.screenask.overlay

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.screenask.data.HistoryRepository
import com.screenask.data.db.ChatSessionEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 平铺排开的历史记录面板：
 * - 所有已保存卡片以 2 列网格排开，点击任意一张即刻还原原图与全部多轮解答；
 * - 点击删除图标先弹出卡片内二次确认层（不使用系统 AlertDialog，杜绝悬浮窗 BadTokenException），防止触屏或手写笔滚动时误删错题记录。
 */
@Composable
internal fun HistoryGalleryPanel(
    sessions: List<ChatSessionEntity>,
    activeSessionId: Long?,
    historyRepository: HistoryRepository,
    pendingDeleteSession: ChatSessionEntity?,
    onSelectSession: (ChatSessionEntity) -> Unit,
    onRequestDeleteSession: (ChatSessionEntity) -> Unit,
    onConfirmDeleteSession: (ChatSessionEntity) -> Unit,
    onDismissDeleteConfirm: () -> Unit,
    onNewCard: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier) {
        if (sessions.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(20.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "还没有保存的历史记录",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "每次框选提问或追问后都会自动保存，之后点这里就能平铺看到所有卡片。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(14.dp))
                Button(onClick = onNewCard) {
                    Text("+ 新建悬浮卡片")
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(10.dp),
                contentPadding = PaddingValues(bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(sessions, key = { it.id }) { session ->
                    HistorySessionGridCard(
                        session = session,
                        isCurrent = session.id == activeSessionId,
                        historyRepository = historyRepository,
                        onSelect = { onSelectSession(session) },
                        onRequestDelete = { onRequestDeleteSession(session) }
                    )
                }
            }
        }

        // 卡片内删除确认遮罩（避免单点误删，且兼容 WindowManager 悬浮窗无 BadTokenException）
        if (pendingDeleteSession != null) {
            DeleteHistoryConfirmOverlay(
                session = pendingDeleteSession,
                onConfirm = { onConfirmDeleteSession(pendingDeleteSession) },
                onCancel = onDismissDeleteConfirm
            )
        }
    }
}

@Composable
private fun HistorySessionGridCard(
    session: ChatSessionEntity,
    isCurrent: Boolean,
    historyRepository: HistoryRepository,
    onSelect: () -> Unit,
    onRequestDelete: () -> Unit
) {
    var thumbState by remember(session.imagePath) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(session.imagePath) {
        thumbState = if (session.imagePath.isNotBlank()) {
            historyRepository
                .loadThumbnail(session.imagePath, maxDimPx = 320)
                ?.asImageBitmap()
        } else {
            null
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onSelect() },
        shape = RoundedCornerShape(12.dp),
        color = if (isCurrent) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        },
        border = BorderStroke(
            width = if (isCurrent) 1.5.dp else 1.dp,
            color = if (isCurrent) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(72.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF161A22)),
                contentAlignment = Alignment.Center
            ) {
                val thumb = thumbState
                if (thumb != null) {
                    Image(
                        bitmap = thumb,
                        contentDescription = "历史题图",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Text(
                        text = if (session.imagePath.isNotBlank()) "题图加载中…" else "纯文字对话",
                        color = Color(0xFFB5C0D4),
                        fontSize = 11.sp
                    )
                }

                // 右上角删除按钮（触发二次确认）
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .size(24.dp)
                        .clickable { onRequestDelete() },
                    shape = CircleShape,
                    color = Color(0xAA000000)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "删除记录",
                            tint = Color.White,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }

                if (isCurrent) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(4.dp),
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.primary
                    ) {
                        Text(
                            text = "当前",
                            color = MaterialTheme.colorScheme.onPrimary,
                            fontSize = 10.sp,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
            }

            Text(
                text = session.title.ifBlank { "题目对话" },
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            if (session.previewSnippet.isNotBlank()) {
                Text(
                    text = session.previewSnippet,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${session.turnCount} 轮",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = formatHistoryShortTime(session.updatedAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun DeleteHistoryConfirmOverlay(
    session: ChatSessionEntity,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .clickable { onCancel() }
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = false) {},
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 8.dp,
            shadowElevation = 12.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "确认删除这条历史记录？",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "「${session.title.ifBlank { "题目对话" }}」（共 ${session.turnCount} 轮）删除后，保存的题图与全部多轮解答将无法恢复。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(onClick = onCancel) {
                        Text("取消", fontSize = 12.5.sp)
                    }
                    Spacer(modifier = Modifier.size(10.dp))
                    Button(
                        onClick = onConfirm,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        )
                    ) {
                        Text("确认删除", fontSize = 12.5.sp)
                    }
                }
            }
        }
    }
}

private fun formatHistoryShortTime(timestampMs: Long): String {
    val formatter = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
    return formatter.format(Date(timestampMs))
}
