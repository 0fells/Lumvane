package com.lumvane.android.service

internal data class NetworkPreference(val validated: Boolean, val captivePortal: Boolean, val transportRank: Int)

internal fun <T> selectUnderlyingNetwork(candidates: List<Pair<T, NetworkPreference>>, active: T?): T? {
    val validated = candidates.filter { it.second.validated }
    val usable = validated.ifEmpty { candidates.filterNot { it.second.captivePortal }.ifEmpty { candidates } }
    if (active != null && usable.any { it.first == active }) return active
    return usable.minByOrNull { it.second.transportRank }?.first
}
