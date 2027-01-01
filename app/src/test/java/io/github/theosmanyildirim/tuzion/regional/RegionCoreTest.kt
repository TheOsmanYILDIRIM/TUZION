package io.github.theosmanyildirim.tuzion.regional

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File

class RegionCoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun fitAndPinchRoundTrip() {
        val fit = RegionViewport(1000,500,400f,800f)
        assertNull(fit.toSource(200f, 20f))
        val p = UV(.2f,.7f)
        for (view in listOf(fit,fit.pinch(200f,400f,230f,400f,4f),
            RegionViewport(500,1000,800f,400f).pinch(400f,200f,400f,200f,3f))) {
            val pt = view.toView(p); val uv = view.toSource(pt.x,pt.y)!!
            assertEquals(p.x,uv.x,.00001f); assertEquals(p.y,uv.y,.00001f)
        }
        assertEquals(1024 to 512,maskDimensions(4000,2000))
    }

    @Test fun strokeInterpolatesFeathersErasesAndClips() {
        val empty = RegionMask.empty(200,100)
        val brush = RegionBrush(.1f,1f,.5f)
        val drawn = paintMask(empty,listOf(UV(.1f,.5f),UV(.9f,.5f)),brush)
        assertNotEquals(empty.revision,drawn.revision)
        for (x in 20..179) assertEquals(255,drawn.weight(x,50))
        assertEquals(0,drawn.weight(100,0))
        assertTrue(drawn.weight(100,42) in 1..254)
        assertEquals(0,empty.weight(100,50))
        val erased = paintMask(drawn,listOf(UV(.5f,.5f)),brush.copy(erase=true,hardness=1f))
        assertEquals(0,erased.weight(100,50)); assertEquals(255,erased.weight(50,50))
        assertEquals(0f,erased.sample(.5025f,.505f),0f)
        val edge = paintMask(empty,listOf(UV(0f,0f),null,UV(1f,1f)),brush)
        assertTrue(edge.weight(0,0)>0 && edge.weight(199,99)>0)
        assertEquals(0,edge.weight(100,50))
        val partial = paintMask(empty,listOf(UV(.5f,.5f)),brush.copy(strength=.5f))
        assertEquals(128,partial.weight(100,50))
    }

    @Test fun historyTwentyAndIndependentMasks() {
        var project = RegionProject("content://item/1",64,64)
        repeat(8) { project = project.add("Region "+it, if(it%2==0) RegionType.MOTION else RegionType.EMITTER) }
        val first = project.layers.first()
        val history = MaskHistory(first.mask)
        repeat(25) { n ->
            val bytes = history.current.copyWeights(); bytes[n] = 127
            history.commit(RegionMask.fromWeights(64,64,bytes))
        }
        repeat(20) { history.undo() }; assertFalse(history.canUndo); assertTrue(history.canRedo)
        repeat(20) { history.redo() }; assertFalse(history.canRedo)
        project = project.replace(first.copy(mask=history.current))
        assertTrue(project.layers.drop(1).all { it.mask.isEmpty })
        assertNotEquals(first.mask.revision,project.layers.first().mask.revision)
        assertThrows(IllegalArgumentException::class.java) { project.add("Ninth",RegionType.MOTION) }
        val copy = history.current.copyWeights(); copy[0]=0
        assertEquals(127,history.current.weight(0,0))
    }

    @Test fun pngRoundTripAndMalformed() {
        val mask = paintMask(RegionMask.empty(160,90),listOf(UV(.1f,.1f),UV(.9f,.8f)),RegionBrush())
        val bytes = MaskPng.encode(mask)
        assertEquals(mask,MaskPng.decode(bytes,mask.revision))
        val corrupted = bytes.copyOf(); corrupted[20] = (corrupted[20].toInt() xor 1).toByte()
        assertThrows(Exception::class.java) { MaskPng.decode(corrupted,mask.revision) }
        assertThrows(Exception::class.java) { MaskPng.decode(bytes.copyOf(20),mask.revision) }
        assertThrows(Exception::class.java) { MaskPng.decode(bytes+byteArrayOf(1),mask.revision) }
    }

    @Test fun storeDraftActiveRevisionIsolationAndReopen() {
        val root = folder.newFolder()
        val store = RegionStore(root)
        var project = RegionProject("content://some/../item",120,60).add("Hair",RegionType.MOTION).add("Dust",RegionType.EMITTER)
        val layer=project.layers.first()
        project=project.replace(layer.copy(mask=paintMask(layer.mask,listOf(UV(.4f,.4f)),RegionBrush())))
        val active = store.prepareActive(project)
        assertEquals(active,store.prepareActive(project))
        assertNull(store.loadActive(project.sourceId))
        store.publishActive(project.sourceId,active)
        val edited = project.replace(project.layers.first().copy(mask=RegionMask.empty(120,60)))
        val draft=store.saveDraft(edited)
        val reopened=RegionStore(root)
        assertEquals(edited.layers,reopened.loadDraft(project.sourceId)!!.layers)
        assertEquals(project.layers,reopened.loadActive(project.sourceId)!!.layers)
        assertEquals(active,RegionSnapshotRef.parse(active.token))
        assertNotEquals(active,draft)
        reopened.discardDraft(project.sourceId)
        assertNull(reopened.loadDraft(project.sourceId))
        assertEquals(project.layers,reopened.loadSnapshot(project.sourceId,active).layers)
        assertEquals(edited.layers,reopened.loadSnapshot(project.sourceId,draft).layers)
        assertThrows(IllegalArgumentException::class.java) { reopened.loadSnapshot("different",active) }
        assertThrows(IllegalArgumentException::class.java) { RegionSnapshotRef.parse("../escape") }
        val activeFile=File(File(File(root,"tuzion_regions_v1"),active.sourceKey),"active.ref")
        activeFile.writeText("bad")
        assertThrows(Exception::class.java) { reopened.loadActive(project.sourceId) }
        assertTrue(active in reopened.recoverableSnapshots(project.sourceId))
    }

    @Test fun globalHistoryAcrossLayersPreservesMetadata() {
        var p=RegionProject("id",32,32).add("Hair",RegionType.MOTION).add("Dust",RegionType.EMITTER)
        val history=RegionHistory()
        repeat(22) { n ->
            val layer=p.layers[n%2]
            val bytes=layer.mask.copyWeights()
            bytes[n]=127
            val next=RegionMask.fromWeights(32,32,bytes)
            history.record(layer.id,layer.mask,next)
            p=p.replace(layer.copy(mask=next))
        }
        val final=p.layers.map { it.mask }
        p=p.replace(p.layers[0].copy(name="Renamed"))
        repeat(20) { p=history.undo(p) }
        assertFalse(history.canUndo)
        assertEquals("Renamed",p.layers[0].name)
        assertEquals(127,p.layers[0].mask.weight(0,0))
        assertEquals(127,p.layers[1].mask.weight(1,0))
        repeat(20) { p=history.redo(p) }
        assertEquals(final,p.layers.map { it.mask })
        assertFalse(history.canRedo)
    }

    @Test fun quotaAndCorruptAssetNeverOverwriteActive() {
        val root=folder.newFolder()
        val store=RegionStore(root,5000)
        val p=RegionProject("source",32,32).add("Hair",RegionType.MOTION)
        val ref=store.prepareActive(p)
        store.publishActive(p.sourceId,ref)
        assertThrows(Exception::class.java) {
            RegionStore(root,1).saveDraft(p)
        }
        assertEquals(p.layers,store.loadActive(p.sourceId)!!.layers)
        val manifest=File(File(File(root,"tuzion_regions_v1"),ref.sourceKey),"snapshot-"+ref.snapshotId+".bin")
        val original=manifest.readBytes()
        val altered=original.copyOf(); altered[altered.lastIndex]=(altered.last().toInt() xor 1).toByte()
        manifest.writeBytes(altered)
        assertThrows(Exception::class.java) { store.loadActive(p.sourceId) }
        manifest.writeBytes(original)
        assertEquals(p.layers,store.loadActive(p.sourceId)!!.layers)
        val file=File(File(File(root,"tuzion_regions_v1"),ref.sourceKey),"mask-"+p.layers[0].mask.revision+".png")
        file.writeBytes(byteArrayOf(0))
        assertThrows(Exception::class.java) { store.loadActive(p.sourceId) }
        assertThrows(Exception::class.java) { store.prepareActive(p) }
    }

    @Test fun renderSelectionExplicitOverflowAndBounds() {
        var p=RegionProject("id",32,32)
        for (type in listOf(RegionType.MOTION,RegionType.MOTION,RegionType.EMITTER,RegionType.EMITTER)) {
            p=p.add(type.name,type)
            val layer=p.layers.last()
            p=p.replace(layer.copy(mask=paintMask(layer.mask,listOf(UV(.5f,.5f)),RegionBrush(.2f))))
        }
        val s=p.renderSelection()
        assertEquals(p.layers[0].id,s.motion!!.id)
        assertEquals(p.layers[2].id,s.emitter!!.id)
        assertEquals(listOf(p.layers[1].id,p.layers[3].id),s.overflowIds)
        assertThrows(IllegalArgumentException::class.java) { RegionParams(amplitude=Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { RegionParams(count=257) }
    }
}
