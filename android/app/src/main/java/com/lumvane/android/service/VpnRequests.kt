package com.lumvane.android.service

import java.util.concurrent.atomic.AtomicLong

internal class VpnRequestGeneration {
    private val generation = AtomicLong()
    fun next(): Long = generation.incrementAndGet()
    fun adopt(request: Long) { generation.accumulateAndGet(request, ::maxOf) }
    fun isCurrent(request: Long): Boolean = generation.get() == request
}

internal val vpnRequests = VpnRequestGeneration()
