package io.github.theosmanyildirim.tuzion.domain.playlist

import java.time.*
import java.util.Collections
import kotlin.math.max

/** IDs are stable; assets may be photos, effected photos or videos. No I/O here. */
data class Entry(val id: String, val variantId: String, val enabled: Boolean = true,
                 val available: Boolean = true, val weight: Double = 1.0)
enum class Mode { SEQUENTIAL, SHUFFLE, WEIGHTED }
enum class Interval { VISIBLE, WALL }
enum class TransitionKind { CUT, CROSSFADE, DISSOLVE, SLIDE, ZOOM, BLUR }
data class Transition(val kind: TransitionKind = TransitionKind.CUT, val millis: Int = 0) {
    init { require(millis in 0..5000 && (kind != TransitionKind.CUT || millis == 0)) }
}
enum class EventKind { TICK, VISIBILITY, SCREEN_ON, CHARGING, BATTERY, THEME, MANUAL_NEXT, HOLD, RESUME, EDIT, RESTART }
enum class Theme { LIGHT, DARK }
data class Context(val wall: Instant, val zone: ZoneId, val monotonicMs: Long,
                   val visible: Boolean, val charging: Boolean, val battery: Int, val theme: Theme) {
    init { require(monotonicMs >= 0 && battery in 0..100) }
}
data class Event(val sequence: Long, val kind: EventKind, val context: Context) {
    init { require(sequence >= 0) }
}
sealed interface Condition {
    fun matches(c: Context, low: Boolean): Boolean
    data class All(val terms: List<Condition>): Condition {
        override fun matches(c: Context, low: Boolean) = terms.all { it.matches(c, low) }
    }
    data class AnyOf(val terms: List<Condition>): Condition {
        override fun matches(c: Context, low: Boolean) = terms.any { it.matches(c, low) }
    }
    data class Charging(val value: Boolean): Condition {
        override fun matches(c: Context, low: Boolean) = c.charging == value
    }
    data class Night(val value: Theme): Condition {
        override fun matches(c: Context, low: Boolean) = c.theme == value
    }
    data class LowBattery(val value: Boolean = true): Condition {
        override fun matches(c: Context, low: Boolean) = low == value
    }
    /** Half-open local window; overnight after midnight belongs to the start day.
     * Equal endpoints mean an empty window. Both DST overlap instants match. */
    data class Window(val days: Set<DayOfWeek>, val start: LocalTime, val end: LocalTime): Condition {
        override fun matches(c: Context, low: Boolean): Boolean {
            val z = c.wall.atZone(c.zone); val t = z.toLocalTime(); val day = z.dayOfWeek
            return when {
                start == end -> false
                start < end -> day in days && t >= start && t < end
                t >= start -> day in days
                t < end -> day.minus(1) in days
                else -> false
            }
        }
    }
}
data class Rule(val id: String, val priority: Int, val event: EventKind,
                val condition: Condition, val targetId: String? = null)
data class Playlist(val entries: List<Entry>, val mode: Mode = Mode.SEQUENTIAL,
                    val interval: Interval = Interval.VISIBLE, val durationMs: Long = 60_000,
                    val cooldownMs: Long = 5_000, val lowEnter: Int = 20, val lowExit: Int = 25,
                    val rules: List<Rule> = emptyList(), val transition: Transition = Transition(),
                    val defaultVariant: String = "builtin:default") {
    init {
        require(entries.all { it.id.isNotBlank() && it.variantId.isNotBlank() } && entries.map { it.id }.distinct().size == entries.size)
        require(rules.all { it.id.isNotBlank() } && rules.map { it.id }.distinct().size == rules.size)
        require(durationMs > 0 && cooldownMs >= 0 && lowEnter in 0..99 && lowExit in (lowEnter+1)..100)
        require(defaultVariant.isNotBlank())
    }
}
data class Scene(val entryId: String?, val variantId: String)
data class Candidate(val generation: Long, val scene: Scene, val seed: Long,
                     val bag: List<String>, val transition: Transition)
/** Checkpoint is value-only; persist atomically. Caller allocates increasing event sequences
 * across restarts and supplies RESTART before new monotonic samples. Pending is not a commit. */
data class State(val current: Scene? = null, val seed: Long = 1, val bag: List<String> = emptyList(),
                 val history: List<String> = emptyList(), val generation: Long = 0,
                 val pending: Candidate? = null, val lastEvent: Long = -1,
                 val lastContext: Context? = null, val visibleMs: Long = 0,
                 val wallAnchor: Instant? = null, val lastAttempt: Long? = null,
                 val hold: Boolean = false, val low: Boolean = false,
                 val failed: Set<String> = emptySet(), val defaultFailed: Boolean = false)

object PlaylistReducer {
    private fun <T> frozen(xs: Collection<T>): List<T> = Collections.unmodifiableList(ArrayList(xs))
    private fun eligible(p: Playlist, s: State) = p.entries.filter {
        it.enabled && it.available && it.id !in s.failed && (p.mode != Mode.WEIGHTED || it.weight.isFinite() && it.weight > 0)
    }
    // Stable SplitMix64 step; unsigned top 53 bits produce a reproducible [0,1) double.
    private fun random(seed: Long): Pair<Long, Double> {
        val next = seed - 7046029254386353131L
        var z = next
        z = (z xor (z ushr 30)) * -4658895280553007687L
        z = (z xor (z ushr 27)) * -7723592293110705685L
        z = z xor (z ushr 31)
        return next to (z ushr 11).toDouble() / 9007199254740992.0
    }
    private fun elapsedWall(a: Instant, b: Instant): Long = try {
        max(0L, Duration.between(a, b).toMillis())
    } catch (_: ArithmeticException) { if (b >= a) Long.MAX_VALUE else 0 }
    private fun addSaturated(a: Long, b: Long) = if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b

    /** Same event sequence is ignored; preview evaluates the same logic on a separate value.
     * Time accrues between visible samples, including the closing visibility event.
     * On restart no offline visible time is invented; wall interval catches up once.
     * Backward wall jumps re-anchor, forward jumps never replay missed intervals. */
    fun reduce(p: Playlist, previous: State, e: Event): State {
        if (e.sequence <= previous.lastEvent) return previous
        val c = e.context; val old = previous.lastContext
        val restart = e.kind == EventKind.RESTART || (old != null && c.monotonicMs < old.monotonicMs)
        val delta = if (!restart && old?.visible == true) c.monotonicMs - old.monotonicMs else 0L
        val anchor = previous.wallAnchor?.takeUnless { c.wall < it || (old != null && c.wall < old.wall) } ?: c.wall
        val retry = e.kind in setOf(EventKind.EDIT, EventKind.MANUAL_NEXT, EventKind.RESTART)
        var s = previous.copy(lastEvent = e.sequence, lastContext = c,
            visibleMs = addSaturated(previous.visibleMs, delta), wallAnchor = anchor,
            low = if (previous.low) c.battery < p.lowExit else c.battery <= p.lowEnter,
            pending = if (restart || e.kind == EventKind.EDIT) null else previous.pending,
            lastAttempt = if (restart) null else previous.lastAttempt,
            failed = if (retry) emptySet() else previous.failed,
            defaultFailed = if (retry) false else previous.defaultFailed)
        if (e.kind == EventKind.HOLD) return s.copy(hold = true, pending = null)
        if (e.kind == EventKind.RESUME) s = s.copy(hold = false)
        val manual = e.kind == EventKind.MANUAL_NEXT
        if (s.hold && !manual) return s
        if (s.pending != null && !manual) return s
        val pool = eligible(p, s)
        val current = s.current
        val valid = current != null && (current.entryId == null || pool.any { it.id == current.entryId && it.variantId == current.variantId })
        val due = when (p.interval) {
            Interval.VISIBLE -> s.visibleMs >= p.durationMs
            Interval.WALL -> elapsedWall(anchor, c.wall) >= p.durationMs
        }
        val rule = p.rules.filter { it.event == e.kind && it.condition.matches(c, s.low) &&
            (it.targetId == null || pool.any { item -> item.id == it.targetId }) }
            .sortedWith(compareByDescending<Rule> { it.priority }.thenBy { it.id }).firstOrNull()
        val needed = manual || !valid || (current?.entryId == null && pool.isNotEmpty()) || rule != null || due
        if (!needed || (!c.visible && !manual)) return s
        if (!manual && s.lastAttempt?.let { c.monotonicMs - it < p.cooldownMs } == true) return s
        var seed = s.seed; var bag = s.bag.filter { id -> pool.any { it.id == id } }.distinct()
        val last = current?.entryId
        val others = pool.filter { it.id != last }.ifEmpty { pool }
        val chosen = when {
            pool.isEmpty() -> null
            rule?.targetId != null && !manual -> pool.first { it.id == rule.targetId }
            p.mode == Mode.SEQUENTIAL -> {
                val index = p.entries.indexOfFirst { it.id == last }
                (1..p.entries.size).asSequence().map { p.entries[(index + it) % p.entries.size] }
                    .first { item -> pool.any { it.id == item.id } }
            }
            p.mode == Mode.SHUFFLE -> {
                if (bag.isEmpty() || (others.size > 0 && pool.size > 1 && bag.all { it == last })) {
                    val shuffled = pool.map { it.id }.toMutableList()
                    for (i in shuffled.lastIndex downTo 1) {
                        val (n, u) = random(seed); seed = n; val j = (u * (i + 1)).toInt()
                        val temp = shuffled[i]; shuffled[i] = shuffled[j]; shuffled[j] = temp
                    }
                    bag = shuffled
                }
                val id = bag.firstOrNull { it != last } ?: bag.first()
                pool.first { it.id == id }
            }
            else -> {
                val scale = others.maxOf { it.weight }
                val (n, u) = random(seed); seed = n
                var x = u * others.sumOf { it.weight / scale }
                others.firstOrNull { x -= it.weight / scale; x < 0 } ?: others.last()
            }
        }
        if (chosen != null && p.mode == Mode.SHUFFLE) bag = bag.filter { it != chosen.id }
        val scene = chosen?.let { Scene(it.id, it.variantId) } ?: Scene(null, p.defaultVariant)
        if (chosen == null && (current != null || s.defaultFailed)) return s.copy(pending = null)
        if (scene == current) return s.copy(pending = null, visibleMs = 0, wallAnchor = c.wall)
        check(s.generation < Long.MAX_VALUE) { "generation exhausted" }
        val g = s.generation + 1
        return s.copy(generation = g, pending = Candidate(g, scene, seed, frozen(bag), p.transition), lastAttempt = c.monotonicMs)
    }

    /** Only matching successful preparation publishes a scene; failed entries are quarantined
     * until edit/restart/manual retry. Last good scene remains; if none, next eligible event
     * prepares another entry or the default. Default failure requires explicit retry. */
    fun acknowledge(s: State, generation: Long, success: Boolean): State {
        val candidate = s.pending ?: return s
        if (candidate.generation != generation) return s
        val id = candidate.scene.entryId
        if (!success) return s.copy(pending = null,
            failed = if (id == null) s.failed else Collections.unmodifiableSet(s.failed + id),
            defaultFailed = s.defaultFailed || id == null)
        return s.copy(current = candidate.scene, pending = null, seed = candidate.seed, bag = candidate.bag,
            history = frozen((s.history + listOfNotNull(id)).takeLast(32)), visibleMs = 0,
            wallAnchor = s.lastContext?.wall)
    }
}
