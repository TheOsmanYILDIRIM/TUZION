package io.github.theosmanyildirim.tuzion.wallpaper

import io.github.theosmanyildirim.tuzion.graphics.PhotoScene
import io.github.theosmanyildirim.tuzion.regional.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WallpaperRegionalTest {
    @get:Rule val folder = TemporaryFolder()

    private val source = "content://example/photo"
    private fun project(type: RegionType = RegionType.MOTION): RegionProject {
        val base = RegionProject(source, 120, 60).add("Region", type)
        val layer = base.layers.single()
        return base.replace(layer.copy(mask = RegionMask.fromWeights(120,60,
            ByteArray(120*60) { if (it in 1000..2000) 255.toByte() else 0 })))
    }
    private fun key(store: RegionStore, project: RegionProject): RegionLoadKey =
        RegionLoadKey(project.sourceId, RegionToken.Stored(store.prepareActive(project).token))

    @Test fun extendedColorFieldsSanitizeAndKeepStaticIdentity() {
        assertEquals(PhotoScene(), readEffects { null })
        val values = mapOf("fx_contrast" to 9f, "fx_temperature" to -2f,
            "fx_shadows" to Float.NaN, "fx_highlights" to "invalid")
        val scene = readEffects(values::get)
        assertEquals(2f, scene.contrast, 0f)
        assertEquals(-1f, scene.temperature, 0f)
        assertEquals(0f, scene.shadows, 0f)
        assertEquals(0f, scene.highlights, 0f)
        assertFalse(scene.effectsIdentity)
        assertFalse(scene.motionActive)
        assertTrue(requiresGpu(scene, RegionRenderInput(), true))
        assertFalse(shouldRenderEffect(true,false,false,scene,false))
    }

    @Test fun tokenAbsentMalformedAndVideoDistinct() {
        assertNull(readRegionToken(true,null))
        assertNull(readRegionToken(false,"wrong"))
        assertEquals(RegionToken.Invalid,readRegionToken(true,42))
        assertEquals(RegionToken.Invalid,readRegionToken(true,"../escape"))
        val store = RegionStore(folder.newFolder())
        val token = store.prepareActive(project()).token
        assertEquals(RegionToken.Stored(token),readRegionToken(true,token))
        assertNull(readRegionToken(false,token))
        assertThrows(Exception::class.java) {
            loadRegion(store,RegionLoadKey(source,RegionToken.Stored("x".repeat(101))))
        }
    }

    @Test fun exactSnapshotLoadedNotDraftOrUnrelatedSource() {
        val store = RegionStore(folder.newFolder())
        val active = project()
        val activeKey = key(store,active)
        val blank = active.replace(active.layers.single().copy(mask = RegionMask.empty(120,60)))
        val draftRef = store.saveDraft(blank)
        val loaded = loadRegion(store,activeKey)
        assertEquals(active.layers.single().mask,loaded.input.motionMask)
        assertTrue(loaded.input.animationActive)
        assertFalse(loadRegion(store,RegionLoadKey(source,RegionToken.Stored(draftRef.token))).input.animationActive)
        assertThrows(Exception::class.java) { loadRegion(store,activeKey.copy(sourceId = "content://other/photo")) }
        assertNull(store.loadActive(source)) // adapter never publishes or mutates a pointer
        assertEquals(blank.layers,store.loadDraft(source)!!.layers)
    }

    @Test fun allEightSnapshotLayersLoadedAndMissingSnapshotFails() {
        val store = RegionStore(folder.newFolder())
        var p = project()
        repeat(7) { i ->
            p = p.add("Region $i", if (i % 2 == 0) RegionType.EMITTER else RegionType.MOTION)
            val layer = p.layers.last()
            p = p.replace(layer.copy(mask = p.layers.first().mask))
        }
        val full = loadRegion(store,key(store,p)).input
        assertEquals(p.layers.map { it.id }, full.renderLayers.map { it.id })
        assertEquals(4, full.layerScenes.count { it.motion != null })
        assertEquals(4, full.layerScenes.count { it.emitter != null })
        assertTrue(requiresGpu(PhotoScene(),full,true))
        val missing = key(store,project())
        val ref = RegionSnapshotRef.parse((missing.token as RegionToken.Stored).value)
        val nonexistent = ref.copy(snapshotId = "00000000-0000-0000-0000-000000000000")
        assertThrows(Exception::class.java) { loadRegion(store,missing.copy(token = RegionToken.Stored(nonexistent.token))) }
        assertFalse(requiresGpu(PhotoScene(exposure=1f),p.toRenderInput(),false))
    }

    @Test fun decodedAspectAllowsRoundingButRejectsOrientationMismatch() {
        assertTrue(matchingAspect(4032,3024,1200,900))
        assertTrue(matchingAspect(4032,3023,1200,899))
        assertFalse(matchingAspect(4032,3024,900,1200))
        assertFalse(matchingAspect(1000,1000,1000,800))
        assertFalse(matchingAspect(0,100,100,100))
        val store = RegionStore(folder.newFolder())
        val loaded = loadRegion(store,key(store,project()))
        assertTrue(loaded.matchesPhoto(1920,960))
        assertFalse(loaded.matchesPhoto(960,1920))
    }

    @Test fun blankRegionsUseCanvasAndActualRendererGateControlsLoop() {
        val store = RegionStore(folder.newFolder())
        val blank = RegionProject(source,120,60).add("Blank",RegionType.MOTION)
        val empty = loadRegion(store,key(store,blank)).input
        assertFalse(requiresGpu(PhotoScene(),empty,true))
        val motion = loadRegion(store,key(store,project())).input
        val emitter = loadRegion(store,key(store,project(RegionType.EMITTER))).input
        assertTrue(requiresGpu(PhotoScene(),motion,true))
        assertTrue(requiresGpu(PhotoScene(),emitter,true))
        assertTrue(shouldRenderEffect(true,false,true,PhotoScene(),false))
        assertFalse(shouldRenderEffect(true,false,false,PhotoScene(),false))
        assertTrue(shouldRenderEffect(true,false,false,PhotoScene(),true))
        assertFalse(shouldRenderEffect(false,false,true,PhotoScene(),true))
        assertFalse(shouldRenderEffect(true,true,true,PhotoScene(),true))
    }

    @Test fun maskCacheInvalidatesOnPhotoUploadMaskSourceOrClearNotParameterChange() {
        val state = RegionalUploadState()
        val p = project()
        val first = p.toRenderInput()
        assertTrue(state.needsUpload(first.layerMaskKey,false))
        assertEquals(1L,state.nextRevision())
        state.uploaded(first.layerMaskKey)
        val changed = p.replace(p.layers.single().copy(params = RegionParams(amplitude=.012f))).toRenderInput()
        assertEquals(first.layerMaskKey,changed.layerMaskKey)
        assertFalse(state.needsUpload(changed.layerMaskKey,false))
        assertEquals(setOf(p.layers.single().id), state.retained(changed.layerMaskKey,false))
        assertTrue(state.retained(changed.layerMaskKey,true).isEmpty())
        assertTrue(state.needsUpload(changed.layerMaskKey,true))
        assertEquals(2L,state.nextRevision())
        state.uploaded(changed.layerMaskKey)
        val different = first.layerMaskKey.copy(sourceId="other")
        assertTrue(state.needsUpload(different,false))
        assertTrue(state.retained(different,false).isEmpty())
        assertTrue(state.needsUpload(first.layerMaskKey.copy(revisions = emptyMap()),false))
        assertTrue(state.needsUpload(RegionRenderInput().layerMaskKey,false))
    }

    @Test fun singleMaskEditRetainsSevenUnchangedAndTypeChangeInvalidates() {
        var p = project()
        repeat(7) { i ->
            p = p.add("Emitter $i",RegionType.EMITTER)
            p = p.replace(p.layers.last().copy(mask=p.layers.first().mask))
        }
        val state = RegionalUploadState()
        val initial = p.toRenderInput().layerMaskKey
        state.uploaded(initial)
        val layer = p.layers[1]
        val changed = p.replace(layer.copy(mask=RegionMask.fromWeights(120,60,
            ByteArray(120*60) { if (it in 2000..3000) -1 else 0 }))).toRenderInput().layerMaskKey
        assertEquals(p.layers.map { it.id }.toSet() - layer.id,state.retained(changed,false))
        val changedType = p.replace(layer.copy(type=RegionType.MOTION)).toRenderInput().layerMaskKey
        assertEquals(p.layers.map { it.id }.toSet() - layer.id,state.retained(changedType,false))
        val reordered = p.withLayers(p.layers.reversed()).toRenderInput().layerMaskKey
        assertFalse(state.needsUpload(reordered,false))
        assertTrue(state.retained(initial,true).isEmpty())
    }

    @Test fun staleSourceTokenSurfaceAndHiddenResultRejected() {
        val gate = RenderGate()
        gate.visible = true
        gate.interactive = true
        gate.surface(true)
        val epoch = gate.generation
        val store = RegionStore(folder.newFolder())
        val k = key(store,project())
        assertTrue(acceptRegionResult(gate,epoch,1,1,k,k))
        assertFalse(acceptRegionResult(gate,epoch,1,2,k,k))
        assertFalse(acceptRegionResult(gate,epoch,1,1,k.copy(sourceId="other"),k))
        assertFalse(acceptRegionResult(gate,epoch,1,1,null,k))
        gate.visible = false
        assertFalse(acceptRegionResult(gate,epoch,1,1,k,k))
        gate.visible = true
        gate.interactive = false
        assertFalse(acceptRegionResult(gate,epoch,1,1,k,k))
        gate.interactive = true
        gate.surface(false)
        gate.surface(true)
        assertFalse(acceptRegionResult(gate,epoch,1,1,k,k))
        gate.destroy()
        assertFalse(acceptRegionResult(gate,gate.generation,1,1,k,k))
    }
}
