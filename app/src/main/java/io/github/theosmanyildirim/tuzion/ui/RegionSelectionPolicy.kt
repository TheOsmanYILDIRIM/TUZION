package io.github.theosmanyildirim.tuzion.ui

import io.github.theosmanyildirim.tuzion.regional.RegionProject
import io.github.theosmanyildirim.tuzion.regional.RegionSnapshotRef
import io.github.theosmanyildirim.tuzion.regional.RegionStore
import io.github.theosmanyildirim.tuzion.regional.toRenderInput
import kotlin.math.abs

/** Invalid non-string tokens stay invalid, rather than silently becoming a blank project. */
internal fun readRegionToken(value: Any?): String? = when (value) {
    null -> null
    is String -> value
    else -> "invalid-regional-token"
}

/** Rounded oriented preview dimensions may differ, but the aspect/source must agree. */
internal fun regionMatches(project: RegionProject, sourceId: String, width: Int, height: Int): Boolean {
    if (project.sourceId != sourceId || width <= 0 || height <= 0) return false
    val a = project.sourceWidth.toDouble() / project.sourceHeight
    val b = width.toDouble() / height
    return abs(a - b) <= maxOf(1.0 / height, a / height, 1.0 / project.sourceHeight,
        b / project.sourceHeight) * 2.0
}

internal fun validateRegionForApply(store: RegionStore, raw: LocalItem): Boolean {
    val item = raw.normalized()
    val token = item.regionSnapshot ?: return true
    return try {
        val project = store.loadSnapshot(item.uri, RegionSnapshotRef.parse(token))
        project.sourceId == item.uri && project.toRenderInput().renderLayers.size <= io.github.theosmanyildirim.tuzion.regional.MAX_REGIONS
    } catch (_: Exception) { false }
}

/** Never resolve a chooser result by URI against mutable library state. */
internal fun confirmedSnapshot(pending: LocalItem?, pendingUri: String?, confirmed: Boolean): LocalItem? =
    pending?.takeIf { confirmed && it.uri == pendingUri }
