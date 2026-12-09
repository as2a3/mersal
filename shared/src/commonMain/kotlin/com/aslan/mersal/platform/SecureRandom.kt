package com.aslan.mersal.platform

/** Cryptographically secure random bytes. Throws on failure. */
expect fun secureRandomBytes(size: Int): ByteArray
