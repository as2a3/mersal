package com.aslan.mersal

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform
