package io.github.theosmanyildirim.tuzion.regional

import io.github.theosmanyildirim.tuzion.graphics.RegionalMotionKind
import io.github.theosmanyildirim.tuzion.graphics.RegionalParticleKind
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.nio.ByteBuffer
import java.util.UUID

data class RegionSnapshotRef(val sourceKey: String, val snapshotId: String) {
    init { require(sourceKey.matches(Regex("[0-9a-f]{64}")) && validId(snapshotId)) }
    val token: String get() = "$sourceKey:$snapshotId"
    companion object {
        fun parse(token: String): RegionSnapshotRef {
            require(token.length == 101 && token[64] == ':')
            return RegionSnapshotRef(token.substring(0,64), token.substring(65))
        }
    }
}

private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

/**
 * Call on an IO worker. Supply context.filesDir (or an isolated test directory).
 * Immutable content and manifests are retained, so even an old externally committed pointer
 * remains valid. Hard quota rejects further writes rather than deleting a potentially active asset.
 */
class RegionStore(privateFiles: File, private val quotaBytes: Long = 128L * 1024 * 1024) {
    private val root = File(privateFiles.canonicalFile,"tuzion_regions_v1")
    init { require(quotaBytes in 1..128L*1024*1024) }
    companion object { private val lock = Any(); private const val MANIFEST_MAX = 65536; private const val MAX_FILES = 4096 }

    private fun key(sourceId: String): String {
        require(sourceId.isNotBlank() && sourceId.length <= 4096)
        return sha256(sourceId.toByteArray(Charsets.UTF_8))
    }
    private fun dir(sourceKey: String): File {
        require(sourceKey.matches(Regex("[0-9a-f]{64}")))
        return File(root, sourceKey)
    }
    private fun safe(file: File): File {
        val base = root.canonicalFile
        val resolved = file.canonicalFile
        require(base == root.absoluteFile && resolved.path.startsWith(base.path + File.separator) &&
            resolved == file.absoluteFile) { "Unexpected storage path" }
        return resolved
    }
    private fun read(file: File, max: Int): ByteArray {
        val f = safe(file)
        require(f.isFile && f.length() in 1..max.toLong()) { "Missing or oversized regional file" }
        return FileInputStream(f).use {
            val data = ByteArray(f.length().toInt())
            DataInputStream(it).readFully(data)
            require(it.read() == -1)
            data
        }
    }
    private fun capacity(addBytes: Long) {
        var bytes = 0L; var count = 0
        if (root.exists()) for (f in root.walkTopDown().maxDepth(2)) {
            if (f == root) continue
            safe(f)
            count++
            require(count < MAX_FILES)
            if (f.isDirectory) require(f.parentFile == root) { "Unexpected nested regional directory" }
            if (f.isFile) {
                bytes += f.length()
                require(count < MAX_FILES && bytes <= quotaBytes)
            }
        }
        require(bytes + addBytes <= quotaBytes && count + 1 <= MAX_FILES) { "Regional storage quota exceeded" }
    }
    private fun atomic(file: File, data: ByteArray, replace: Boolean) {
        val f = safe(file)
        if (!replace && f.exists()) {
            require(read(f, data.size).contentEquals(data)) { "Immutable revision collision" }
            return
        }
        if (replace && f.isFile && f.length() == data.size.toLong() && read(f, data.size).contentEquals(data)) return
        capacity(data.size.toLong())
        require(f.parentFile!!.isDirectory || f.parentFile!!.mkdirs())
        val temp = File.createTempFile("write-", ".tmp", f.parentFile)
        try {
            FileOutputStream(temp).use { it.write(data); it.fd.sync() }
            if (replace) Files.move(temp.toPath(), f.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            else Files.move(temp.toPath(),f.toPath(),StandardCopyOption.ATOMIC_MOVE)
        } finally { temp.delete() }
    }
    private fun manifest(project: RegionProject, digests: List<String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            // Exact v1 encoding for identity settings preserves existing content-derived tokens.
            val version = when {
                project.layers.any { it.params.needsV3 } -> 3
                project.layers.any { it.params.edgeSoftness != 0f || it.params.spread != 0f } -> 2
                else -> 1
            }
            out.writeInt(0x54555a52); out.writeInt(version)
            out.writeUTF(key(project.sourceId)); out.writeInt(project.sourceWidth); out.writeInt(project.sourceHeight)
            out.writeInt(project.layers.size)
            project.layers.forEachIndexed { i,l ->
                out.writeUTF(l.id); out.writeUTF(l.name); out.writeInt(l.type.ordinal); out.writeBoolean(l.enabled)
                out.writeUTF(l.mask.revision); out.writeUTF(digests[i])
                val p = l.params
                out.writeFloat(p.directionX); out.writeFloat(p.directionY); out.writeFloat(p.amplitude); out.writeFloat(p.periodSeconds)
                out.writeInt(p.count); out.writeFloat(p.opacity); out.writeFloat(p.radius); out.writeFloat(p.speed)
                out.writeFloat(p.lifetimeSeconds); out.writeInt(p.colorArgb); out.writeInt(p.seed)
                if (version >= 2) { out.writeFloat(p.edgeSoftness); out.writeFloat(p.spread) }
                if (version >= 3) {
                    out.writeInt(p.motionKind.code); out.writeBoolean(p.pivotAuto)
                    out.writeFloat(p.pivotX); out.writeFloat(p.pivotY)
                    out.writeFloat(p.motionFrequency); out.writeFloat(p.breathHorizontal)
                    out.writeInt(p.particleKind.code)
                    out.writeFloat(p.particleSpread); out.writeFloat(p.particleTurbulence)
                    out.writeFloat(p.particleGravity); out.writeFloat(p.particleStretch)
                }
            }
        }
        return bytes.toByteArray().also { require(it.size <= MANIFEST_MAX) }
    }
    private fun snapshotId(data: ByteArray): String {
        val digest = ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(data))
        return UUID(digest.long,digest.long).toString()
    }
    private fun prepare(project: RegionProject): RegionSnapshotRef {
        val k = key(project.sourceId)
        val d = dir(k)
        val digests = project.layers.map { l ->
            val png = MaskPng.encode(l.mask)
            atomic(File(d,"mask-"+l.mask.revision+".png"),png,false)
            sha256(png)
        }
        val data = manifest(project,digests)
        // Deduplicate unchanged manifests; atomic() verifies exact bytes on any ID collision.
        val ref = RegionSnapshotRef(k,snapshotId(data))
        atomic(File(d,"snapshot-"+ref.snapshotId+".bin"),data,false)
        return ref
    }
    /** Persist a draft atomically. Does not alter active or any previously prepared snapshot. */
    fun saveDraft(project: RegionProject): RegionSnapshotRef = synchronized(lock) {
        val ref = prepare(project)
        writePointer(ref,"draft")
        ref
    }
    /** Prepare an immutable snapshot before the coordinator's confirmed preference commit. */
    fun prepareActive(project: RegionProject): RegionSnapshotRef = synchronized(lock) { prepare(project) }
    /** Optional standalone active pointer; call ONLY following confirmed apply. External preference token can instead be canonical. */
    fun publishActive(sourceId: String, ref: RegionSnapshotRef) = synchronized(lock) {
        load(sourceId,ref)
        writePointer(ref,"active")
    }
    private fun writePointer(ref: RegionSnapshotRef, kind: String) {
        atomic(File(dir(ref.sourceKey),"$kind.ref"),ref.token.toByteArray(Charsets.US_ASCII),true)
    }
    private fun pointer(sourceId: String, kind: String): RegionSnapshotRef? {
        val k = key(sourceId)
        val f = safe(File(dir(k),"$kind.ref"))
        if (!f.exists()) return null
        return RegionSnapshotRef.parse(String(read(f,101),Charsets.US_ASCII)).also { require(it.sourceKey == k) }
    }
    fun loadDraft(sourceId: String): RegionProject? = synchronized(lock) { pointer(sourceId,"draft")?.let { load(sourceId,it) } }
    fun loadActive(sourceId: String): RegionProject? = synchronized(lock) { pointer(sourceId,"active")?.let { load(sourceId,it) } }
    fun loadSnapshot(sourceId: String, ref: RegionSnapshotRef): RegionProject = synchronized(lock) { load(sourceId,ref) }

    /** Cancel never changes the active pointer or deletes immutable referenced data. */
    fun discardDraft(sourceId: String) = synchronized(lock) {
        Files.deleteIfExists(safe(File(dir(key(sourceId)),"draft.ref")).toPath())
        Unit
    }

    /** Explicit recovery candidates after corruption/interruption; no silent active fallback. */
    fun recoverableSnapshots(sourceId: String): List<RegionSnapshotRef> = synchronized(lock) {
        val k = key(sourceId)
        val d = safe(dir(k))
        val entries = d.listFiles() ?: return@synchronized emptyList()
        require(entries.size <= MAX_FILES)
        entries.filter { it.name.startsWith("snapshot-") && it.name.endsWith(".bin") }
            .sortedByDescending { it.lastModified() }.take(64).mapNotNull {
                val id = it.name.removePrefix("snapshot-").removeSuffix(".bin")
                if (!validId(id)) null else RegionSnapshotRef(k,id).takeIf { ref ->
                    runCatching { load(sourceId,ref) }.isSuccess
                }
            }
    }

    private fun load(sourceId: String, ref: RegionSnapshotRef): RegionProject {
        require(key(sourceId) == ref.sourceKey)
        val d = dir(ref.sourceKey)
        val data = read(File(d,"snapshot-"+ref.snapshotId+".bin"),MANIFEST_MAX)
        require(snapshotId(data) == ref.snapshotId) { "Snapshot digest mismatch" }
        val input = DataInputStream(ByteArrayInputStream(data))
        require(input.readInt() == 0x54555a52)
        val version = input.readInt()
        require(version in 1..3 && input.readUTF() == ref.sourceKey)
        val w = input.readInt(); val h = input.readInt()
        val (mw,mh) = maskDimensions(w,h)
        val n = input.readInt(); require(n in 0..MAX_REGIONS)
        val layers = List(n) {
            val id = input.readUTF(); val name = input.readUTF(); val type = input.readInt()
            require(type in RegionType.entries.indices)
            val enabled = input.readBoolean()
            val revision = input.readUTF(); require(validId(revision))
            val digest = input.readUTF(); require(digest.matches(Regex("[0-9a-f]{64}")))
            val base = RegionParams(input.readFloat(),input.readFloat(),input.readFloat(),input.readFloat(),
                input.readInt(),input.readFloat(),input.readFloat(),input.readFloat(),input.readFloat(),input.readInt(),input.readInt(),
                if (version >= 2) input.readFloat() else 0f, if (version >= 2) input.readFloat() else 0f)
            val params = if (version >= 3) {
                val motionKind = requireNotNull(RegionalMotionKind.fromCode(input.readInt())) { "Unknown motion kind" }
                val auto = input.readUnsignedByte()
                require(auto in 0..1) { "Invalid auto pivot flag" }
                val px = input.readFloat(); val py = input.readFloat()
                val frequency = input.readFloat(); val horizontal = input.readFloat()
                val particleKind = requireNotNull(RegionalParticleKind.fromCode(input.readInt())) { "Unknown particle kind" }
                base.copy(motionKind = motionKind, pivotAuto = auto == 1, pivotX = px, pivotY = py,
                    motionFrequency = frequency, breathHorizontal = horizontal, particleKind = particleKind,
                    particleSpread = input.readFloat(), particleTurbulence = input.readFloat(),
                    particleGravity = input.readFloat(), particleStretch = input.readFloat())
            } else base
            val bytes = read(File(d,"mask-$revision.png"),MaskPng.MAX_BYTES)
            require(sha256(bytes) == digest)
            val mask = MaskPng.decode(bytes,revision)
            require(mask.width == mw && mask.height == mh)
            RegionLayer(id,name,RegionType.entries[type],enabled,mask,params)
        }
        require(input.read() == -1)
        return RegionProject(sourceId,w,h,layers)
    }
}
