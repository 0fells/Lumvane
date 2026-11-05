package com.lumvane.android.service

import android.content.pm.PackageManager

internal fun applyApplicationFilter(
    packages: List<String>,
    add: (String) -> Unit,
    onMissing: (String) -> Unit,
): Int {
    var applied = 0
    for (name in packages.distinct()) {
        try {
            add(name)
            applied++
        } catch (_: PackageManager.NameNotFoundException) {
            onMissing(name)
        }
    }
    return applied
}
