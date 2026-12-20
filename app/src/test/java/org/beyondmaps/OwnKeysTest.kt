package org.beyondmaps

import org.beyondmaps.data.Door
import org.beyondmaps.data.OwnKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The keys a person types in the app: what may be kept, and how it is written before the phone seals it. */
class OwnKeysTest {
    @Test
    fun mapboxIsGivenItsPublicTokenAndNeverASecretOne() {
        assertNull(OwnKeys.wrong(Door.Mapbox, "pk.eyJ1Ijoic2VsZW5lIn0.aBc_DeF-123"))
        assertEquals(OwnKeys.Wrong.Secret, OwnKeys.wrong(Door.Mapbox, "sk.eyJ1Ijoic2VsZW5lIn0.aBc_DeF-123"))
        assertEquals(OwnKeys.Wrong.Secret, OwnKeys.wrong(Door.Mapbox, "tk.eyJ1Ijoic2VsZW5lIn0"))
        // A field left empty is a service left to the build's key, or without one.
        assertNull(OwnKeys.wrong(Door.Mapbox, ""))
        // The others have no such prefix.
        assertNull(OwnKeys.wrong(Door.Here, "sk.eyJ1Ijoic2VsZW5lIn0"))
    }

    @Test
    fun whatIsNotMadeLikeAKeyIsNotKept() {
        for (key in listOf("AAPK0123abcd-EFGH_ijkl", "xai-0123ABCDabcd", "zpka_0123abcd+/=", "0123456789ABCDEF0123456789ABCDEF")) assertNull(key, OwnKeys.wrong(Door.Esri, key))
        for (key in listOf("two words", "clé", "a\nb", "\"quoted\"", "k".repeat(601))) assertEquals(key, OwnKeys.Wrong.Shape, OwnKeys.wrong(Door.Esri, key))
        // What is wrong with its making is said before what is wrong with its kind.
        assertEquals(OwnKeys.Wrong.Shape, OwnKeys.wrong(Door.Mapbox, "sk.with a space"))
    }

    @Test
    fun theKeysAreWrittenByTheNamesOfTheirServices() {
        val keys = mapOf(Door.Here to "h-1", Door.Grok to "xai-2")
        assertEquals("""{"here":"h-1","grok":"xai-2"}""", OwnKeys.write(keys))
        assertEquals(keys, OwnKeys.read(OwnKeys.write(keys)))
        // A service this version does not know is left where it is.
        assertEquals(mapOf(Door.Here to "h-1"), OwnKeys.read("""{"here":"h-1","elsewhere":"x"}"""))
        assertEquals(emptyMap<Door, String>(), OwnKeys.read("[]"))
    }
}
