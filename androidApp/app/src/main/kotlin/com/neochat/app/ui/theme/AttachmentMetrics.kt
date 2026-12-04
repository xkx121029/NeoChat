package com.neochat.app.ui.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 附件相关的尺寸。刻度沿用 §1.8 的 4dp 网格：chip 与缩略图是新组件，
 * 数值集中在这里，业务代码里不出现裸 dp（与 `Tokens.kt` 同一口径）。
 */
public object AttachmentMetrics {

    /** 回形针与发送键同 36 的点击区。 */
    public val attachKey: Dp = Metrics.composerKey

    /** 回形针图标。 */
    public val attachIcon: Dp = Metrics.sendIcon

    /** chip 高度：26 让 8sp 文字上下各留 4dp。 */
    public val chipHeight: Dp = 26.dp

    public val chipPaddingH: Dp = Space.sm

    public val chipIcon: Dp = 14.dp

    /** 去掉叉的可点区。 */
    public val chipRemoveKey: Dp = 18.dp

    public val chipRemoveIcon: Dp = 12.dp

    /** 文件名在 chip 里的最大宽度：再长就省略，避免把输入框顶出去。 */
    public val chipNameMax: Dp = 168.dp

    /** chips 行与输入行之间的间距。 */
    public val chipsGap: Dp = 6.dp

    /** 气泡里的缩略图。 */
    public val thumbnail: Dp = 120.dp

    public val thumbnailGap: Dp = 6.dp

    /** 附件行（文件名 + 大小）之间的间距。 */
    public val rowGap: Dp = 4.dp

    /** 失败态 chip 的描边加粗一档，和可发状态的发丝线区分开。 */
    public val failedStroke: Dp = 1.dp
}
