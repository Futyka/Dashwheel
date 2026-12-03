package com.openauto.dash

import org.junit.Assert.assertEquals
import org.junit.Test

class PendingReportTest {

    private val line = "Problem-2026-12-03-17-00-00\t1000\tl'écran 2 reste noir"
    private val ten = 600_000L

    @Test
    fun waitsForAPcWithinItsTime() {
        assertEquals(PendingReport.Fate.Keep, PendingReport.fate(line, listOf("Problem-2026-12-03-17-00-00.txt"), 1000 + ten - 1, ten))
    }

    @Test
    fun goesToGithubWhenNoPcTookIt() {
        assertEquals(
            PendingReport.Fate.Post("Problem-2026-12-03-17-00-00", "l'écran 2 reste noir"),
            PendingReport.fate(line, listOf("Problem-2026-12-03-17-00-00.txt"), 1000 + ten, ten)
        )
    }

    @Test
    fun forgottenOnceTakenOrGone() {
        val taken = listOf("Problem-2026-12-03-17-00-00.txt", "Problem-2026-12-03-17-00-00.taken")
        assertEquals(PendingReport.Fate.Drop, PendingReport.fate(line, taken, 1000 + ten, ten))
        assertEquals(PendingReport.Fate.Drop, PendingReport.fate(line, emptyList(), 1000 + ten, ten))
    }
}
