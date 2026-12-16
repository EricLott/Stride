package run.companion

import android.content.Intent
import android.location.Location
import android.os.SystemClock
import androidx.room.Room
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33])
class TrackerTest {
    private val application get()=RuntimeEnvironment.getApplication()
    @org.junit.Before fun enableTracking(){
        org.robolectric.Shadows.shadowOf(application).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val gps=application.getSystemService(android.location.LocationManager::class.java)
        org.robolectric.Shadows.shadowOf(gps).setProviderEnabled("gps",true)
    }
    @Test fun revokedPreciseLocationNeverCreatesWorkout(){
        org.robolectric.Shadows.shadowOf(application).denyPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        assertRejectedStart("precise location")
    }
    @Test fun disabledGpsNeverCreatesWorkout(){
        val gps=application.getSystemService(android.location.LocationManager::class.java)
        org.robolectric.Shadows.shadowOf(gps).setProviderEnabled("gps",false)
        assertRejectedStart("device location")
    }
    private fun assertRejectedStart(reason:String){
        val ctl=Robolectric.buildService(Tracker::class.java).create()
        val history=Data.of(ctl.get()).store().history()
        val before=runBlocking{history.first()}
        ctl.get().onStartCommand(Intent("Start"),0,1)
        assertEquals(0L,Tracker.live.value.id)
        assertTrue(Tracker.startError.value.contains(reason))
        assertEquals(before,runBlocking{history.first()})
        ctl.destroy()
    }
    @Test fun notificationControlsAreScopedToCurrentRun(){
        val ctl=Robolectric.buildService(Tracker::class.java).create()
        val service=ctl.get()
        fun dispatch(i:Intent){service.onStartCommand(i,0,1)}
        fun control():Intent{
            val manager=service.getSystemService(android.app.NotificationManager::class.java)
            val button=org.robolectric.Shadows.shadowOf(manager).getNotification(1).actions.single()
            return org.robolectric.Shadows.shadowOf(button.actionIntent).savedIntent
        }
        dispatch(Intent("Start"))
        val pause=control()
        assertEquals("Pause",pause.action)
        assertEquals(Tracker.live.value.id,pause.getLongExtra("workout",-1))
        dispatch(Intent(pause).putExtra("workout",Tracker.live.value.id-1))
        assertEquals("Running",Tracker.live.value.status)
        dispatch(pause)
        assertEquals("Paused",Tracker.live.value.status)
        val resume=control()
        assertEquals("Resume",resume.action)
        dispatch(resume)
        assertEquals("Running",Tracker.live.value.status)
        val workoutId = Tracker.live.value.id
        dispatch(Intent("End"))
        runBlocking {
            kotlinx.coroutines.withTimeout(5_000) {
                Data.of(service).store().history().first { rows ->
                    rows.any { it.id == workoutId && it.status == "Finished" }
                }
            }
        }
        ctl.destroy()
    }
    @Test fun gpsOutageClearsPaceAndStartsAFreshSegment(){
        val ctl=Robolectric.buildService(Tracker::class.java).create()
        val service=ctl.get()
        fun fix(lat:Double,ageMillis:Long=0){
            service.onLocationChanged(Location("gps").apply{
                latitude=lat;longitude=1.0;accuracy=3f
                elapsedRealtimeNanos=SystemClock.elapsedRealtimeNanos()-ageMillis*1_000_000
            })
        }
        service.onStartCommand(Intent("Start"),0,1)
        fix(30.0);SystemClock.sleep(2000);fix(30.0001)
        val before=Tracker.live.value
        assertNotNull(before.secondsPerKm)
        service.onProviderDisabled("gps")
        assertNull(Tracker.live.value.secondsPerKm)
        SystemClock.sleep(3000);fix(30.0002)
        service.onProviderEnabled("gps")
        assertEquals("Waiting for GPS",Tracker.live.value.gps)
        fix(30.0002,1000)
        fix(30.0003)
        assertEquals(before.meters,Tracker.live.value.meters,0.0)
        assertNull(Tracker.live.value.secondsPerKm)
        SystemClock.sleep(2000);fix(30.0004)
        assertTrue(Tracker.live.value.meters-before.meters in 9.0..13.0)
        ctl.destroy()
    }
    @Test fun unavailableWatchCannotInterruptGpsAndIsClearedOnFinish(){
        val prefs=application.getSharedPreferences("connection",0)
        prefs.edit().putBoolean("fitbitHeartRate",true).apply()
        val ctl=Robolectric.buildService(Tracker::class.java).create()
        fun action(a:String){ctl.get().onStartCommand(Intent(a),0,1)}
        try{
            action("Start")
            assertEquals("Running",Tracker.live.value.status)
            assertFalse(Tracker.live.value.hasVoice)
            assertEquals("Check connection settings",Tracker.heartRate.value.status)
            action("Pause")
            assertEquals("Paused",Tracker.live.value.status)
            assertEquals("Paused",Tracker.heartRate.value.status)
            action("Resume")
            assertEquals("Check connection settings",Tracker.heartRate.value.status)
            action("End")
            assertEquals(HeartRateView(),Tracker.heartRate.value)
        }finally{
            ctl.destroy()
            prefs.edit().remove("fitbitHeartRate").apply()
        }
    }

    @Test fun pausePreventsBridgingAndKeepsActiveTime(){
        Tracker.live.value=Live()
        val ctl=Robolectric.buildService(Tracker::class.java).create()
        val service=ctl.get()
        fun action(a:String){service.onStartCommand(Intent(a),0,1)}
        fun fix(lat:Double){service.onLocationChanged(Location("gps").apply{
            latitude=lat; longitude=1.0; accuracy=4f; elapsedRealtimeNanos=SystemClock.elapsedRealtimeNanos()
        })}
        action("Start")
        fix(30.0)
        SystemClock.sleep(2000);fix(30.0001)
        action("Pause")
        val paused=Tracker.live.value
        assertTrue(paused.meters in 9.0..13.0)
        SystemClock.sleep(30000);fix(31.0)
        action("Resume")
        service.onLocationChanged(Location("gps").apply{
            latitude=30.9999; longitude=1.0; accuracy=4f
            elapsedRealtimeNanos=SystemClock.elapsedRealtimeNanos()-2_000_000_000
        })
        fix(31.0);SystemClock.sleep(2000);fix(31.0001)
        action("Pause")
        assertTrue(Tracker.live.value.meters in 19.0..25.0)
        assertTrue(Tracker.live.value.ms in 3900..4500)
        ctl.destroy()
    }
    @Config(sdk=[33])
    @Test fun storageFailureKeepsTheFinishedRunAvailableForRetry(){
        val ctl=Robolectric.buildService(Tracker::class.java).create()
        val service=ctl.get()
        val db=Data.of(service)
        fun sql(statement:String)=runBlocking(kotlinx.coroutines.Dispatchers.IO){
            db.openHelper.writableDatabase.execSQL(statement)
        }
        fun command(action:String){service.onStartCommand(Intent(action),0,1)}
        fun awaitState(condition:()->Boolean){
            val main=org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            val deadline=System.nanoTime()+8_000_000_000L
            while(!condition() && System.nanoTime()<deadline){main.idle();Thread.sleep(5)}
            assertTrue(condition())
        }
        try{
            // Deny writes in the real Room database until the simulated storage problem clears.
            sql("CREATE TRIGGER block_storage BEFORE INSERT ON Workout BEGIN SELECT RAISE(ABORT, 'storage unavailable'); END")
            command("Start")
            awaitState{Tracker.live.value.checkpointFailed}
            val id=Tracker.live.value.id
            fun fix(lat:Double){service.onLocationChanged(Location("gps").apply{
                latitude=lat; longitude=1.0; accuracy=4f; elapsedRealtimeNanos=SystemClock.elapsedRealtimeNanos()
            })}
            fix(30.0);SystemClock.sleep(2000);fix(30.0001)
            command("End")
            awaitState{Tracker.live.value.status=="Save failed"}
            val snapshot=Tracker.live.value
            assertTrue(snapshot.meters in 9.0..13.0)
            assertTrue(snapshot.ms>=2000)
            command("Resume");SystemClock.sleep(10000);fix(31.0)
            assertEquals(snapshot,Tracker.live.value)
            assertFalse(org.robolectric.Shadows.shadowOf(service as android.app.Service).isStoppedBySelf)
            sql("DROP TRIGGER block_storage")
            command("RetrySave")
            command("RetrySave")
            awaitState{org.robolectric.Shadows.shadowOf(service as android.app.Service).isStoppedBySelf}
            val saved=runBlocking{db.store().history().first().single{it.id==id}}
            assertEquals(Workout(id,snapshot.ms,snapshot.meters,"Finished"),saved)
        }finally{
            sql("DROP TRIGGER IF EXISTS block_storage")
            ctl.destroy()
        }
    }

    @Test fun consecutiveRunsSaveSeparately(){
        Tracker.live.value=Live()
        val first=Robolectric.buildService(Tracker::class.java).create()
        val service=first.get()
        service.onStartCommand(Intent("Start"),0,1)
        val firstId=Tracker.live.value.id
        SystemClock.sleep(6000)
        service.onStartCommand(Intent("End"),0,2)
        service.onStartCommand(Intent("End"),0,3)
        val looper=org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        val shadow=org.robolectric.Shadows.shadowOf(service as android.app.Service)
        val deadline=System.nanoTime()+5_000_000_000L
        while(!shadow.isStoppedBySelf && System.nanoTime()<deadline){looper.idle();Thread.sleep(5)}
        assertTrue(shadow.isStoppedBySelf)
        assertEquals("Saving",Tracker.live.value.status)
        first.destroy()
        assertEquals("Ready",Tracker.live.value.status)
        val second=Robolectric.buildService(Tracker::class.java).create()
        second.get().onStartCommand(Intent("Start"),0,1)
        assertNotEquals(firstId,Tracker.live.value.id)
        assertEquals(0L,Tracker.live.value.ms)
        assertEquals(0.0,Tracker.live.value.meters,0.0)
        val store=Data.of(second.get()).store()
        val saved=runBlocking{store.history().first().single{it.id==firstId}}
        assertEquals("Finished",saved.status)
        assertEquals(6000L,saved.ms)
        second.destroy()
    }

    @Test fun lateCheckpointsCannotRollBackHistory()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(application,Data::class.java).allowMainThreadQueries().build()
        try{
            val store=db.store()
            val early=Workout(12,5000,8.0,"Running")
            val paused=Workout(12,10000,18.0,"Paused")
            store.checkpoint(early)
            store.checkpoint(paused)
            store.checkpoint(early)
            assertEquals(paused,store.history().first().single())
            store.recover(store.unfinishedIds())
            store.checkpoint(paused)
            assertEquals(paused.copy(status="Interrupted"),store.history().first().single())
            val finished=Workout(15,20000,35.0,"Finished")
            store.save(finished)
            store.checkpoint(finished.copy(status="Running"))
            assertEquals(finished,store.history().first().first())
        }finally{db.close()}
    }
    @Test fun historyRecoveryPreservesDistance()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),Data::class.java).allowMainThreadQueries().build()
        try{
            val store=db.store()
            store.save(Workout(12,48000,90.0,"Running"));store.recover(store.unfinishedIds())
            assertEquals(Workout(12,48000,90.0,"Interrupted"),store.history().first().single())
        }finally{db.close()}
    }
}
