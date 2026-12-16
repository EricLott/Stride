package run.companion

import androidx.room.Room
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PersonaTest {
    @Test fun profilesCannotImpersonateResearchOrSharedSettings() {
        for (label in listOf("river", "Scout", RD_PROFILE, "App", "ALL", "  ", "A|B", "A\nB", "A".repeat(25))) {
            assertTrue(runCatching { Persona.create(label, PersonaStyle.Quiet) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertFalse(isPersonaId("All"))
        assertFalse(isPersonaId("custom:$RD_PROFILE"))
        val rows = listOf(Setting("River", "Persona", "Quiet|$RD_PROFILE"))
        assertEquals("River", rows.persona("River").name)
        assertEquals(PersonaStyle.Steady, rows.persona("River").style)
        assertEquals(PersonaStyle.Upbeat, rows.persona("Scout").style)
        assertEquals(PersonaStyle.Quiet, rows.persona(RD_PROFILE).style)
        assertEquals(PersonaStyle.Relaxed, rows.persona("Cedar").style)
        assertEquals(PersonaStyle.Intense, rows.persona("Blaze").style)
        assertTrue(rows.customPersonas().isEmpty())
    }

    @Test fun renameKeepsOwnNotesAndDisplayWhileSwitchingInvalidatesOldWrites() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), Data::class.java)
            .allowMainThreadQueries().build()
        try {
            val store = db.store()
            val river = store.personaRows().persona("River")
            val mellow = river.copy(style = PersonaStyle.Relaxed)
            assertTrue(store.savePersona("River", river, mellow))
            assertFalse(store.savePersona("River", river, river))
            val coach = Persona.create("Max", PersonaStyle.Intense)
            assertTrue(store.savePersona("River", null, coach))
            assertFalse(store.savePersona("River", null, Persona.create("MAX", PersonaStyle.Upbeat)))
            assertTrue(store.addMemory(CoachMemory("n", "River", "River private note")))
            store.save(Setting("App", "profile", coach.id))
            assertFalse(store.savePersona("River", mellow, river))
            assertFalse(store.addMemory(CoachMemory("old", "River", "Stale")))
            assertTrue(store.addMemory(CoachMemory("n", coach.id, "Do hill repeats")))
            val display = RunDisplay(listOf(RunField.DistancePercent), meters = 5000)
            val defaults=LiveVoice().encode()
            val voice=LiveVoice("Charon",tuning=mapOf("topK" to "12","temperature" to "0.9"))
            assertFalse(store.saveLiveVoice("River",defaults,voice.encode()))
            assertTrue(store.saveLiveVoice(coach.id,defaults,voice.encode()))
            assertFalse(store.saveLiveVoice(coach.id,defaults,defaults))
            assertTrue(store.saveRunDisplay(coach.id, RunDisplay(), display))
            val renamed = coach.copy(name = "Alex", style = PersonaStyle.Steady)
            assertTrue(store.savePersona(coach.id, coach, renamed))
            val config = store.settings().first()
            assertEquals(listOf(renamed), config.customPersonas())
            assertEquals(renamed, config.persona(coach.id))
            assertEquals(mellow, config.persona("River"))
            assertNotEquals(renamed.instructions, coach.instructions)
            assertEquals(display, config.runDisplay(renamed.id))
            assertEquals(voice, config.liveVoice(renamed.id))
            assertEquals(LiveVoice(), config.liveVoice("River"))
            assertEquals(RunDisplay(), config.runDisplay("River"))
            val context = store.coachContext(renamed.id, CoachAccess(personal = true), Live())
            assertEquals("Alex", context.getString("profile"))
            assertTrue(context.toString().contains("Do hill repeats"))
            assertFalse(context.toString().contains("River private note"))
            assertFalse(context.toString().contains(coach.id))
            assertTrue(store.memories(RD_PROFILE).first().isEmpty())
        } finally { db.close() }
    }
}
