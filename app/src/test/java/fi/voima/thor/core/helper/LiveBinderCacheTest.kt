package fi.voima.thor.core.helper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LiveBinderCacheTest {
    private class FakeBinder(var alive: Boolean = true)

    @Test fun retriesAfterEarlyBootNullAndCachesOnceAvailable() {
        var lookups = 0
        var service: FakeBinder? = null
        val cache = LiveBinderCache(isAlive = { it.alive }, lookup = { lookups++; service })

        assertNull(cache.get())
        assertEquals(1, lookups)

        val first = FakeBinder(alive = true)
        service = first
        assertSame(first, cache.get())
        assertSame(first, cache.get())
        assertEquals("live binder stays cached", 2, lookups)
    }

    @Test fun reacquiresWhenBinderDiesOrIsInvalidated() {
        var lookups = 0
        val first = FakeBinder(alive = true)
        val second = FakeBinder(alive = true)
        val third = FakeBinder(alive = true)
        var current: FakeBinder? = first
        val cache = LiveBinderCache(isAlive = { it.alive }, lookup = { lookups++; current })

        assertSame(first, cache.get())
        assertEquals(1, lookups)

        // SurfaceFlinger restarts: first binder dies, second is returned on next lookup.
        first.alive = false
        current = second
        assertSame(second, cache.get())
        assertEquals(2, lookups)

        // Invalidate on a stale reference does not clear the newer binder.
        cache.invalidate(first)
        assertSame(second, cache.get())
        assertEquals(2, lookups)

        // Invalidate on the current binder (e.g. dump threw DeadObjectException) forces a fresh lookup.
        current = third
        cache.invalidate(second)
        assertSame(third, cache.get())
        assertEquals(3, lookups)
    }
}
