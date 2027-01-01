package io.github.theosmanyildirim.tuzion.regional

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.DataInputStream
import java.io.ByteArrayInputStream
import kotlin.random.Random

class RegionFalloffTest {
    @get:Rule val folder=TemporaryFolder()
    private fun fixture(): RegionMask=RegionMask.fromWeights(100,80,ByteArray(8000) { i ->
        val x=i%100; val y=i/100
        if (x in 25..74 && y in 20..59 && !(x in 44..55 && y in 34..45)) 255.toByte() else 0
    })
    @Test fun zeroIdentityBlankAndGradualEdgeWithoutPinFill() {
        val m=fixture(); val raw=m.copyWeights()
        assertArrayEquals(raw,effectiveMaskWeights(m,0f,0f))
        val soft=effectiveMaskWeights(m,.1f,0f)
        fun a(x:Int,y:Int)=soft[y*100+x].toInt() and 255
        assertTrue(a(25,30) in 1..30)
        assertTrue(a(27,30)>a(25,30))
        assertTrue(a(31,30)>a(27,30))
        assertEquals(255,a(36,30))
        assertEquals(0,a(24,30)); assertEquals(0,a(50,40))
        for(i in raw.indices) if(raw[i]==0.toByte()) assertEquals(0,soft[i].toInt())
        assertArrayEquals(raw,m.copyWeights())
        val blank=RegionMask.empty(100,80)
        assertArrayEquals(blank.copyWeights(),effectiveMaskWeights(blank,.15f,.15f))
        val full=RegionMask.fromWeights(10,10,ByteArray(100){127})
        assertArrayEquals(full.copyWeights(),effectiveMaskWeights(full,.15f,.15f))
    }
    @Test fun spreadTapersAndNeverMutatesRawOrOrientation() {
        val m=fixture();val raw=m.copyWeights()
        val spread=effectiveMaskWeights(m,.04f,.1f)
        fun a(x:Int,y:Int)=spread[y*100+x].toInt() and 255
        assertTrue(a(24,30)>a(21,30));assertTrue(a(21,30)>a(18,30))
        assertEquals(0,a(15,30));assertEquals(255,a(30,30))
        assertTrue(a(50,40)>0)
        assertEquals(0,m.weight(50,40)); assertArrayEquals(raw,m.copyWeights())
        val asym=RegionMask.fromWeights(100,80,ByteArray(8000){if(it%100 in 10..20 && it/100 in 5..15) 200.toByte() else 0})
        val out=effectiveMaskWeights(asym,.02f,.08f)
        assertTrue((out[10*100+8].toInt() and 255)>0)
        assertEquals(0,out[70*100+80].toInt())
    }
    @Test fun nearestDistancesMatchBruteForce() {
        val rng=Random(26)
        repeat(60) {
            val w=rng.nextInt(1,18);val h=rng.nextInt(1,18)
            val raw=ByteArray(w*h){if(rng.nextInt(5)==0) 1 else 0}
            for (painted in listOf(false,true)) {
                val nearest=nearestFeature(raw,w,h,painted)
                val sites=raw.indices.filter{(raw[it]!=0.toByte())==painted}
                for(i in raw.indices) {
                    fun d(j:Int):Int {val x=i%w-j%w;val y=i/w-j/w;return x*x+y*y}
                    if(sites.isEmpty()) assertEquals(-1,nearest[i])
                    else {
                        assertTrue(nearest[i] in sites)
                        assertEquals(sites.minOf{d(it)},d(nearest[i]))
                    }
                }
            }
        }
    }
    @Test fun legacyIdentityAndV2ImmutableTokens() {
        val root=folder.newFolder()
        val store=RegionStore(root)
        val raw=fixture()
        val old=RegionProject("legacy",100,80,listOf(RegionLayer(name="Old",type=RegionType.MOTION,mask=raw)))
        val ref=store.prepareActive(old);store.publishActive(old.sourceId,ref)
        val dir=File(File(root,"tuzion_regions_v1"),ref.sourceKey)
        val file=File(dir,"snapshot-"+ref.snapshotId+".bin")
        val bytes=file.readBytes()
        fun version(data:ByteArray)=DataInputStream(ByteArrayInputStream(data)).use{it.readInt();it.readInt()}
        assertEquals(1,version(bytes))
        val reopened=RegionStore(root).loadSnapshot(old.sourceId,ref)
        assertEquals(0f,reopened.layers[0].params.edgeSoftness,0f)
        assertEquals(0f,reopened.layers[0].params.spread,0f)
        assertEquals(ref,store.prepareActive(reopened))
        val layer=old.layers[0]
        val changed=old.replace(layer.copy(params=layer.params.copy(edgeSoftness=.03f,spread=.1f)))
        val draft=store.saveDraft(changed)
        assertNotEquals(ref,draft)
        assertEquals(2,version(File(dir,"snapshot-"+draft.snapshotId+".bin").readBytes()))
        assertEquals(changed.layers,RegionStore(root).loadDraft(old.sourceId)!!.layers)
        assertEquals(old.layers,RegionStore(root).loadActive(old.sourceId)!!.layers)
        store.discardDraft(old.sourceId)
        assertEquals(old.layers,store.loadActive(old.sourceId)!!.layers)
        assertArrayEquals(bytes,file.readBytes())
        assertEquals(1,dir.listFiles()!!.count{it.name.endsWith(".png")})
        assertEquals(.02f,old.add("New",RegionType.EMITTER).layers.last().params.edgeSoftness,0f)
        assertThrows(IllegalArgumentException::class.java){RegionParams(spread=Float.NaN)}
        assertThrows(IllegalArgumentException::class.java){RegionParams(edgeSoftness=.16f)}
    }
}
