package com.aslan.mersal.transfer

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm-ss", Locale.ROOT)

actual fun fileTimestamp(): String = LocalDateTime.now().format(formatter)
