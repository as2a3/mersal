package com.aslan.mersal.ui

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val formatter = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)

actual fun formatTimeOfDay(epochMillis: Long): String =
    formatter.withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(epochMillis))
