package com.example.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object PersianFormatter {
    private val persianDigits = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')

    fun toPersianDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            if (ch in '0'..'9') {
                sb.append(persianDigits[ch - '0'])
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun toPersianDigits(number: Int): String = toPersianDigits(number.toString())

    fun formatRelativeTime(epochMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (epochMs <= 0L) return "تازه"
        val diffMs = (nowMs - epochMs).coerceAtLeast(0L)
        val minutes = diffMs / 60_000L
        val hours = minutes / 60L
        val days = hours / 24L

        return when {
            minutes < 2 -> "لحظاتی پیش"
            minutes < 60 -> "${toPersianDigits(minutes.toInt())} دقیقه پیش"
            hours < 24 -> "${toPersianDigits(hours.toInt())} ساعت پیش"
            days == 1L -> "دیروز"
            days < 7 -> "${toPersianDigits(days.toInt())} روز پیش"
            else -> {
                val sdf = SimpleDateFormat("yyyy/MM/dd", Locale.US)
                toPersianDigits(sdf.format(Date(epochMs)))
            }
        }
    }

    fun formatClockTime(epochMs: Long): String {
        val sdf = SimpleDateFormat("HH:mm", Locale.US)
        return toPersianDigits(sdf.format(Date(epochMs)))
    }
}
