package io.github.theosmanyildirim.tuzion.regional

import io.github.theosmanyildirim.tuzion.graphics.RegionalMotionKind
import io.github.theosmanyildirim.tuzion.graphics.RegionalParticleKind
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

class EffectCatalogTest {
    @get:Rule val folder = TemporaryFolder()

    private fun fixture(type: RegionType = RegionType.MOTION): RegionProject {
        val mask = RegionMask.fromWeights(4, 2, byteArrayOf(0,0,0,100,0,0,0,200.toByte()))
        return RegionProject("content://effect/test",4,2,listOf(RegionLayer(name="Original",type=type,mask=mask)))
    }
    private fun file(root: File, ref: RegionSnapshotRef) =
        File(File(File(root,"tuzion_regions_v1"),ref.sourceKey),"snapshot-"+ref.snapshotId+".bin")
    private fun version(data: ByteArray) = ByteBuffer.wrap(data).getInt(4)
    private fun rehashed(root: File, ref: RegionSnapshotRef, data: ByteArray): RegionSnapshotRef {
        val hash = ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(data))
        val changed = RegionSnapshotRef(ref.sourceKey,UUID(hash.long,hash.long).toString())
        file(root,changed).writeBytes(data)
        return changed
    }
    private fun rich() = RegionParams(directionX=.6f,directionY=.8f,amplitude=.012f,periodSeconds=7f,
        count=150,opacity=.66f,radius=4f,speed=.15f,lifetimeSeconds=9f,colorArgb=0xffaabbcc.toInt(),seed=-77,
        edgeSoftness=.03f,spread=.04f,motionKind=RegionalMotionKind.RIPPLE,pivotAuto=false,pivotX=.23f,pivotY=.83f,
        motionFrequency=11f,breathHorizontal=.35f,particleKind=RegionalParticleKind.RAIN,
        particleSpread=1.8f,particleTurbulence=.7f,particleGravity=-.13f,particleStretch=10f)

    @Test fun rawCentroidIsWeightedAndCachedAndManualOverrides() {
        val p=fixture()
        val layer=p.layers.single()
        val centroid=layer.mask.centroid
        assertSame(centroid,layer.mask.centroid)
        assertEquals(.875f,centroid.x,.00001f)
        assertEquals((.25f*100+.75f*200)/300,centroid.y,.00001f)
        assertEquals(UV(.5f,.5f),RegionMask.empty(4,2).centroid)
        val breath=layer.copy(params=layer.params.copy(motionKind=RegionalMotionKind.BREATH,
            edgeSoftness=.12f,spread=.08f,breathHorizontal=.3f))
        val scene=p.replace(breath).toRenderInput().layerScenes.single().motion!!
        assertEquals(centroid.x,scene.pivotX,0f); assertEquals(centroid.y,scene.pivotY,0f)
        assertEquals(.3f,scene.horizontalRatio,0f)
        val manual=breath.copy(params=breath.params.copy(pivotAuto=false,pivotX=.1f,pivotY=.9f))
        val m=p.replace(manual).toRenderInput().layerScenes.single().motion!!
        assertEquals(.1f,m.pivotX,0f);assertEquals(.9f,m.pivotY,0f)
        assertEquals(breath.mask.revision,manual.mask.revision)
    }

    @Test fun v3CompleteRoundTripAndLegacyTokensRemainExact() {
        val root=folder.newFolder()
        val store=RegionStore(root)
        val p=fixture()
        val layer=p.layers.single()
        val legacy=store.prepareActive(p)
        val legacyBytes=file(root,legacy).readBytes()
        assertEquals(1,version(legacyBytes))
        store.publishActive(p.sourceId,legacy)
        val baselineDraft=store.saveDraft(p)
        assertEquals(legacy,baselineDraft)
        val edited=p.replace(layer.copy(params=rich()))
        val next=store.prepareActive(edited)
        assertEquals(3,version(file(root,next).readBytes()))
        assertEquals(edited.layers,RegionStore(root).loadSnapshot(p.sourceId,next).layers)
        assertEquals(next,store.prepareActive(edited))
        // Preparing or canceling an edit never changes existing pointers.
        assertEquals(legacy.token,File(file(root,legacy).parentFile,"active.ref").readText())
        assertEquals(baselineDraft.token,File(file(root,legacy).parentFile,"draft.ref").readText())
        assertEquals(p.layers,store.loadActive(p.sourceId)!!.layers)
        assertEquals(p.layers,store.loadDraft(p.sourceId)!!.layers)
        assertEquals(next,store.saveDraft(edited))
        assertEquals(edited.layers,store.loadDraft(p.sourceId)!!.layers)
        store.discardDraft(p.sourceId)
        assertNull(store.loadDraft(p.sourceId))
        assertEquals(p.layers,store.loadActive(p.sourceId)!!.layers)
        assertEquals(legacy,store.prepareActive(p))
        assertArrayEquals(legacyBytes,file(root,legacy).readBytes())
        assertEquals(1,file(root,next).parentFile!!.listFiles()!!.count{it.name.endsWith(".png")})
        // Even disabled or inactive-family nondefault fields must persist.
        val disabled=p.replace(layer.copy(enabled=false,params=layer.params.copy(particleStretch=2f)))
        val d=store.prepareActive(disabled)
        assertEquals(3,version(file(root,d).readBytes()))
        assertEquals(disabled.layers,store.loadSnapshot(p.sourceId,d).layers)
    }

    @Test fun rejectRehashedMalformedV3PayloadsAndUnknownCodes() {
        val root=folder.newFolder()
        val store=RegionStore(root)
        val p=fixture().let { it.replace(it.layers.single().copy(params=rich())) }
        val ref=store.prepareActive(p)
        val valid=file(root,ref).readBytes()
        val base=valid.size-41 // exact append-only v3 suffix of one layer
        assertEquals(RegionalMotionKind.RIPPLE.code,ByteBuffer.wrap(valid).getInt(base))
        assertEquals(RegionalParticleKind.RAIN.code,ByteBuffer.wrap(valid).getInt(base+21))
        fun reject(bytes: ByteArray) {
            val invalid=rehashed(root,ref,bytes)
            assertThrows(IllegalArgumentException::class.java) { store.loadSnapshot(p.sourceId,invalid) }
        }
        for ((offset,value) in listOf(0 to 99,21 to -1))
            reject(valid.copyOf().also{ByteBuffer.wrap(it).putInt(base+offset,value)})
        reject(valid.copyOf().also{it[base+4]=2})
        for ((offset,value) in listOf(5 to Float.NaN,9 to 1.01f,13 to .9f,17 to Float.POSITIVE_INFINITY,
            25 to 2.01f,29 to -1f,33 to -.21f,37 to .99f))
            reject(valid.copyOf().also{ByteBuffer.wrap(it).putFloat(base+offset,value)})
        reject(valid+byteArrayOf(1))
        assertEquals(p.layers,store.loadSnapshot(p.sourceId,ref).layers)
    }

    @Test fun allNineKindsMapAndSceneOnlyEditsPreserveRawKeys() {
        val raw=fixture().layers.single().mask
        val layers=List(8) { n ->
            RegionLayer(name="Layer "+n,type=if(n<4) RegionType.MOTION else RegionType.EMITTER,mask=raw,
                params=RegionParams(edgeSoftness=.04f,spread=.02f,seed=n))
        }
        val p=RegionProject("all",4,2,layers)
        val before=p.toRenderInput()
        val styled=p.withLayers(layers.mapIndexed { n,l ->
            val params=if(n<4) l.params.motionPreset(RegionalMotionKind.entries[n])
                else l.params.particlePreset(RegionalParticleKind.entries[n-4])
            l.copy(params=params)
        })
        val a=styled.toRenderInput()
        assertEquals(8,a.renderLayers.size)
        assertEquals(layers.map{it.id},a.layerScenes.map{it.id})
        assertEquals(RegionalMotionKind.entries,a.layerScenes.mapNotNull{it.motion?.kind})
        assertEquals(RegionalParticleKind.entries.take(4),a.layerScenes.mapNotNull{it.emitter?.kind})
        assertEquals(before.layerMaskKey,a.layerMaskKey)
        assertNotEquals(before.layerScenes,a.layerScenes)
        val emitter=styled.layers.last()
        val snow=emitter.copy(params=emitter.params.particlePreset(RegionalParticleKind.SNOW))
        val b=styled.replace(snow).toRenderInput()
        assertEquals(RegionalParticleKind.SNOW,b.layerScenes.last().emitter!!.kind)
        assertEquals(a.layerMaskKey,b.layerMaskKey)
        val changed=styled.layers.first().let{it.copy(params=rich().copy(edgeSoftness=it.params.edgeSoftness,spread=it.params.spread))}
        val c=styled.replace(changed).toRenderInput()
        val motion=c.layerScenes.first().motion!!
        assertEquals(RegionalMotionKind.RIPPLE,motion.kind);assertEquals(11f,motion.frequency,0f)
        assertEquals(.23f,motion.pivotX,0f);assertEquals(.83f,motion.pivotY,0f)
        assertEquals(a.layerMaskKey,c.layerMaskKey)
        val rain=styled.layers.last().copy(params=rich().copy(edgeSoftness=emitter.params.edgeSoftness,spread=emitter.params.spread))
        val d=styled.replace(rain).toRenderInput()
        val e=d.layerScenes.last().emitter!!
        assertEquals(1.8f,e.spread,0f);assertEquals(.7f,e.turbulence,0f)
        assertEquals(-.13f,e.gravity,0f);assertEquals(10f,e.stretch,0f)
        assertEquals(a.layerMaskKey,d.layerMaskKey)
        // Source and mask object identity, metadata and other layers are preserved.
        for ((prior,after) in layers.zip(styled.layers)) {
            assertSame(prior.mask,after.mask);assertEquals(prior.id,after.id);assertEquals(prior.name,after.name)
            assertEquals(prior.enabled,after.enabled);assertEquals(prior.params.seed,after.params.seed)
        }
        val reordered=styled.moveWithinType(styled.layers[0].id,1)
        assertEquals(styled.layers[0].id,reordered.layers[1].id)
        assertEquals(styled.layers.drop(2),reordered.layers.drop(2))
        assertEquals(a.layerMaskKey,reordered.toRenderInput().layerMaskKey)
    }

    @Test fun defaultsCodesAndEffectiveGatesStayCompatible() {
        val p=RegionParams()
        assertFalse(p.needsV3)
        assertSame(p,p.motionPreset(RegionalMotionKind.WIND))
        assertSame(p,p.particlePreset(RegionalParticleKind.DUST))
        assertEquals(listOf(0,1,2,3),RegionalMotionKind.entries.map{it.code})
        assertEquals(listOf(0,1,2,3,4),RegionalParticleKind.entries.map{it.code})
        for (kind in RegionalMotionKind.entries) {
            val base=fixture()
            val layer=base.layers.single()
            val edited=layer.copy(params=p.motionPreset(kind).copy(directionX=0f,directionY=0f))
            assertEquals(kind!=RegionalMotionKind.WIND,base.replace(edited).toRenderInput().animationActive)
            assertFalse(base.replace(edited.copy(params=edited.params.copy(amplitude=0f))).toRenderInput().animationActive)
            assertFalse(base.replace(edited.copy(mask=RegionMask.empty(4,2))).toRenderInput().animationActive)
        }
        for(kind in RegionalParticleKind.entries) {
            val base=fixture(RegionType.EMITTER)
            val layer=base.layers.single().let{it.copy(params=p.particlePreset(kind))}
            assertTrue(base.replace(layer).toRenderInput().animationActive)
            assertFalse(base.replace(layer.copy(enabled=false)).toRenderInput().animationActive)
            assertFalse(base.replace(layer.copy(params=layer.params.copy(count=0))).toRenderInput().animationActive)
            assertFalse(base.replace(layer.copy(params=layer.params.copy(colorArgb=0))).toRenderInput().animationActive)
        }
    }
}
