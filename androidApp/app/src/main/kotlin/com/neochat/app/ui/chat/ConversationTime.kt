package com.neochat.app.ui.chat

import java.time.Instant
import java.time.ZoneId

/** 列表时间戳的四档显示（今天 / 昨天 / 今年 / 更早），与 Windows 端同一分档。 */
internal sealed interface ConversationTime {

    data class Today(val hour: Int, val minute: Int) : ConversationTime

    data object Yesterday : ConversationTime

    data class SameYear(val month: Int, val day: Int) : ConversationTime

    data class Older(val year: Int, val month: Int, val day: Int) : ConversationTime

    companion object {
        fun of(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): ConversationTime {
            val moment = Instant.ofEpochMilli(at).atZone(zone)
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            val day = moment.toLocalDate()
            return when {
                day == today -> Today(moment.hour, moment.minute)
                day == today.minusDays(1) -> Yesterday
                day.year == today.year -> SameYear(day.monthValue, day.dayOfMonth)
                else -> Older(day.year, day.monthValue, day.dayOfMonth)
            }
        }
    }
}
