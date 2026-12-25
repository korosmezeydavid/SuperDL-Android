package com.superdl.launcher.screenreader

import org.junit.Assert.*
import org.junit.Test

class AppGestureProfilePolicyTest {
    private val first = CustomGestureProfile("a", "TikTok saját", "", "", "VOICE_OVER", listOf(GestureBinding("swipe_up", "copy")))
    private val second = first.copy(id = "b", name = "Messenger saját", bindings = listOf(GestureBinding("swipe_up", "next")))
    private val own = listOf(first, second)

    @Test fun anUnassignedAppFollowsTheGlobalProfile() {
        val result = AppGestureProfilePolicy.resolve("VOICE_OVER", null, own, 33)
        assertEquals("VOICE_OVER", result.key)
        assertEquals(AppGestureProfilePolicy.Source.DEFAULT, result.source)
    }
    @Test fun appChoiceDoesNotOverwriteTheDefault() {
        val result = AppGestureProfilePolicy.resolve("VOICE_OVER", "TALKBACK", own, 33)
        assertEquals("TALKBACK", result.key)
        assertEquals(AppGestureProfilePolicy.Source.APPLICATION, result.source)
        assertEquals("VOICE_OVER", AppGestureProfilePolicy.resolve("VOICE_OVER", null, own, 33).key)
    }
    @Test fun switchingBetweenCustomProfilesWithTheSameShellKeepsTheirIdentity() {
        val a = AppGestureProfilePolicy.resolve("SUPER_DL", "custom:a", own, 33)
        val b = AppGestureProfilePolicy.resolve("SUPER_DL", "custom:b", own, 33)
        assertEquals(a.shell, b.shell)
        assertNotEquals(a.key, b.key)
        assertEquals("a", a.customId)
        assertEquals("b", b.customId)
        assertNotEquals(GestureProfiles.commandFor(first, "swipe_up"), GestureProfiles.commandFor(second, "swipe_up"))
    }
    @Test fun deletingAnAssignedProfileFallsBackToTheActualGlobalChoice() {
        val result = AppGestureProfilePolicy.resolve("TALKBACK", "custom:a", listOf(second), 33)
        assertEquals("TALKBACK", result.key)
        assertNull(result.customId)
        assertTrue(result.unavailableAssignment)
    }
    @Test fun anUnsupportedRestoredAssignmentDoesNotEnableUnavailableGestures() {
        assertEquals("TALKBACK", AppGestureProfilePolicy.resolve("TALKBACK", "VOICE_OVER", own, 30).key)
        assertEquals("SUPER_DL", AppGestureProfilePolicy.resolve("VOICE_OVER", "TALKBACK", own, 26).key)
    }
    @Test fun brokenGlobalAndAppReferencesStillHaveASafeProfile() {
        assertEquals("SUPER_DL", AppGestureProfilePolicy.resolve("missing", "custom:missing", own, 33).key)
    }
    @Test fun practiceAndCaptureCanTemporarilyOverrideAnApp() {
        val temporary = AppGestureProfilePolicy.resolve("SUPER_DL", "TALKBACK", own, 33, "custom:a")
        assertEquals("custom:a", temporary.key)
        assertEquals(AppGestureProfilePolicy.Source.TEMPORARY, temporary.source)
        assertEquals("TALKBACK", AppGestureProfilePolicy.resolve("SUPER_DL", "TALKBACK", own, 33).key)
    }
    @Test fun aMissingTemporaryProfileDoesNotBreakTheAppAssignment() {
        assertEquals("TALKBACK", AppGestureProfilePolicy.resolve("SUPER_DL", "TALKBACK", own, 33, "custom:gone").key)
    }
    @Test fun anEmptyCustomProfileUsesAnAvailableShell() {
        val blank = first.copy(base = GestureVocabulary.EMPTY)
        assertEquals("TALKBACK", AppGestureProfilePolicy.resolve("SUPER_DL", "custom:a", listOf(blank), 33).shell)
        assertEquals("SUPER_DL", AppGestureProfilePolicy.resolve("SUPER_DL", "custom:a", listOf(blank), 26).shell)
    }
    @Test fun assignmentRemovalPreservesOtherApplicationsAndRoundTrips() {
        var raw: String? = AppGestureProfileMappings.encode(mapOf("com.example.one" to "custom:a", "com.example.two" to "TALKBACK"))
        assertTrue(AppGestureProfileMappings.update({ raw }, { raw = it; true }) { it - "com.example.one" })
        assertEquals(mapOf("com.example.two" to "TALKBACK"), AppGestureProfileMappings.decode(raw))
    }
    @Test fun failedDiskSaveRestoresEvenTheInMemoryValue() {
        val before = AppGestureProfileMappings.encode(mapOf("com.example.one" to "VOICE_OVER"))
        var raw: String? = before
        var writes = 0
        assertFalse(AppGestureProfileMappings.update({ raw }, { raw = it; ++writes > 1 }) { it + ("com.example.two" to "TALKBACK") })
        assertEquals(before, raw)
        assertEquals(2, writes)
    }
    @Test fun malformedStoredMappingsAreNotOverwritten() {
        var writes = 0
        assertFalse(AppGestureProfileMappings.update({ "broken" }, { writes++; true }) { emptyMap() })
        assertEquals(0, writes)
        assertNull(AppGestureProfileMappings.decode("{\"com.example.one\":42}"))
    }
    @Test fun customDeletionOnlyRemovesReferencesToThatProfile() {
        val values = mapOf("com.example.one" to "custom:a", "com.example.two" to "custom:b", "com.example.three" to "VOICE_OVER")
        var raw: String? = AppGestureProfileMappings.encode(values)
        assertTrue(AppGestureProfileMappings.update({ raw }, { raw=it;true }) { it.filterValues { value -> value != "custom:a" } })
        assertEquals(values - "com.example.one", AppGestureProfileMappings.decode(raw))
    }
    @Test fun followingTheAlreadyActiveDefaultDoesNotNeedADiskWrite() {
        var writes = 0
        assertTrue(AppGestureProfileMappings.update({ null }, { writes++; false }) { it })
        assertEquals(0, writes)
    }
}
