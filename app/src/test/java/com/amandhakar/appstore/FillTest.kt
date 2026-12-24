package com.amandhakar.appstore

import org.junit.Assert.assertEquals
import org.junit.Test

class FillTest {
    @Test
    fun `each download step has its own look`() {
        assertEquals(FillPhase.Idle, Fill.phase(null))
        assertEquals(FillPhase.Waiting, Fill.phase(DownloadState.Queued))
        assertEquals(FillPhase.Waiting, Fill.phase(DownloadState.Downloading(0, 0)))
        assertEquals(FillPhase.Rocking, Fill.phase(DownloadState.Downloading(10, 0)))
        assertEquals(FillPhase.Filling, Fill.phase(DownloadState.Downloading(0, 100)))
        assertEquals(FillPhase.Installing, Fill.phase(DownloadState.Installing))
        assertEquals(FillPhase.Done, Fill.phase(DownloadState.Confirm))
        assertEquals(FillPhase.Failed, Fill.phase(DownloadState.Failed("no")))
    }

    @Test
    fun `the wave is flat at both ends`() {
        assertEquals(0f, Fill.waveHeight(0f, 4f), 0.001f)
        assertEquals(0f, Fill.waveHeight(1f, 4f), 0.001f)
        assertEquals(2f, Fill.waveHeight(0.025f, 4f), 0.001f)
        assertEquals(4f, Fill.waveHeight(0.5f, 4f), 0.001f)
    }

    @Test
    fun `without animations the level moves in 5 percent steps`() {
        assertEquals(0.45f, Fill.stepped(0.44f), 0.001f)
        assertEquals(1f, Fill.stepped(0.99f), 0.001f)
    }
}
