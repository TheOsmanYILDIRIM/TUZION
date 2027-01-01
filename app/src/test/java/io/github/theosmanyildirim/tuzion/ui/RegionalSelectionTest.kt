package io.github.theosmanyildirim.tuzion.ui

import io.github.theosmanyildirim.tuzion.regional.*
import io.github.theosmanyildirim.tuzion.graphics.PhotoCrop
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class RegionalSelectionTest {
    @get:Rule val temp = TemporaryFolder()
    private val uri = "content://example/photo"
    private fun item(token: String? = null) = LocalItem(uri, "photo", "photo", regionSnapshot = token)
    private fun layer(name: String, type: RegionType) = RegionLayer(name = name, type = type,
        mask = RegionMask.fromWeights(8, 4, ByteArray(32) { 100 }))
    @Test fun legacyAndVideoNormalizationRetainIdentity() {
        assertNull(item().regionSnapshot)
        assertNull(item("invalid").copy(kind = "video").normalized().regionSnapshot)
        assertEquals("invalid", item("invalid").normalized().regionSnapshot)
        assertEquals("invalid-regional-token", readRegionToken(7))
        assertNull(readRegionToken(null))
        assertTrue(PhotoEffects().scene(PhotoCrop()).effectsIdentity)
        val scene = PhotoEffects(contrast = 1.4f, temperature = -.2f, shadows = .3f, highlights = -.4f).scene(PhotoCrop())
        assertFalse(scene.effectsIdentity)
        assertEquals(1.4f, scene.contrast, 0f)
        assertEquals(-.2f, scene.temperature, 0f)
        assertEquals(.3f, scene.shadows, 0f)
        assertEquals(-.4f, scene.highlights, 0f)
    }
    @Test fun immutableSnapshotValidationAcceptsFullStackAndRejectsWrongSource() {
        val store = RegionStore(temp.newFolder())
        val project = RegionProject(uri, 8, 4, listOf(layer("hair", RegionType.MOTION), layer("dust", RegionType.EMITTER)))
        val active = store.prepareActive(project).token
        assertTrue(validateRegionForApply(store, item(active)))
        assertFalse(validateRegionForApply(store, item(active).copy(uri = "content://example/other")))
        assertFalse(validateRegionForApply(store, item("broken")))
        val next = project.withLayers(project.layers + (1..6).map { layer("extra-$it", RegionType.MOTION) })
        val draft = store.prepareActive(next).token
        assertNotEquals(active, draft)
        assertTrue(validateRegionForApply(store, item(draft)))
        assertEquals(8, store.loadSnapshot(uri, RegionSnapshotRef.parse(draft)).toRenderInput().renderLayers.size)
        assertTrue(validateRegionForApply(store, item(active)))
        assertEquals(2, store.loadSnapshot(uri, RegionSnapshotRef.parse(active)).layers.size)
        assertNull(store.loadActive(uri))
        assertNull(store.loadDraft(uri))
        assertTrue(validateRegionForApply(store, item()))
    }
    @Test fun aspectAndSourceBoundToOrientedPhoto() {
        val project = RegionProject(uri, 1200, 799)
        assertTrue(regionMatches(project, uri, 1000, 666))
        assertFalse(regionMatches(project, uri, 666, 1000))
        assertFalse(regionMatches(project, "content://other", 1200, 799))
    }
    @Test fun chooserUsesCapturedSnapshotNeverMutableCurrentItem() {
        val exact = item("original").copy(start = .2f, fps = 60)
        assertEquals(exact, confirmedSnapshot(exact, uri, true))
        assertNull(confirmedSnapshot(exact, uri, false))
        assertNull(confirmedSnapshot(null, uri, true))
        assertNull(confirmedSnapshot(exact, "content://other", true))
    }
}
