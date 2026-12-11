package com.volna.music.data.network

import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkKindTest {
    @Test fun `no internet capability is offline`() =
        assertEquals(NetworkKind.OFFLINE, NetworkKind.classify(false, true, false, true))

    @Test fun `unmetered wifi is wifi`() =
        assertEquals(NetworkKind(true, true), NetworkKind.classify(true, true, false, true))

    @Test fun `ethernet counts as wifi`() =
        assertEquals(NetworkKind(true, true), NetworkKind.classify(true, false, true, true))

    @Test fun `metered wifi (hotspot) is treated as mobile`() =
        assertEquals(NetworkKind(true, false), NetworkKind.classify(true, true, false, false))

    @Test fun `cellular is online but not wifi`() =
        assertEquals(NetworkKind(true, false), NetworkKind.classify(true, false, false, false))
}
