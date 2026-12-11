package com.aslan.mersal.transfer

import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale

private val formatter = NSDateFormatter().apply {
    locale = NSLocale(localeIdentifier = "en_US_POSIX")
    dateFormat = "yyyy-MM-dd HH-mm-ss"
}

actual fun fileTimestamp(): String = formatter.stringFromDate(NSDate())
