package io.github.theosmanyildirim.tuzion.domain.playlist

import java.time.*
import org.junit.Test
import org.junit.Assert.*

class PlaylistTest {
    private val entries = listOf(Entry("a", "photo"), Entry("b", "video"), Entry("c", "effected"))
    private val epoch = Instant.parse("2026-01-05T00:00:00Z")
    private fun event(n: Long, kind: EventKind = EventKind.TICK, ms: Long = n * 1000,
                      wall: Instant = epoch.plusMillis(ms), visible: Boolean = true,
                      battery: Int = 80, charging: Boolean = false, zone: ZoneId = ZoneOffset.UTC) =
        Event(n, kind, Context(wall, zone, ms, visible, charging, battery, Theme.DARK))
    private fun prepared(p: Playlist, s: State, e: Event): State {
        val next = PlaylistReducer.reduce(p, s, e)
        return next.pending?.let { PlaylistReducer.acknowledge(next, it.generation, true) } ?: next
    }
    @Test fun sequentialWrapAndEdit() {
        val p = Playlist(entries, cooldownMs = 0)
        var s = State()
        val actual = (0L..3L).map { n ->
            s = prepared(p, s, event(n, EventKind.MANUAL_NEXT)); s.current?.entryId
        }
        assertEquals(listOf("a", "b", "c", "a"), actual)
        s = prepared(p.copy(entries = entries.map { if (it.id == "a" || it.id == "b") it.copy(available = false) else it }), s, event(4, EventKind.EDIT))
        assertEquals("c", s.current?.entryId)
    }
    @Test fun shuffleIsDeterministicAndCoversCycles() {
        val p = Playlist(entries, mode = Mode.SHUFFLE, cooldownMs = 0)
        fun run(): List<String?> {
            var s = State(seed = 42)
            return (0L..29L).map { n -> s = prepared(p, s, event(n, EventKind.MANUAL_NEXT)); s.current?.entryId }
        }
        val result = run()
        assertEquals(result, run())
        assertTrue(result.chunked(3).all { it.toSet() == setOf("a", "b", "c") })
        assertTrue(result.zipWithNext().all { it.first != it.second })
    }
    @Test fun weightedInvalidAndExtremeWeights() {
        val p = Playlist(entries + listOf(Entry("nan", "x", weight = Double.NaN), Entry("inf", "x", weight = Double.POSITIVE_INFINITY), Entry("zero", "x", weight = 0.0), Entry("negative", "x", weight = -1.0)), mode = Mode.WEIGHTED, cooldownMs = 0)
        val big = p.copy(entries = p.entries.map { if (it.id in setOf("a", "b", "c")) it.copy(weight = Double.MAX_VALUE) else it })
        var s = State(seed = 9)
        repeat(50) { n ->
            val old = s.current?.entryId
            s = prepared(big, s, event(n.toLong(), EventKind.MANUAL_NEXT))
            assertTrue(s.current?.entryId in setOf("a", "b", "c")); assertNotEquals(old, s.current?.entryId)
        }
    }
    @Test fun emptySingleAndFallback() {
        val empty = Playlist(emptyList(), cooldownMs = 0)
        var s = prepared(empty, State(), event(0))
        assertEquals(Scene(null, "builtin:default"), s.current)
        assertNull(PlaylistReducer.reduce(empty, s, event(1, EventKind.MANUAL_NEXT)).pending)
        val single = empty.copy(entries = entries.take(1))
        s = prepared(single, s, event(2, EventKind.EDIT))
        assertEquals("a", s.current?.entryId)
        assertNull(PlaylistReducer.reduce(single, s, event(3, EventKind.MANUAL_NEXT)).pending)
        assertEquals(s.current, PlaylistReducer.reduce(empty, s, event(4, EventKind.EDIT)).current)
    }
    @Test fun prepareFailureAndStaleAck() {
        val p = Playlist(entries.take(1), cooldownMs = 0)
        val a = PlaylistReducer.reduce(p, State(), event(0))
        assertNull(a.current)
        val failed = PlaylistReducer.acknowledge(a, a.generation, false)
        val fallback = PlaylistReducer.reduce(p, failed, event(1))
        assertEquals(Scene(null, "builtin:default"), fallback.pending?.scene)
        assertEquals(fallback, PlaylistReducer.acknowledge(fallback, a.generation, true))
        val applied = PlaylistReducer.acknowledge(fallback, fallback.generation, true)
        assertEquals(fallback.pending?.scene, applied.current)
        val new = PlaylistReducer.reduce(p, applied, event(2, EventKind.MANUAL_NEXT))
        assertEquals(applied.current, PlaylistReducer.acknowledge(new, new.generation, false).current)
    }
    @Test fun duplicateCooldownAndManualHold() {
        val p = Playlist(entries, durationMs = 1, cooldownMs = 5000)
        var s = prepared(p, State(), event(0))
        assertEquals(s, PlaylistReducer.reduce(p, s, event(0, EventKind.MANUAL_NEXT)))
        assertNull(PlaylistReducer.reduce(p, s, event(1)).pending)
        s = PlaylistReducer.reduce(p, s, event(2, EventKind.HOLD))
        assertNull(PlaylistReducer.reduce(p, s, event(8)).pending)
        s = prepared(p, s, event(9, EventKind.MANUAL_NEXT))
        assertEquals("b", s.current?.entryId); assertTrue(s.hold)
        s = prepared(p, s, event(15, EventKind.RESUME))
        assertEquals("c", s.current?.entryId); assertFalse(s.hold)
    }
    @Test fun visibleTimeAndRestart() {
        val p = Playlist(entries, durationMs = 2000, cooldownMs = 0)
        var s = prepared(p, State(), event(0))
        s = prepared(p, s, event(1, EventKind.VISIBILITY, visible = false))
        s = prepared(p, s, event(100, EventKind.VISIBILITY))
        assertEquals("a", s.current?.entryId); assertEquals(1000L, s.visibleMs)
        s = prepared(p, s, event(101, EventKind.RESTART, ms = 0, wall = epoch.plusSeconds(100)))
        assertEquals(1000L, s.visibleMs)
        s = prepared(p, s, event(102, ms = 1000, wall = epoch.plusSeconds(101)))
        assertEquals("b", s.current?.entryId)
    }
    @Test fun wallJumpAndRestartCatchUpOnce() {
        val p = Playlist(entries, interval = Interval.WALL, durationMs = 5000, cooldownMs = 0)
        var s = prepared(p, State(), event(0))
        s = prepared(p, s, event(1, wall = epoch.minusSeconds(60)))
        assertEquals("a", s.current?.entryId)
        s = prepared(p, s, event(2, EventKind.RESTART, ms = 0, wall = epoch.plusSeconds(1000)))
        assertEquals("b", s.current?.entryId)
        s = prepared(p, s, event(3, ms = 1000, wall = epoch.plusSeconds(1001)))
        assertEquals("b", s.current?.entryId)
    }
    @Test fun overnightAndDstOverlap() {
        val monday = Condition.Window(setOf(DayOfWeek.MONDAY), LocalTime.of(22,0), LocalTime.of(2,0))
        assertTrue(monday.matches(event(0, wall = Instant.parse("2026-01-06T01:00:00Z")).context, false))
        assertFalse(monday.matches(event(0, wall = Instant.parse("2026-01-06T02:00:00Z")).context, false))
        val sunday = Condition.Window(setOf(DayOfWeek.SUNDAY), LocalTime.of(2,0), LocalTime.of(3,0))
        val berlin = ZoneId.of("Europe/Berlin")
        assertTrue(sunday.matches(event(0, wall = Instant.parse("2026-10-25T00:30:00Z"), zone = berlin).context, false))
        assertTrue(sunday.matches(event(0, wall = Instant.parse("2026-10-25T01:30:00Z"), zone = berlin).context, false))
        assertFalse(sunday.matches(event(0, wall = Instant.parse("2026-03-29T01:30:00Z"), zone = berlin).context, false))
    }
    @Test fun prioritiesHysteresisAndPreviewIsolation() {
        val low = Condition.LowBattery()
        val p = Playlist(entries, cooldownMs = 0, rules = listOf(
            Rule("z", 1, EventKind.BATTERY, low, "a"),
            Rule("b", 5, EventKind.BATTERY, Condition.AnyOf(listOf(low, Condition.Charging(true))), "c"),
            Rule("a", 5, EventKind.BATTERY, Condition.All(listOf(low, Condition.Night(Theme.DARK))), "b")))
        val s = prepared(p, State(), event(0))
        var preview = prepared(p, s, event(1, EventKind.BATTERY, battery = 20))
        assertEquals("b", preview.current?.entryId); assertEquals("a", s.current?.entryId)
        preview = prepared(p, preview, event(2, EventKind.BATTERY, battery = 24))
        assertTrue(preview.low)
        preview = prepared(p, preview, event(3, EventKind.BATTERY, battery = 25, charging = true))
        assertFalse(preview.low); assertEquals("c", preview.current?.entryId)
    }
    @Test fun editCancelsPendingAndGenerationSurvivesRestart() {
        val p = Playlist(entries, cooldownMs = 0)
        val a = PlaylistReducer.reduce(p, State(), event(0))
        val b = PlaylistReducer.reduce(p.copy(entries = entries.drop(1)), a, event(1, EventKind.EDIT))
        assertEquals("b", b.pending?.scene?.entryId)
        assertEquals(b, PlaylistReducer.acknowledge(b, a.generation, true))
        val c = PlaylistReducer.reduce(p, b, event(2, EventKind.RESTART, ms = 0))
        assertTrue(c.generation > b.generation)
        assertEquals(c, PlaylistReducer.acknowledge(c, b.generation, true))
    }
}
