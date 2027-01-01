package io.github.theosmanyildirim.tuzion.regional

/** One global 20-stroke history, not 20 large masks per region. Metadata is never reverted. */
internal class RegionHistory {
    private data class Edit(val id: String, val before: RegionMask, val after: RegionMask)
    private val undo = java.util.ArrayDeque<Edit>()
    private val redo = java.util.ArrayDeque<Edit>()
    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()
    fun record(id: String, before: RegionMask, after: RegionMask) {
        if (before.revision == after.revision) return
        undo.addLast(Edit(id,before,after))
        if (undo.size > 20) undo.removeFirst()
        redo.clear()
    }
    fun remove(id: String) {
        undo.removeAll { it.id == id }
        redo.removeAll { it.id == id }
    }
    fun undo(project: RegionProject): RegionProject {
        while (undo.isNotEmpty()) {
            val e = undo.removeLast()
            val l = project.layers.firstOrNull { it.id == e.id && it.mask.revision == e.after.revision } ?: continue
            redo.addLast(e)
            return project.replace(l.copy(mask=e.before))
        }
        return project
    }
    fun redo(project: RegionProject): RegionProject {
        while (redo.isNotEmpty()) {
            val e = redo.removeLast()
            val l = project.layers.firstOrNull { it.id == e.id && it.mask.revision == e.before.revision } ?: continue
            undo.addLast(e)
            return project.replace(l.copy(mask=e.after))
        }
        return project
    }
}
