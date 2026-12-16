package run.companion

import android.content.Context
import androidx.room.Room
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

class WorkoutJournalTest {
    private fun run(id:Long,km:Double,status:String="Finished") = Workout(id,600_000,km*1000,status)
    private fun label(id:Long,shoe:String,loop:String) = RunLabels(id,shoe,loop,null)

    @Test fun shoeTotalsCountEachFinishedRunOnceAndFollowReassignedLabels() {
        val history = listOf(run(1,2.5),run(1,2.5),run(2,1.5),run(3,1.0,"Interrupted"),run(4,3.0))
        val labels = listOf(label(1," Blue   Pair ",""),label(2,"blue pair",""),label(3,"blue pair",""))
        assertEquals(listOf(ShoeMileage("blue pair",4000.0,2)),shoeMileage(history,labels))
        val changed = labels.map { if (it.runId==2L) it.copy(shoe="Red pair") else it }
        assertEquals(listOf(ShoeMileage("Blue Pair",2500.0,1),ShoeMileage("Red pair",1500.0,1)),shoeMileage(history,changed))
    }

    @Test fun loopComparisonUsesOnlyEarlierFinishedRunsWithTheSameManualName() {
        val history = listOf(run(1,3.0),run(2,2.0),run(3,3.0,"Paused"),run(4,3.1),run(4,3.1),run(5,3.0),run(6,2.9))
        val labels = (1..6).map { label(it.toLong(),"",if (it==2) "Lake" else " PARK    LOOP ") }
        assertEquals(listOf(4L,1L),priorNamedLoopRuns(history[5],"park loop",history,labels).map { it.id })
        assertTrue(priorNamedLoopRuns(history[5],"",history,labels).isEmpty())
    }

    @Test fun loadUsesFractionalActiveMinutesAndOptionalEffort() {
        assertEquals(75.75,sessionLoad(909_000,5)!!,0.000001)
        assertNull(sessionLoad(909_000,null))
        assertNull(sessionLoad(909_000,11))
        assertNull(sessionLoad(-1,3))
        assertEquals("Blue pair",WorkoutJournalEntry(1,shoe=" Blue  pair ").validatedJournal().shoe)
        assertThrows(IllegalArgumentException::class.java) { WorkoutJournalEntry(1,exertion=0).validatedJournal() }
        assertThrows(IllegalArgumentException::class.java) { WorkoutJournalEntry(1,note="x".repeat(2001)).validatedJournal() }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33])
class JournalMigrationTest {
    @Test fun upgradePreservesV3DataAndCoordinatesStayInTheirOwnDeletableTable() = runBlocking {
        val context:Context=RuntimeEnvironment.getApplication()
        val name="journal-${UUID.randomUUID()}.db"
        try {
            context.openOrCreateDatabase(name,Context.MODE_PRIVATE,null).use { old ->
                old.execSQL("CREATE TABLE Workout(id INTEGER NOT NULL PRIMARY KEY, ms INTEGER NOT NULL, meters REAL NOT NULL, status TEXT NOT NULL)")
                old.execSQL("CREATE TABLE Setting(owner TEXT NOT NULL,name TEXT NOT NULL,value TEXT NOT NULL,PRIMARY KEY(owner,name))")
                old.execSQL("CREATE TABLE TranscriptEntry(runId INTEGER NOT NULL,itemId TEXT NOT NULL,role TEXT NOT NULL,text TEXT NOT NULL,atMs INTEGER NOT NULL,marked INTEGER NOT NULL,PRIMARY KEY(runId,itemId,role))")
                old.execSQL("CREATE TABLE TranscriptReceipt(destination TEXT NOT NULL,runId INTEGER NOT NULL,itemId TEXT NOT NULL,role TEXT NOT NULL,PRIMARY KEY(destination,runId,itemId,role))")
                old.execSQL("INSERT INTO Workout VALUES(10,120000,400,'Finished'),(12,60000,100,'Interrupted')")
                old.execSQL("INSERT INTO Setting VALUES('App','profile','River')")
                old.execSQL("INSERT INTO TranscriptEntry VALUES(10,'fixture','runner','Synthetic.',0,0)")
                old.execSQL("INSERT INTO TranscriptReceipt VALUES('test',10,'fixture','runner')")
                old.version=3
            }
            val db=Room.databaseBuilder(context,Data::class.java,name).addMigrations(*Data.MIGRATIONS).allowMainThreadQueries().build()
            try {
                val store=db.store()
                assertEquals("River",store.savedSettingValue("App","profile"))
                val oldRuns=store.history().first()
                assertEquals(2,oldRuns.size)
                assertTrue(oldRuns.none { it.manual })
                assertEquals(RunDeliveryCounts(1,1),store.runDeliveryCounts("test",10).first())
                assertTrue(store.journalLabels().first().isEmpty())
                assertTrue(store.searchJournal().first().isEmpty())
                assertTrue(store.photoIds(10).first().isEmpty())
                assertTrue(store.routePage(4,0).first().isEmpty())
                assertTrue(store.trackPoints(12).first().isEmpty())
                assertTrue(store.finishedSegmentRunIds().first().isEmpty())
                val blank=WorkoutJournalEntry(10)
                val alternatives=listOf(blank.copy(note=" First ",shoe=" Blue  pair ",title="First race",tag="Race"),blank.copy(exertion=7))
                val outcomes=alternatives.map { async { store.saveJournal(blank,it) } }.awaitAll()
                assertEquals(1,outcomes.count { it })
                val winner=alternatives[outcomes.indexOf(true)].validatedJournal()
                assertEquals(winner,store.runJournal(10).first())
                assertTrue(store.saveJournal(blank,winner))
                val photo=byteArrayOf(-1,-40,1,-1,-39)
                assertEquals(PhotoResult.Added,store.attachPhoto(10,photo))
                assertEquals(PhotoResult.Duplicate,store.attachPhoto(10,photo))
                for(i in 2..4)assertEquals(PhotoResult.Added,store.attachPhoto(10,photo.copyOf().apply { this[2]=i.toByte() }))
                assertEquals(PhotoResult.Full,store.attachPhoto(10,photo.copyOf().apply { this[2]=5 }))
                assertArrayEquals(photo,store.photoBytes(10,journalPhotoId(photo)))
                assertTrue(store.photoIds(12).first().isEmpty())
                store.removePhoto(10,journalPhotoId(photo))
                assertEquals(3,store.photoCount(10))
                val segments=listOf(RunSegment(10,10000,0,0.0,20.0,0),RunSegment(12,7000,0,0.0,8.0,0))
                store.saveSegments(segments+segments)
                assertEquals(listOf(10L),store.finishedSegmentRunIds().first())
                assertEquals(segments.takeLast(1),store.runSegments(12).first())
                val first=LocalTrackPoint(10,0,0,1.0,2.0)
                val second=LocalTrackPoint(12,0,0,1.1,2.1,30.0)
                store.saveTrackPoint(second)
                store.saveTrackPoint(first)
                store.saveTrackPoint(first.copy(latitude=45.0))
                val resumed=first.copy(segment=1,latitude=1.2)
                store.saveTrackPoint(resumed)
                assertEquals(listOf(first,resumed),store.trackPoints(10).first())
                assertEquals(listOf(second),store.trackPoints(12).first())
                assertEquals(listOf(RecordedRoute(10,2)),store.routePage(4,0).first())
                store.eraseTrack(10)
                assertTrue(store.trackPoints(10).first().isEmpty())
                assertEquals(listOf(second),store.trackPoints(12).first())
                store.eraseAllTracks()
                assertTrue(store.trackPoints(12).first().isEmpty())
                assertEquals(winner,store.savedJournal(10))
                assertEquals(segments.take(1),store.runSegments(10).first())
            } finally { db.close() }
        } finally { context.deleteDatabase(name) }
    }
}
