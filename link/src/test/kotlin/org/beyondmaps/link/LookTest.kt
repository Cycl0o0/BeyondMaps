package org.beyondmaps.link

import org.junit.Assert.assertEquals
import org.junit.Test

class LookTest {
    @Test
    fun thePhoneMaySendItsTokenWithTheTheme() {
        val look = WatchLook("teal", "pk.of-the-phone")
        assertEquals(look, Link.read(WatchLook.serializer(), Link.write(WatchLook.serializer(), look)))
        // A phone with none to give says nothing of it, as the phones of before did.
        assertEquals("""{"palette":"teal"}""", Link.write(WatchLook.serializer(), WatchLook("teal")).decodeToString())
        assertEquals(WatchLook("teal"), Link.read(WatchLook.serializer(), """{"palette":"teal"}""".encodeToByteArray()))
    }
}
