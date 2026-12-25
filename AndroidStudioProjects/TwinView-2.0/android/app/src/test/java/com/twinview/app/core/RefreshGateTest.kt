package com.twinview.app.core

import com.twinview.app.core.sync.DataChanges
import com.twinview.app.core.sync.RefreshGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RefreshGateTest {
    private var clock = 0L
    private val gate = RefreshGate(maxAgeMs = 60_000) { clock }

    @Test fun neverLoadedRefreshes() = assertTrue(gate.shouldRefresh(0))

    @Test fun noRefreshWhileLoadInFlight() {
        gate.started(0)
        assertFalse(gate.shouldRefresh(5))
    }

    @Test fun freshUnchangedDataIsNotReloaded() {
        gate.started(3); gate.finished(true)
        clock += 30_000
        assertFalse(gate.shouldRefresh(3))
    }

    @Test fun writeSinceLastLoadTriggersReload() {
        gate.started(3); gate.finished(true)
        assertTrue(gate.shouldRefresh(4))
    }

    @Test fun staleDataTriggersReload() {
        gate.started(3); gate.finished(true)
        clock += 60_000
        assertTrue(gate.shouldRefresh(3))
    }

    @Test fun failedLoadIsRetriedOnNextVisit() {
        gate.started(3); gate.finished(false)
        assertTrue(gate.shouldRefresh(3))
    }

    @Test fun writeDuringLoadTriggersReloadAfterwards() {
        gate.started(3) // version captured at start
        gate.finished(true)
        assertTrue(gate.shouldRefresh(4)) // a write landed while loading
    }

    @Test fun mutationClassification() {
        assertTrue(DataChanges.isMutation("POST", "/rest/v1/assets"))
        assertTrue(DataChanges.isMutation("PATCH", "/rest/v1/assets"))
        assertTrue(DataChanges.isMutation("DELETE", "/rest/v1/inspections"))
        assertTrue(DataChanges.isMutation("POST", "/functions/v1/inspection-summary"))
        assertTrue(DataChanges.isMutation("POST", "/storage/v1/object/asset-images/u/a/x.jpg"))
        assertFalse(DataChanges.isMutation("GET", "/rest/v1/assets"))
        assertFalse(DataChanges.isMutation("POST", "/rest/v1/rpc/dashboard_summary"))
        assertFalse(DataChanges.isMutation("POST", "/auth/v1/token"))
        assertFalse(DataChanges.isMutation("POST", "/storage/v1/object/sign/reports/u/r.csv"))
    }

    @Test fun counterIncrements() {
        val c = DataChanges()
        assertEquals(0, c.version)
        c.markChanged(); c.markChanged()
        assertEquals(2, c.version)
    }
}
