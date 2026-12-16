package run.companion

import java.io.StringWriter
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ActivityFilesTest {
    private val zone=ZoneId.of("America/Chicago")
    private val now=Instant.parse("2026-12-02T18:00:00Z")
    private val start=LocalDateTime.parse("2026-12-02T10:00")

    @Test fun manualEntryKeepsActualStartAndActiveTime(){
        val row=manualWorkout("5,25","31","04",start,zone,0,now)
        assertEquals(start.atZone(zone).toInstant().toEpochMilli(),row.id)
        assertEquals(1_864_000L,row.ms)
        assertEquals(5250.0,row.meters,0.0)
        assertEquals("Finished",row.status)
        assertTrue(row.manual)
    }

    @Test fun validatesInputsAndRejectsFutureOrImpossibleDurations(){
        fun invalid(km:String="1",min:String="1",sec:String="",local:LocalDateTime=start){
            assertThrows(IllegalArgumentException::class.java){manualWorkout(km,min,sec,local,zone,0,now)}
        }
        invalid(km="NaN");invalid(km="-1");invalid(km="0");invalid(min="1.2")
        invalid(min="0",sec="0");invalid(sec="60");invalid(min="121")
        invalid(local=start.plusDays(1));invalid(local=LocalDateTime.parse("2026-03-08T02:30"))
    }

    @Test fun distinguishesBothOccurrencesOfAClockTime(){
        val local=LocalDateTime.parse("2026-11-01T01:30")
        val first=manualWorkout("1","1","",local,zone,0,now)
        val second=manualWorkout("1","1","",local,zone,1,now)
        assertEquals(3_600_000L,second.id-first.id)
    }

    @Test fun csvWritesOnlySavedSummariesInTimeOrderWithStableUnitsAndSource(){
        val manual=manualWorkout("5,25","31","04",start,zone,0,now)
        val interrupted=Workout(manual.id-1000,5000,Double.NaN,"Interrupted")
        val writer=StringWriter()
        writeWorkoutCsv(writer,listOf(manual,manual,interrupted,manual.copy(id=2,status="Running")),zone)
        val lines=writer.toString().trimEnd().split("\r\n")
        assertEquals(3,lines.size)
        assertEquals("run_id,start_time,status,source,distance_m,active_ms",lines[0])
        assertTrue(lines[1].endsWith(",Interrupted,tracked,,5000"))
        assertTrue(lines[2].endsWith("2026-12-02T10:00:00-06:00,Finished,manual,5250.0,1864000"))
    }
}
