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
class RecordedRoutePageTest {
    @Test fun groupsAndSampleWindowsBoundReadsWithoutLosingSmallOrOlderRecordings()=runBlocking{
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),Data::class.java).allowMainThreadQueries().build()
        try{
            val store=db.store()
            for(id in 1L..7L){
                store.save(Workout(id,90_000,400.0,if(id==6L)"Interrupted" else "Finished"))
                if(id!=7L)repeat(if(id==5L)1 else 3){i->
                    store.saveTrackPoint(LocalTrackPoint(id,i*1000L,0,1.0+i*.001,2.0))
                }
            }
            assertEquals(listOf(RecordedRoute(5,1),RecordedRoute(4,3)),store.routePage(2,0).first())
            assertEquals(listOf(3L,2L),store.routePage(2,2).first().map{it.runId})
            assertEquals(listOf(1L),store.routePage(2,4).first().map{it.runId})
            assertTrue(store.routePage(2,6).first().isEmpty())
            assertTrue(store.routePage(-1,0).first().isEmpty())
            assertEquals(listOf(0L,1000L),store.trackWindow(4,0,Long.MAX_VALUE,2,0).first().map{it.activeMs})
            assertEquals(listOf(2000L),store.trackWindow(4,0,Long.MAX_VALUE,2,2).first().map{it.activeMs})
            assertEquals(listOf(1000L),store.trackWindow(4,500,1500,2,0).first().map{it.activeMs})
            assertTrue(store.trackWindow(4,0,Long.MAX_VALUE,-1,0).first().isEmpty())
            assertEquals(listOf(4L,3L,2L,1L),store.recentRouteWorkouts().first().map{it.id})
            store.eraseTrack(4)
            assertEquals(listOf(5L,3L),store.routePage(2,0).first().map{it.runId})
            assertTrue(store.trackWindow(4,0,Long.MAX_VALUE,2,0).first().isEmpty())
        }finally{db.close()}
    }
}
