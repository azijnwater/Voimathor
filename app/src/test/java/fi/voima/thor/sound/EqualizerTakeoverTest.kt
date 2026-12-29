package fi.voima.thor.sound

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EqualizerTakeoverTest {
    /** Android's one engine with the apps in line for it, as in its Effects.cpp. */
    private inner class Android {
        val line = mutableListOf<Handle>()
        var levels = EqualizerLevels(FLAT, false)
        var deaf = false

        fun add(handle: Handle) {
            val before = line.firstOrNull()
            line.add(line.indexOfFirst { it.priority <= handle.priority }.let { if (it < 0) line.size else it }, handle)
            if (before != null && line.first() !== before) before.control(false)
        }

        fun remove(handle: Handle) {
            val had = line.firstOrNull() === handle
            line.remove(handle)
            if (line.isEmpty()) levels = EqualizerLevels(FLAT, false) else if (had) line.first().control(true)
        }

        fun write(handle: Handle, to: EqualizerLevels) {
            check(line.first() === handle) { "no control" }
            if (!deaf) levels = to
            line.filter { it !== handle }.forEach { it.heard() }
        }
    }

    private class Handle(val priority: Int, val control: (Boolean) -> Unit = {}, val heard: () -> Unit = {})

    private inner class Sound : EqualizerSound {
        var exists = true
        var other = false
        var changed = {}
        var died = {}
        var back = {}
        var time = 0L
        val queue = mutableMapOf<Runnable, Long>()
        val marks = mutableListOf<Boolean>()

        override fun exists() = exists
        override fun otherAppInstalled() = other
        override fun watch(changed: () -> Unit, died: () -> Unit, back: () -> Unit) { this.changed = changed; this.died = died; this.back = back }
        override fun unwatch() { changed = {}; died = {}; back = {} }
        override fun later(ms: Long, what: Runnable) { queue[what] = time + ms }
        override fun cancel(what: Runnable) { queue.remove(what) }
        override fun now() = time
        override fun mark(ours: Boolean) { marks += ours }
        override fun log(line: String) = Unit

        override fun open(changed: () -> Unit) = object : EqualizerEngine {
            val listener = Handle(-2, { changed() }, changed).also(android::add)
            override val centres = EQUALIZER_HZ
            override fun read() = android.levels
            override val alone get() = android.line.first() === listener
            override fun take(control: (Boolean) -> Unit) = object : EqualizerHold {
                val handle = Handle(-1, control).also(android::add)
                override val ours get() = android.line.first() === handle
                override fun write(levels: EqualizerLevels) { writes++; android.write(handle, levels) }
                override fun close() = android.remove(handle)
            }
            override fun close() = android.remove(listener)
        }

        fun pass(ms: Long) {
            val end = time + ms
            while (true) {
                val (what, at) = queue.minByOrNull { it.value }?.takeIf { it.value <= end } ?: break
                queue.remove(what)
                time = at
                what.run()
            }
            time = end
        }
    }

    private class Kept : KeptEqualizer {
        override var theirs: EqualizerLevels? = null
        override var ours: List<List<Int>> = emptyList()
        override fun clear() { theirs = null; ours = emptyList() }
    }

    private var writes = 0
    private val android = Android()
    private val sound = Sound()
    private val kept = Kept()
    private val state = MutableStateFlow(EqualizerState.OFF)
    private val found = mutableListOf<List<Int>>()
    private var takeover = EqualizerTakeover(sound, kept, state) { found += it }

    private val bass = EqualizerPreset.BASS.curve!!
    private val soft = EqualizerPreset.SOFT.curve!!
    private fun played(curve: List<Int>) = EqualizerLevels(EqualizerFit(EQUALIZER_HZ).levels(curve), true)

    private val aynLevels = EqualizerLevels(listOf(9, 4, 0, 0, 0, 0, 0, 0, 0, 3), true)
    private var ayn = Handle(-1)

    private fun aynStarts(levels: EqualizerLevels = aynLevels) {
        ayn = Handle(-1).also(android::add)
        android.write(ayn, levels)
    }

    /** What the player may do in AYN's screen at any moment, and crashes it without the control. */
    private fun assertAynCanWrite() = assertTrue("AYN's app has the control", android.line.first() === ayn)

    @Test fun takesOverAynsAndGivesItBack() {
        aynStarts()
        takeover.turnOn(bass)
        assertEquals(EqualizerState.ON, state.value)
        assertEquals(played(bass), android.levels)
        assertEquals("the player's own curve starts from it", listOf(EqualizerFit(EQUALIZER_HZ).curve(aynLevels.db)), found)
        sound.pass(2_000)
        assertAynCanWrite()
        assertEquals("stays without the control", played(bass), android.levels)
        assertEquals("nothing left to do", 0, sound.queue.size)
        takeover.turnOff()
        assertEquals(aynLevels, android.levels)
        assertEquals("only AYN's is left", listOf(ayn), android.line)
        assertEquals(EqualizerState.OFF, state.value)
        assertEquals(listOf(true, false), sound.marks)
        assertNull(kept.theirs)
    }

    @Test fun aynsThatWasOffIsOffAgain() {
        aynStarts(EqualizerLevels(FLAT, false))
        takeover.turnOn(bass)
        takeover.turnOff()
        assertEquals(EqualizerLevels(FLAT, false), android.levels)
        assertTrue("nothing to start from", found.isEmpty())
    }

    @Test fun aSliderIsHeardAtOnceWithOneHandle() {
        aynStarts()
        takeover.turnOn(FLAT)
        repeat(10) { db ->
            val curve = FLAT.toMutableList().also { it[0] = db + 1 }
            takeover.play(curve)
            assertEquals(played(curve), android.levels)
            assertEquals(3, android.line.size)
            sound.pass(50)
        }
        takeover.turnOff()
        assertEquals("AYN's are not mixed up with ours", aynLevels, android.levels)
    }

    @Test fun aynsAppStartingAgainIsWrittenOver() {
        aynStarts()
        takeover.turnOn(bass)
        sound.pass(2_000)
        android.remove(ayn)
        assertEquals("nothing is lost while it is gone", played(bass), android.levels)
        aynStarts()
        sound.pass(2_000)
        assertEquals(played(bass), android.levels)
        assertAynCanWrite()
        assertEquals(EqualizerState.ON, state.value)
    }

    @Test fun whatThePlayerPicksInAynsScreenComesBackLater() {
        aynStarts()
        takeover.turnOn(bass)
        sound.pass(2_000)
        val next = EqualizerLevels(listOf(0, 0, 0, 0, 0, 0, 0, 0, 5, 5), true)
        android.write(ayn, next)
        sound.pass(2_000)
        assertEquals(played(bass), android.levels)
        takeover.turnOff()
        assertEquals(next, android.levels)
    }

    @Test fun aynsSwitchTurnedOffWithOurLevelsInItStaysOffLater() {
        aynStarts()
        takeover.turnOn(bass)
        sound.pass(2_000)
        android.write(ayn, android.levels.copy(on = false))
        sound.pass(2_000)
        assertEquals(played(bass), android.levels)
        takeover.turnOff()
        assertEquals(aynLevels.copy(on = false), android.levels)
    }

    @Test fun doesNotFightAnAppThatKeepsWriting() {
        aynStarts()
        takeover.turnOn(bass)
        sound.pass(2_000)
        writes = 0
        repeat(100) { android.write(ayn, aynLevels); sound.pass(2_000) }
        assertTrue("$writes writes in 200 seconds", writes in 6..70)
        sound.pass(60_000)
        assertEquals("ours again once it is quiet", played(bass), android.levels)
    }

    @Test fun aKilledProcessKnowsItsOwnLevelsAgain() {
        aynStarts()
        takeover.turnOn(bass)
        sound.pass(2_000)
        android.line.retainAll { it === ayn }
        sound.queue.clear()
        takeover = EqualizerTakeover(sound, kept, state) { found += it }
        takeover.turnOn(soft)
        assertEquals(played(soft), android.levels)
        assertEquals("found only the first time", 1, found.size)
        android.line.retainAll { it === ayn }
        sound.queue.clear()
        // Off in the meantime, as after a restored backup.
        EqualizerTakeover(sound, kept, state) { found += it }.turnOff()
        assertEquals(aynLevels, android.levels)
        assertEquals(listOf(ayn), android.line)
    }

    @Test fun anotherAppWithTheEqualizerKeepsItUntilItLeaves() {
        aynStarts()
        val other = Handle(0).also(android::add)
        val theirs = EqualizerLevels(FLAT.map { -3 }, true)
        android.write(other, theirs)
        takeover.turnOn(bass)
        assertEquals(EqualizerState.OTHER_APP, state.value)
        sound.pass(60_000)
        assertEquals(theirs, android.levels)
        android.remove(other)
        assertEquals(EqualizerState.ON, state.value)
        assertEquals(played(bass), android.levels)
        takeover.turnOff()
        assertFalse("the other app's levels are not AYN's", android.levels.db == theirs.db)
    }

    @Test fun stepsAsideForAnotherSoundApp() {
        aynStarts()
        takeover.turnOn(bass)
        sound.other = true
        sound.changed()
        assertEquals(EqualizerState.OTHER_APP, state.value)
        assertEquals(aynLevels, android.levels)
        assertEquals(listOf(ayn), android.line)
        takeover.play(soft)
        assertEquals(aynLevels, android.levels)
        sound.other = false
        sound.changed()
        assertEquals(EqualizerState.ON, state.value)
        assertEquals(played(soft), android.levels)
    }

    @Test fun comesBackOnceAfterTheSoundServiceCrashed() {
        aynStarts()
        takeover.turnOn(bass)
        fun crash() {
            android.line.clear()
            android.levels = EqualizerLevels(FLAT, false)
            sound.died()
        }
        crash()
        sound.back()
        assertEquals(EqualizerState.ON, state.value)
        assertEquals(played(bass), android.levels)
        assertEquals("Android's own levels are not AYN's", aynLevels, kept.theirs)
        crash()
        assertEquals(EqualizerState.FAILED, state.value)
        assertTrue(sound.queue.isEmpty() && android.line.isEmpty())
    }

    @Test fun saysSoWhenTheLevelsDoNotStick() {
        aynStarts()
        android.deaf = true
        takeover.turnOn(bass)
        sound.pass(5_000)
        assertEquals(EqualizerState.FAILED, state.value)
        assertEquals("the control is not kept", listOf(ayn), android.line)
        assertTrue(sound.queue.isEmpty())
        android.deaf = false
        takeover.turnOn(bass)
        assertEquals("another try works", EqualizerState.ON, state.value)
    }

    @Test fun saysSoWhenThereIsNoEqualizer() {
        sound.exists = false
        takeover.turnOn(bass)
        assertEquals(EqualizerState.MISSING, state.value)
        assertTrue(android.line.isEmpty())
    }
}
