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
@Config(sdk=[33])
class PersonalGoalsTest{
    @Test fun goalsPersistByPeriodAndAnInvalidEditPreservesAllThreeTargets()=runBlocking{
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),Data::class.java).allowMainThreadQueries().build()
        try{
            val store=db.store()
            store.saveGoals(LogPeriod.Week,"5,5","60","3")
            store.saveGoals(LogPeriod.Month,"30","","")
            store.saveGoals(LogPeriod.Year,"","1000","60")
            try{store.saveGoals(LogPeriod.Week,"1","2","1.5");fail("Expected invalid run count")}
            catch(_:IllegalArgumentException){}
            val rows=store.settings().first()
            assertEquals(PersonalTargets(5.5,60.0,3),rows.goals(LogPeriod.Week))
            assertEquals(PersonalTargets(km=30.0),rows.goals(LogPeriod.Month))
            assertEquals(PersonalTargets(minutes=1000.0,frequency=60),rows.goals(LogPeriod.Year))
            store.saveGoals(LogPeriod.Week,"","","")
            val after=store.settings().first()
            assertEquals(PersonalTargets(),after.goals(LogPeriod.Week))
            assertEquals(rows.goals(LogPeriod.Month),after.goals(LogPeriod.Month))
        }finally{db.close()}
    }

    @Test fun duplicateManualStartPreservesTrackedWorkoutWithoutSamples()=runBlocking{
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),Data::class.java).allowMainThreadQueries().build()
        try{
            val store=db.store()
            val tracked=Workout(1000,300_000,1200.0,"Finished")
            store.save(tracked)
            val manual=tracked.copy(ms=400_000,manual=true)
            assertEquals(-1L,store.insertCheckpoint(manual))
            assertEquals(tracked,store.history().first().single())
            assertTrue(store.insertCheckpoint(manual.copy(id=2000))!=-1L)
            assertEquals(-1L,store.insertCheckpoint(manual.copy(id=2000)))
            assertTrue(store.trackPoints(2000).first().isEmpty())
            assertTrue(store.runSegments(2000).first().isEmpty())
        }finally{db.close()}
    }
}
