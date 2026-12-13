package com.dsh.srbt

import com.dsh.srbt.model.ListenerRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenerRegistryTest {
    private interface Probe {
        fun ping(value: Int)
    }

    private class RecordingProbe : Probe {
        var calls = 0
        override fun ping(value: Int) {
            calls++
        }
    }

    @Test
    fun addIsIdempotentAndRemoveIsPaired() {
        val registry = ListenerRegistry<Probe>()
        val probe = RecordingProbe()
        assertTrue(registry.add(probe))
        assertFalse(registry.add(probe))
        registry.forEach { it.ping(1) }
        assertEquals(1, probe.calls)
        assertTrue(registry.remove(probe))
        assertFalse(registry.remove(probe))
        registry.forEach { it.ping(2) }
        assertEquals(1, probe.calls)
        assertTrue(registry.isEmpty())
    }

    @Test
    fun failingListenerDoesNotBlockOthers() {
        val registry = ListenerRegistry<Probe>()
        var other = 0
        registry.add(object : Probe {
            override fun ping(value: Int) = throw IllegalStateException("boom")
        })
        registry.add(object : Probe {
            override fun ping(value: Int) {
                other++
            }
        })
        registry.forEach { it.ping(1) }
        assertEquals(1, other)
    }

    @Test
    fun snapshotIsStableWhileIterating() {
        val registry = ListenerRegistry<Probe>()
        val first = RecordingProbe()
        val second = RecordingProbe()
        registry.add(first)
        val snapshot = registry.snapshot()
        registry.add(second)
        assertEquals(1, snapshot.size)
        assertEquals(2, registry.size())
    }
}
