package com.aslan.mersal.node

import com.aslan.mersal.trust.TextStorage

/**
 * Storage a [NodeMode.SendOnly] node reads but never writes. [write] is a bug and throws without
 * touching [delegate]. A read that fails (e.g. an I/O error) is passed to [onReadError] and reads as
 * missing, so the state loads as empty or default; unparsable contents are handled by the reader.
 */
internal class ReadOnlyTextStorage(
    private val delegate: TextStorage,
    private val onReadError: (Exception) -> Unit,
) : TextStorage {
    override fun read(): String? = try {
        delegate.read()
    } catch (e: Exception) {
        onReadError(e)
        null
    }

    override fun write(text: String) = throw IllegalStateException("State is read-only in send-only mode")
}
