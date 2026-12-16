package run.companion

import android.Manifest
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.room.Room
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33])
class RunRecordingTest {
    private fun runWithTrack(enabled:Boolean,exercise:(Tracker)->Unit):Pair<List<RunSegment>,List<LocalTrackPoint>>{
        val app=RuntimeEnvironment.getApplication()
        val prefs=app.getSharedPreferences("connection",0)
        prefs.edit().putBoolean("savePrivateTrack",enabled).commit()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app.getSystemService(LocationManager::class.java)).setProviderEnabled("gps",true)
        val controller=Robolectric.buildService(Tracker::class.java).create()
        val service=controller.get()
        try{
            service.onStartCommand(Intent("Start"),0,1)
            val id=Tracker.live.value.id
            exercise(service)
            service.onStartCommand(Intent("End"),0,1)
            assertNull(Tracker.routeFix.value)
            val deadline=System.nanoTime()+8_000_000_000L
            val serviceShadow=shadowOf(service as android.app.Service)
            while(!serviceShadow.isStoppedBySelf && System.nanoTime()<deadline){
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertTrue(serviceShadow.isStoppedBySelf)
            val store=Data.of(service).store()
            return runBlocking{store.runSegments(id).first() to store.trackPoints(id).first()}
        }finally{controller.destroy();prefs.edit().remove("savePrivateTrack").commit()}
    }
    private fun fix(service:Tracker,lat:Double,verticalError:Float=4f){
        service.onLocationChanged(Location("gps").apply{
            latitude=lat;longitude=1.0;accuracy=3f;altitude=100.0;verticalAccuracyMeters=verticalError
            elapsedRealtimeNanos=SystemClock.elapsedRealtimeNanos()
        })
    }
    @Test fun permissionAtRunStartControlsSavingWhileLiveFollowingAndSplitsWorkOffline(){
        val (segments,points)=runWithTrack(false){service->
            fix(service,30.0)
            assertEquals(30.0,Tracker.routeFix.value!!.latitude,0.0)
            service.getSharedPreferences("connection",0).edit().putBoolean("savePrivateTrack",true).commit()
            SystemClock.sleep(2000);fix(service,30.0001)
        }
        assertEquals(1,segments.size)
        assertTrue(points.isEmpty())
    }
    @Test fun savedTrackAndTimeSegmentsSeparateGPSLossAndPauses(){
        val (segments,points)=runWithTrack(true){service->
            fix(service,30.0)
            SystemClock.sleep(2000);fix(service,30.0001,40f)
            service.onStartCommand(Intent("Pause"),0,1)
            assertNull(Tracker.routeFix.value)
            SystemClock.sleep(30000)
            service.onStartCommand(Intent("Resume"),0,1)
            SystemClock.sleep(1000);fix(service,31.0)
            SystemClock.sleep(2000);fix(service,31.0001)
            service.onProviderDisabled("gps")
            assertNull(Tracker.routeFix.value)
            SystemClock.sleep(3000);service.onProviderEnabled("gps");fix(service,33.0)
            SystemClock.sleep(2000);fix(service,33.0001)
        }
        assertEquals(listOf(0,1,2),segments.map{it.section})
        assertEquals(listOf(0,0,1),segments.map{it.coverage})
        assertEquals(listOf(0,0,1,1,2,2),points.map{it.segment})
        assertTrue(points.maxOf{it.activeMs}<15000)
        assertNull(points[1].altitude)
        assertEquals(100.0,points.first().altitude!!,0.0)
    }
    @Test fun switchingOffDiscardsUncommittedPointsAndBlocksLaterWrites(){
        val (segments,points)=runWithTrack(true){service->
            fix(service,30.0)
            SystemClock.sleep(2000);fix(service,30.0001)
            service.getSharedPreferences("connection",0).edit().putBoolean("savePrivateTrack",false).commit()
            shadowOf(Looper.getMainLooper()).idle()
            SystemClock.sleep(2000);fix(service,30.0002)
        }
        assertEquals(2,segments.size)
        assertTrue(points.isEmpty())
    }
    @Test fun autoPauseRequiresReliableStillnessAndOnlyAutoPausedRunsResumeWithMovement(){
        val (segments,_)=runWithTrack(false){service->
            val prefs=service.getSharedPreferences("connection",0)
            prefs.edit().putBoolean("autoPause",true).commit()
            try{
                fun advance(lat:Double){SystemClock.sleep(1000);fix(service,lat)}
                fix(service,30.0)
                for(i in 1..28)advance(30.0)
                assertEquals("Running",Tracker.live.value.status)
                repeat(3){advance(30.0)}
                assertEquals("Paused",Tracker.live.value.status)
                val held=Tracker.live.value.ms
                repeat(3){advance(30.0)}
                assertEquals(held,Tracker.live.value.ms)
                for(i in 1..6)advance(30.0+i*0.00003)
                assertEquals("Running",Tracker.live.value.status)
                // No distance is added from the stopped fix to the motion used to detect a resume.
                assertTrue(Tracker.live.value.meters<10)
                service.onStartCommand(Intent("Pause"),0,1)
                for(i in 7..17)advance(30.0+i*0.00003)
                assertEquals("Paused",Tracker.live.value.status)
                service.onStartCommand(Intent("Resume"),0,1)
                for(i in 18..23)advance(30.0+i*0.00003)
                assertEquals("Running",Tracker.live.value.status)
            }finally{prefs.edit().remove("autoPause").commit()}
        }
        assertTrue(segments.isNotEmpty())
    }
    @Test fun silentGpsGapBetweenFifteenAndTwentySecondsCannotCreateDistanceOrBridgeARoute(){
        val (segments,points)=runWithTrack(true){service->
            fix(service,30.0)
            SystemClock.sleep(2000);fix(service,30.0001)
            val before=Tracker.live.value.meters
            // An apparently plausible 100 m jump would previously be accepted as a 16-second run.
            SystemClock.sleep(16_000);fix(service,30.0010)
            assertEquals(before,Tracker.live.value.meters,0.0)
            assertNull(Tracker.live.value.secondsPerKm)
            SystemClock.sleep(2000);fix(service,30.0011)
        }
        assertEquals(listOf(0,1),segments.map{it.coverage})
        assertEquals(listOf(0,0,1,1),points.map{it.segment})
    }
    @Test fun revokingLocationWhileAnInsertBatchRunsRollsItBackAndRetainsFitnessData()=runBlocking{
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),Data::class.java).build()
        try{
            val store=db.store()
            val run=Workout(41,4000,18.0,"Finished")
            store.save(run.copy(ms=0,meters=0.0,status="Running"))
            val baseline=LocalTrackPoint(41,0,0,30.0,0.0)
            store.saveTrackPoint(baseline)
            val segment=RunSegment(41,4000,0,0.0,18.0,0)
            val points=(1L..3L).map{baseline.copy(activeMs=it*1000,latitude=30.0+it/10000.0)}
            var checks=0
            // Initial consent plus all three inserts succeed. The pre-commit check sees opt-out.
            db.writeTrackerBatch(run,true,TrackerBatch(listOf(segment),points)){++checks<5}
            assertEquals(5,checks)
            assertEquals(listOf(baseline),store.trackPoints(41).first())
            assertEquals(listOf(segment),store.runSegments(41).first())
            assertEquals(run,store.history().first().single())
        }finally{db.close()}
    }
    @Test fun boundedDetailsRetainFailedWritesAndResumeWithAnExplicitGap(){
        val pending=PendingRunDetails(limit=2)
        fun segment(n:Int)=RunSegment(1,n*1000L,(n-1)*1000L,(n-1)*5.0,n*5.0,0)
        fun point(n:Int)=LocalTrackPoint(1,n*1000L,0,30.0+n/10000.0,0.0)
        assertTrue(pending.add(segment(1),point(1)))
        val stalled=pending.batch(1000)
        assertTrue(pending.add(segment(2),point(2)))
        for(n in 3..1000)assertFalse(pending.add(segment(n),point(n)))
        val retry=pending.batch(1000000)
        assertEquals(2,retry.segments.size)
        assertEquals(2,retry.points.size)
        assertEquals(stalled.segments.single(),retry.segments.first())
        pending.committed(stalled)
        assertTrue(pending.add(segment(1001),point(1001)))
        val recovered=pending.batch(1001000)
        assertEquals(listOf(0,1),recovered.segments.map{it.coverage})
        assertEquals(listOf(0,1),recovered.points.map{it.segment})
        assertEquals(5000.0,recovered.segments.last().startMeters,0.0)
        pending.discardLocations()
        assertTrue(pending.batch(1001000).points.isEmpty())
        assertEquals(2,pending.batch(1001000).segments.size)
    }
}
