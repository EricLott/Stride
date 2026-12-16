package run.companion

import android.content.Context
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
@Config(sdk=[33])
class TranscriptMigrationTest {
    @Test fun upgradeKeepsHistoryAndSettingsAndSeparatesBookmarkedRuns()=runBlocking {
        val context=RuntimeEnvironment.getApplication()
        val name="transcript-migration.db"
        context.openOrCreateDatabase(name,Context.MODE_PRIVATE,null).use { old ->
            old.execSQL("CREATE TABLE Workout (id INTEGER NOT NULL PRIMARY KEY, ms INTEGER NOT NULL, meters REAL NOT NULL, status TEXT NOT NULL)")
            old.execSQL("CREATE TABLE Setting (owner TEXT NOT NULL, name TEXT NOT NULL, value TEXT NOT NULL, PRIMARY KEY(owner,name))")
            old.execSQL("INSERT INTO Workout VALUES(71,60000,150.0,'Finished')")
            old.execSQL("INSERT INTO Setting VALUES('App','profile','Scout')")
            old.version=1
        }
        val db=Room.databaseBuilder(context,Data::class.java,name)
            .addMigrations(*Data.MIGRATIONS).allowMainThreadQueries().build()
        try {
            val store=db.store()
            assertEquals("Scout",store.settings().first().setting("App","profile"))
            assertEquals(Workout(71,60000,150.0,"Finished"),store.history().first().single())
            assertTrue(store.transcriptRunIds().first().isEmpty())
            val coach=TranscriptEntry(72,"reply","coach","Six minutes per kilometer.",10000)
            val marker=TranscriptEntry(72,"bookmark","runner","Mark that.",13000,true)
            store.save(Workout(72,20000,40.0,"Interrupted"))
            store.save(Workout(73,20000,40.0,"Finished"))
            store.saveTranscript(marker)
            store.saveTranscript(coach)
            store.saveTranscript(marker)
            store.saveTranscript(marker.copy(runId=73))
            assertEquals(listOf(coach,marker),store.transcript(72).first())
            assertEquals(setOf(72L,73L),store.transcriptRunIds().first().toSet())
            assertTrue(store.transcript(71).first().isEmpty())
            assertTrue(marker.transcriptHeading().contains("Bookmark"))
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
