package com.dsh.watchreader.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class ReaderModelsTest {
    private class TrackedModel : ViewModel() {
        var clears = 0
            private set

        override fun onCleared() { clears++ }
    }

    private class OtherModel : ViewModel()

    @Test fun recreatingUiWithSameOwnerReusesModel() {
        val owner = ReaderModelStore()
        val first = owner.model { TrackedModel() }
        val afterRecreation = owner.model<TrackedModel> { error("The existing model must be reused") }

        assertSame(first, afterRecreation)
        assertEquals(0, first.clears)
        owner.clear()
        owner.clear()
        assertEquals(1, first.clears)
    }

    @Test fun closingOneOwnerLeavesAnotherOwnerIntact() {
        val firstOwner = ReaderModelStore()
        val secondOwner = ReaderModelStore()
        val first = firstOwner.model { TrackedModel() }
        val second = secondOwner.model { TrackedModel() }

        assertNotSame(first, second)
        firstOwner.clear()
        assertEquals(1, first.clears)
        assertEquals(0, second.clears)
        secondOwner.clear()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun clearingOwnerCancelsModelWork() {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            val owner = ReaderModelStore()
            val tracked = owner.model { TrackedModel() }
            var cleanupCount = 0
            val job = tracked.viewModelScope.launch {
                try {
                    awaitCancellation()
                } finally {
                    cleanupCount++
                }
            }
            dispatcher.scheduler.runCurrent()
            owner.clear()
            dispatcher.scheduler.runCurrent()

            assertEquals(true, job.isCancelled)
            assertEquals(1, cleanupCount)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun factoryRejectsAnUnrelatedTypeBeforeCallingConstructor() {
        val factory = ReaderModelFactory(TrackedModel::class.java) { error("Unexpected construction") }

        assertThrows(IllegalArgumentException::class.java) { factory.create(OtherModel::class.java) }
    }
}
