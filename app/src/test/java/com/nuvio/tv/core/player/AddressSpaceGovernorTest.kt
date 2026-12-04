package com.nuvio.tv.core.player

import org.junit.Assert.assertEquals
import org.junit.Test

class AddressSpaceGovernorTest {
    private fun s(vm: Long) = AddressSpaceGovernor.Sample(vm, vm)

    @Test
    fun `below the soft limit the configured budget stands`() {
        assertEquals(132L, AddressSpaceGovernor.wouldAllowBudgetMb(s(2_620), 132, 120))
    }

    @Test
    fun `in the soft zone the budget steps below what is allocated`() {
        assertEquals(88L, AddressSpaceGovernor.wouldAllowBudgetMb(s(2_670), 302, 120))
    }

    @Test
    fun `the soft step never goes under the floor or over the configured budget`() {
        assertEquals(48L, AddressSpaceGovernor.wouldAllowBudgetMb(s(2_670), 302, 60))
        assertEquals(132L, AddressSpaceGovernor.wouldAllowBudgetMb(s(2_670), 132, 300))
    }

    @Test
    fun `once reduced it holds until a margin under the soft limit`() {
        assertEquals(88L, AddressSpaceGovernor.wouldAllowBudgetMb(s(2_610), 302, 80, currentlyReducedToMb = 88))
        assertEquals(302L, AddressSpaceGovernor.wouldAllowBudgetMb(s(2_590), 302, 80, currentlyReducedToMb = 88))
    }

    @Test
    fun `a brief spike over the soft limit is ignored, a sustained one is not`() {
        val soft = AddressSpaceGovernor.DEFAULT_SOFT_LIMIT_MB
        val hard = AddressSpaceGovernor.DEFAULT_HARD_LIMIT_MB
        // Single-sample spike over soft limit is clamped under soft.
        assertEquals(soft - 1, AddressSpaceGovernor.debounced(s(2_670), 1, soft, hard).vmSizeMb)
        // Sustained spike (SUSTAIN_SAMPLES = 2) passes through.
        assertEquals(2_670L, AddressSpaceGovernor.debounced(s(2_670), AddressSpaceGovernor.SUSTAIN_SAMPLES, soft, hard).vmSizeMb)
        // Below the soft limit and past the hard limit pass through untouched.
        assertEquals(2_620L, AddressSpaceGovernor.debounced(s(2_620), 0, soft, hard).vmSizeMb)
        assertEquals(2_740L, AddressSpaceGovernor.debounced(s(2_740), 1, soft, hard).vmSizeMb)
    }

    @Test
    fun `past the hard limit it drops to the floor`() {
        assertEquals(48L, AddressSpaceGovernor.wouldAllowBudgetMb(s(2_740), 302, 250))
    }
}
