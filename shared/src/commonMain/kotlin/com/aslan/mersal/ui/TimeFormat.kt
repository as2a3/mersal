package com.aslan.mersal.ui

/** [epochMillis] as a short local time of day ("18:42" or "6:42 PM", as the device is set up). */
expect fun formatTimeOfDay(epochMillis: Long): String
