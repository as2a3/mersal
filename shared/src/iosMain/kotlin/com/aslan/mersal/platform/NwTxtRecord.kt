package com.aslan.mersal.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.io.IOException
import platform.Foundation.NSLog
import platform.Network.nw_txt_record_apply
import platform.Network.nw_txt_record_create_dictionary
import platform.Network.nw_txt_record_set_key
import platform.Network.nw_txt_record_t

/** A Bonjour TXT record holding [entries] as UTF-8 (an empty value is stored as a key without value). */
internal fun txtRecordOf(entries: Map<String, String>): nw_txt_record_t =
    txtRecordOfBytes(entries.mapValues { (_, v) -> v.encodeToByteArray() })

/** A Bonjour TXT record holding raw [entries] (an empty value is stored as a key without value). */
@OptIn(ExperimentalForeignApi::class)
internal fun txtRecordOfBytes(entries: Map<String, ByteArray>): nw_txt_record_t {
    val record = nw_txt_record_create_dictionary() ?: throw IOException("nw_txt_record_create_dictionary failed")
    for ((key, value) in entries) {
        val bytes = value.asUByteArray()
        val ok = if (bytes.isEmpty()) {
            nw_txt_record_set_key(record, key, null, 0u)
        } else {
            bytes.usePinned { nw_txt_record_set_key(record, key, it.addressOf(0), bytes.size.convert()) }
        }
        if (!ok) throw IOException("nw_txt_record_set_key($key) failed")
    }
    return record
}

/**
 * The entries of a TXT record (untrusted: it comes off the LAN), values decoded as UTF-8 with
 * malformed bytes replaced; a key without a value maps to "". An entry that cannot be read is
 * skipped: nothing may escape the C callback, which would abort the process.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun txtRecordToMap(record: nw_txt_record_t): Map<String, String> {
    val map = LinkedHashMap<String, String>()
    nw_txt_record_apply(record) { key, _, value, length ->
        try {
            val k = key?.toKString()
            if (k != null) {
                map[k] = if (value == null || length == 0uL) "" else value.readBytes(length.toInt()).decodeToString()
            }
        } catch (e: Throwable) {
            nwLog("skipping unreadable TXT entry: $e")
        }
        true
    }
    return map
}

/** Logs a Network.framework-side problem that is handled (not thrown). */
internal fun nwLog(message: String) {
    // No varargs: a Kotlin String passed for %@ is not an NSString and crashes NSLog. Escape it instead.
    NSLog("Mersal: " + message.replace("%", "%%"))
}
