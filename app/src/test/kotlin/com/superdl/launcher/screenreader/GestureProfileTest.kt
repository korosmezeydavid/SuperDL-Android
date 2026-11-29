package com.superdl.launcher.screenreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureProfileTest {

    private fun profile(vararg bindings: GestureBinding) = CustomGestureProfile(
        id = "p1",
        name = "Fel és le",
        description = "",
        author = "Dávid",
        base = "VOICE_OVER",
        bindings = bindings.toList()
    )

    @Test fun aGestureBelongsToOneCommand() {
        val saved = GestureProfiles.assign(profile(), "swipe_up", "previous", replace = false)
        assertTrue(saved is AssignResult.Saved)
        val again = GestureProfiles.assign(
            (saved as AssignResult.Saved).profile, "swipe_up", "next", replace = false
        )
        assertTrue(again is AssignResult.Occupied)
        assertEquals("previous", (again as AssignResult.Occupied).command)
    }

    @Test fun replacingFreesThePreviousCommand() {
        val first = (GestureProfiles.assign(profile(), "swipe_up", "previous", false) as AssignResult.Saved).profile
        val second = GestureProfiles.assign(first, "swipe_up", "next", replace = true) as AssignResult.Saved
        assertEquals("next", GestureProfiles.commandFor(second.profile, "swipe_up"))
        assertNull(GestureProfiles.gestureFor(second.profile, "previous"))
    }

    @Test fun aCommandKeepsOnlyItsLatestGesture() {
        val first = (GestureProfiles.assign(profile(), "swipe_left", "back", false) as AssignResult.Saved).profile
        val second = GestureProfiles.assign(first, "swipe_down", "back", false) as AssignResult.Saved
        assertEquals("swipe_down", GestureProfiles.gestureFor(second.profile, "back"))
        assertNull(GestureProfiles.commandFor(second.profile, "swipe_left"))
    }

    @Test fun theExitTapCannotBeAssigned() {
        val result = GestureProfiles.assign(profile(), GestureVocabulary.RESERVED_GESTURE, "back", true)
        assertTrue(result is AssignResult.Reserved)
    }

    @Test fun aSharedFileRoundTrips() {
        val original = profile(GestureBinding("swipe_down", "next"), GestureBinding("z", "back"))
        val parsed = GestureProfiles.parseDocument(GestureProfiles.exportPack(listOf(original)))
        assertEquals(listOf(original), parsed?.map { it.profile })
    }

    @Test fun aSingleProfileFileIsAccepted() {
        val text = """
            {"formatum":1,"nev":"Saját","minta":"VOICE_OVER","hozzarendelesek":[
              {"mozdulat":"swipe_up","parancs":"previous"}
            ]}
        """.trimIndent()
        val parsed = GestureProfiles.parseDocument(text)?.single()
        assertEquals("previous", parsed?.profile?.bindings?.single()?.command)
    }

    @Test fun anUnknownCommandIsSkipped() {
        val text = """
            {"formatum":1,"id":"a","nev":"Saját","minta":"TALKBACK","hozzarendelesek":[
              {"mozdulat":"swipe_up","parancs":"nincs_ilyen"},
              {"mozdulat":"swipe_down","parancs":"next"}
            ]}
        """.trimIndent()
        val parsed = GestureProfiles.parseDocument(text)?.single()
        assertEquals(1, parsed?.skipped)
        assertEquals("next", parsed?.profile?.bindings?.single()?.command)
    }

    @Test fun aNewerFormatIsLeftUnread() {
        assertNull(GestureProfiles.parseDocument("""{"formatum":99,"profilok":[]}"""))
    }
}
