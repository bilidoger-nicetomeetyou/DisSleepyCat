package com.example.dissleepycat

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform
