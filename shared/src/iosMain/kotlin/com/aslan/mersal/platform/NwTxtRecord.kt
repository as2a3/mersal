package com.aslan.mersal.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.io.IOException
import platform.Network.nw_txt_record_apply
import platform.Network.nw_txt_record_create_dictionary
import platform.Network.nw_txt_record_set_key
import platform.Network.nw_txt_record_t

/** A Bonjour TXT record holding [entries] as UTF-8 (an empty value is stored as a key without value). */
@OptIn(ExperimentalForeignApi::class)
internal fun txtRecordOf(entries: Map<String, String>): nw_txt_record_t {
    val record = nw_txt_record_create_dictionary() ?: throw IOException("nw_txt_record_create_dictionary failed")
    for ((key, value) in entries) {
        val bytes = value.encodeToByteArray().asUByteArray()
        val ok = if (bytes.isEmpty()) {
            nw_txt_record_set_key(record, key, null, 0u)
        } else {
            bytes.usePinned { nw_txt_record_set_key(record, key, it.addressOf(0), bytes.size.convert()) }
        }
        if (!ok) throw IOException("nw_txt_record_set_key($key) failed")
    }
    return record
}

/** The entries of a TXT record, values decoded as UTF-8; a key without a value maps to "". */
@OptIn(ExperimentalForeignApi::class)
internal fun txtRecordToMap(record: nw_txt_record_t): Map<String, String> {
    val map = LinkedHashMap<String, String>()
    nw_txt_record_apply(record) { key, _, value, length ->
        val k = key?.toKString()
        if (k != null) {
            map[k] = if (value == null || length == 0uL) "" else value.readBytes(length.toInt()).decodeToString()
        }
        true
    }
    return map
}
