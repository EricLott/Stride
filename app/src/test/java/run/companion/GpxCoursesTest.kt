package run.companion

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33])
class GpxCoursesTest {
    private val fixture="""<gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
        <metadata><name>Book</name></metadata><trk><name>Park route</name>
        <trkseg><trkpt lat="1" lon="2"><ele>12.5</ele></trkpt><trkpt lat="1.1" lon="2.2"/></trkseg>
        <trkseg><trkpt lat="1.2" lon="2.3"/><trkpt lat="1.3" lon="2.4"/></trkseg>
        </trk></gpx>"""
    private fun parse(xml:String)=parseCourseGpx(xml.byteInputStream(),"Fallback",-9)

    @Test fun roundTripKeepsCoordinatesElevationAndTrackBreaksWithoutInventingTimes() {
        val course=parse(fixture)
        assertEquals("Park route",course.name)
        assertEquals(listOf(1,1,2,2),course.points.map { it.segment })
        assertEquals(12.5,course.points.first().altitude!!,0.0)
        assertNull(course.points.last().altitude)
        val output=ByteArrayOutputStream()
        val points=course.points.map { it.copy(longitude=0.0000001) }
        writeCourseGpx(output,points,course.name)
        val xml=output.toString("UTF-8")
        assertTrue(xml.contains("0.0000001"))
        assertFalse(xml.contains("<time>"))
        assertEquals(points,parse(xml).points)
    }

    @Test fun routesAreSupportedAndExtensionsCannotSupplyCoordinates() {
        val course=parse("""<gpx><rte><rtept lat="0" lon="0"/><rtept lat="1" lon="1"/></rte>
            <extensions><rte><rtept lat="85" lon="90"/></rte></extensions></gpx>""")
        assertEquals(2,course.points.size)
        assertEquals("Fallback",course.name)
        assertEquals(listOf(0L,1L),course.points.map { it.activeMs })
    }

    @Test fun rejectsUnsafeUnsupportedAndOversizedFiles() {
        val bad=listOf(
            """<!DOCTYPE gpx [<!ENTITY ext SYSTEM "file:///missing">]>"""+fixture,
            fixture.replace("lat=\"1\"","lat=\"NaN\""),
            fixture.replace("lon=\"2\"","lon=\"390\""),
            fixture.replace("http://www.topografix.com/GPX/1/1","urn:other"),
            "<gpx><trk><trkseg><trkpt lat='0' lon='0'/></trkseg><trkseg><trkpt lat='1' lon='1'/></trkseg></trk></gpx>",
            "<gpx><rte>"+"<rtept lat='0' lon='0'/>".repeat(20_001)+"</rte></gpx>",
            " ".repeat(4*1024*1024+1)
        )
        for(xml in bad)assertThrows(IOException::class.java) { parse(xml) }
    }

    @Test fun privateLibraryUsesNegativeIdsAndOriginalFileIsUnneeded() = runBlocking {
        val context:Context=RuntimeEnvironment.getApplication()
        val id=fixture.byteInputStream().use { importCourseGpx(context,it,"../../private") }
        val file=File(context.noBackupFilesDir,"gpx-courses/$id.course")
        try {
            assertTrue(id<0)
            assertTrue(file.isFile)
            val points=loadImportedCourse(context,id)
            assertEquals(4,points.size)
            assertTrue(points.all { it.runId==id })
            assertTrue(loadImportedCourse(context,1).isEmpty())
        } finally { file.delete() }
        assertTrue(loadImportedCourse(context,id).isEmpty())
    }

    @Test fun manualWaypointsKeepTheEnteredOrderAndNeedTwoDifferentValidPoints() {
        val points=waypointCourse("Park","2.0, 3\n1.0, 4\n2, 3").points
        assertEquals(listOf(2.0,1.0,2.0),points.map { it.latitude })
        assertEquals(listOf(0,0,0),points.map { it.segment })
        assertThrows(IOException::class.java) { waypointCourse("Park","1,1\n1,1") }
        assertThrows(IOException::class.java) { waypointCourse("Park","1,1\n91,0") }
        assertThrows(IOException::class.java) { waypointCourse("Park","1,1\n0,NaN") }
        assertThrows(IOException::class.java) { waypointCourse("","1,1\n2,2") }
    }
}
