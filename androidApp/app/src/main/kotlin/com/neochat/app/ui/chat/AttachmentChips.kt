@file:Suppress("FunctionNaming")

package com.neochat.app.ui.chat

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.neochat.app.R
import com.neochat.app.attachment.AttachmentKind
import com.neochat.app.attachment.AttachmentLimits
import com.neochat.app.attachment.AttachmentRejection
import com.neochat.app.attachment.formatByteSize
import com.neochat.app.chat.AttachmentStatus
import com.neochat.app.chat.ChatAttachmentUi
import com.neochat.app.ui.theme.AttachmentMetrics
import com.neochat.app.ui.theme.LocalNeoColors
import com.neochat.app.ui.theme.Metrics
import com.neochat.app.ui.theme.Radii
import com.neochat.app.ui.theme.Space
import com.neochat.app.ui.theme.Stroke
import com.neochat.app.ui.theme.TypeScale
import com.neochat.app.ui.theme.neoStyle
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 输入栏里的待发 chip：文件名 + 大小（抽取中显示页进度，失败显示原因）+ 删除叉。
 * 横向滚动而不是换行：chip 高度固定，输入框不被撑高。
 */
@Composable
internal fun AttachmentChips(
    attachments: List<ChatAttachmentUi>,
    onRemove: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        attachments.forEach { attachment -> Chip(attachment = attachment, onRemove = onRemove) }
    }
}

@Composable
private fun Chip(attachment: ChatAttachmentUi, onRemove: (Long) -> Unit) {
    val colors = LocalNeoColors.current
    val failed = attachment.status == AttachmentStatus.FAILED
    Surface(
        shape = RoundedCornerShape(Radii.md),
        color = colors.pillFill,
        border = BorderStroke(
            if (failed) AttachmentMetrics.failedStroke else Stroke.hairline,
            if (failed) colors.danger else colors.pillHairline,
        ),
        modifier = Modifier.height(AttachmentMetrics.chipHeight),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = AttachmentMetrics.chipPaddingH, end = Space.xxs),
        ) {
            Icon(
                painter = painterResource(iconOf(attachment.kind)),
                contentDescription = null,
                modifier = Modifier.size(AttachmentMetrics.chipIcon),
                tint = if (failed) colors.danger else colors.inkMuted,
            )
            Spacer(Modifier.width(Space.xs))
            Text(
                text = attachment.name,
                style = neoStyle(TypeScale.labelSmall).copy(color = colors.ink),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = AttachmentMetrics.chipNameMax),
            )
            Spacer(Modifier.width(Space.xs))
            Text(
                text = chipDetail(attachment),
                style = neoStyle(TypeScale.labelSmall).copy(color = if (failed) colors.danger else colors.inkFaint),
                maxLines = 1,
            )
            Spacer(Modifier.width(Space.xxs))
            Box(
                modifier = Modifier
                    .size(AttachmentMetrics.chipRemoveKey)
                    .clickableNoRipple { onRemove(attachment.id) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_close),
                    contentDescription = stringResource(R.string.attachment_remove),
                    modifier = Modifier.size(AttachmentMetrics.chipRemoveIcon),
                    tint = colors.inkMuted,
                )
            }
        }
    }
}

/** chip 右侧那截小字：读数中 / 第几页 / 大小 / 失败原因。 */
@Composable
private fun chipDetail(attachment: ChatAttachmentUi): String = when (attachment.status) {
    AttachmentStatus.READING -> stringResource(R.string.attachment_reading)
    AttachmentStatus.EXTRACTING -> stringResource(R.string.attachment_extracting, attachment.progress, attachment.total)
    AttachmentStatus.FAILED -> rejectionText(attachment.rejection, attachment.kind)
    AttachmentStatus.READY -> formatByteSize(attachment.sizeBytes)
}

@Composable
private fun rejectionText(reason: AttachmentRejection?, kind: AttachmentKind): String = when (reason) {
    AttachmentRejection.TOO_LARGE -> stringResource(
        R.string.attachment_failed_too_large,
        formatByteSize(AttachmentLimits.of(kind)),
    )
    AttachmentRejection.UNSUPPORTED -> stringResource(R.string.attachment_failed_unsupported)
    AttachmentRejection.EMPTY -> stringResource(R.string.attachment_failed_empty)
    AttachmentRejection.NOT_UTF8 -> stringResource(R.string.attachment_failed_encoding)
    AttachmentRejection.PDF_NO_TEXT -> stringResource(R.string.attachment_failed_pdf_no_text)
    AttachmentRejection.PDF_BROKEN -> stringResource(R.string.attachment_failed_pdf_broken)
    AttachmentRejection.IO_FAILED, null -> stringResource(R.string.attachment_failed_io)
}

/**
 * 消息气泡里的附件：图片走缩略图，其余文件走"文件名 · 大小（· 页数）"一行。
 * 图片按目标像素二分采样（`inSampleSize`），一张 10 MiB 的原图不会整张解到内存里。
 */
@Composable
internal fun MessageAttachments(attachments: List<ChatAttachmentUi>, modifier: Modifier = Modifier) {
    if (attachments.isEmpty()) return
    val images = attachments.filter { it.kind == AttachmentKind.IMAGE }
    val files = attachments.filterNot { it.kind == AttachmentKind.IMAGE }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(AttachmentMetrics.thumbnailGap)) {
        if (images.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(AttachmentMetrics.thumbnailGap)) {
                images.forEach { attachment -> Thumbnail(attachment) }
            }
        }
        files.forEach { attachment -> FileRow(attachment) }
    }
}

@Composable
private fun Thumbnail(attachment: ChatAttachmentUi) {
    val colors = LocalNeoColors.current
    val context = LocalContext.current
    val targetPx = with(LocalDensity.current) { AttachmentMetrics.thumbnail.roundToPx() }
    val bitmap by produceState<Bitmap?>(initialValue = null, attachment.localPath, targetPx) {
        value = withContext(Dispatchers.IO) {
            runCatching { decodeThumbnail(File(context.filesDir, attachment.localPath), targetPx) }.getOrNull()
        }
    }
    val shape = RoundedCornerShape(Radii.md)
    val decoded = bitmap
    if (decoded == null) {
        Box(
            modifier = Modifier
                .size(AttachmentMetrics.thumbnail)
                .clip(shape)
                .background(colors.raisedSurface),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_image),
                contentDescription = attachment.name,
                modifier = Modifier.size(Metrics.sendIcon),
                tint = colors.inkFaint,
            )
        }
    } else {
        Image(
            bitmap = decoded.asImageBitmap(),
            contentDescription = attachment.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(AttachmentMetrics.thumbnail)
                .clip(shape),
        )
    }
}

@Composable
private fun FileRow(attachment: ChatAttachmentUi) {
    val colors = LocalNeoColors.current
    Surface(
        shape = RoundedCornerShape(Radii.md),
        color = colors.pillFill,
        border = BorderStroke(Stroke.hairline, colors.pillHairline),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = Space.sm, vertical = Space.xs),
        ) {
            Icon(
                painter = painterResource(iconOf(attachment.kind)),
                contentDescription = null,
                modifier = Modifier.size(AttachmentMetrics.chipIcon),
                tint = colors.inkMuted,
            )
            Spacer(Modifier.width(Space.xs))
            Text(
                text = stringResource(R.string.attachment_name_label, attachment.name),
                style = neoStyle(TypeScale.labelSmall).copy(color = colors.ink),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = AttachmentMetrics.chipNameMax),
            )
            Spacer(Modifier.width(Space.xs))
            Text(
                text = fileMeta(attachment),
                style = neoStyle(TypeScale.labelSmall).copy(color = colors.inkFaint),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun fileMeta(attachment: ChatAttachmentUi): String {
    val size = formatByteSize(attachment.sizeBytes)
    val pages = attachment.pageCount ?: return size
    return size + stringResource(R.string.attachment_meta_separator) + stringResource(R.string.attachment_pages, pages)
}

private fun iconOf(kind: AttachmentKind): Int = when (kind) {
    AttachmentKind.IMAGE -> R.drawable.ic_image
    AttachmentKind.PDF, AttachmentKind.DOC, AttachmentKind.TEXT, AttachmentKind.CODE -> R.drawable.ic_file
    AttachmentKind.OTHER -> R.drawable.ic_file
}

/** 只解码到缩略图需要的分辨率：先读尺寸，再按 2 的幂降采样。 */
private fun decodeThumbnail(file: File, targetPx: Int): Bitmap? {
    if (!file.isFile) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= targetPx && bounds.outHeight / (sample * 2) >= targetPx) sample *= 2
    return BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
}
