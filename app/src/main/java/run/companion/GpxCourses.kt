package run.companion

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import android.util.Xml
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.*
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser

private const val GPX_NAMESPACE="http://www.topografix.com/GPX/1/1"
private const val BYTE_LIMIT=4*1024*1024
private const val POINT_LIMIT=20_000
private class InvalidCourse(message:String):IOException(message)
private fun invalid(message:String):Nothing=throw InvalidCourse(message)
internal data class CourseData(val name:String,val points:List<LocalTrackPoint>)
private data class CourseSummary(val id:Long,val name:String,val count:Int)

private fun courseName(raw:String)=raw.replace(Regex("[^\\p{L}\\p{M}\\p{N} ._()'-]")," ")
    .replace(Regex("\\s+")," ").trim().take(64).trim().ifBlank { "Imported course" }

/** Accepts GPX tracks and routes. Only coordinates in the GPX namespace and expected hierarchy count. */
internal fun parseCourseGpx(input:InputStream,fallbackName:String,id:Long):CourseData {
    val bytes=ByteArrayOutputStream()
    val buffer=ByteArray(8192)
    while(true) {
        val size=input.read(buffer)
        if(size==-1)break
        if(bytes.size()+size>BYTE_LIMIT)invalid("Choose a GPX file under 4 MB.")
        bytes.write(buffer,0,size)
    }
    val source=try { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString().removePrefix("\uFEFF") }
        catch(e:java.nio.charset.CharacterCodingException) { invalid("Use a UTF-8 GPX file.") }
    if(source.contains("<!DOCTYPE",ignoreCase=true) || source.contains("<!ENTITY",ignoreCase=true))
        invalid("GPX files with document types or entity declarations are unsupported.")
    val parser=Xml.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true)
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
    parser.setInput(StringReader(source))
    val path=mutableListOf<String>()
    val points=mutableListOf<LocalTrackPoint>()
    var namespace=""
    var segment=0
    var pending:LocalTrackPoint?=null
    var name=""
    var metadataName=""
    var collecting=""
    var captureDepth=0
    val content=StringBuilder()
    var connected=false
    fun coordinate(attribute:String,range:ClosedFloatingPointRange<Double>):Double {
        return parser.getAttributeValue(null,attribute)?.toDoubleOrNull()?.takeIf { it in range }
            ?: invalid("A GPX point has invalid coordinates.")
    }
    fun at(vararg parts:String)=path.size==parts.size && parts.indices.all { path[it]==parts[it] }
    while(true) {
        when(parser.nextToken()) {
            XmlPullParser.END_DOCUMENT->break
            XmlPullParser.DOCDECL->invalid("Unsupported XML declaration.")
            XmlPullParser.START_TAG->{
                if(path.isEmpty()) {
                    namespace=parser.namespace.orEmpty()
                    val version=parser.getAttributeValue(null,"version")
                    if(parser.name!="gpx" || namespace !in setOf("",GPX_NAMESPACE,"http://www.topografix.com/GPX/1/0") ||
                        version!=null && version !in setOf("1.0","1.1"))invalid("Choose a GPX 1.0 or 1.1 file.")
                }
                if(path.size>=48)invalid("This GPX file is too deeply nested.")
                path+=if(parser.namespace.orEmpty()==namespace) parser.name else ""
                when {
                    at("gpx","trk","trkseg") || at("gpx","rte")->segment++
                    at("gpx","trk","trkseg","trkpt") || at("gpx","rte","rtept")->{
                        if(points.size>=POINT_LIMIT)invalid("Choose a course with up to 20,000 points.")
                        pending=LocalTrackPoint(id,points.size.toLong(),segment,
                            coordinate("lat",-90.0..90.0),coordinate("lon",-180.0..180.0))
                    }
                    at("gpx","trk","name") || at("gpx","rte","name") ||
                    at("gpx","metadata","name") || at("gpx","name") ||
                    at("gpx","trk","trkseg","trkpt","ele") || at("gpx","rte","rtept","ele")->{
                        collecting=path.last()
                        captureDepth=path.size
                        content.setLength(0)
                    }
                }
            }
            XmlPullParser.ENTITY_REF,XmlPullParser.CDSECT,XmlPullParser.TEXT->{
                if(parser.eventType==XmlPullParser.ENTITY_REF && (parser.text==null ||
                    !(parser.name in setOf("amp","lt","gt","quot","apos") || parser.name.startsWith('#'))))
                    invalid("Unsupported XML entity.")
                if(collecting.isNotEmpty() && path.size==captureDepth && content.length<256)
                    content.append(parser.text.orEmpty().take(256-content.length))
            }
            XmlPullParser.END_TAG->{
                if(collecting.isNotEmpty() && path.size==captureDepth) {
                    val raw=content.toString().trim()
                    if(collecting=="ele" && raw.isNotEmpty()) {
                        val altitude=raw.toDoubleOrNull()?.takeIf { it.isFinite() } ?: invalid("A GPX elevation is invalid.")
                        pending=pending?.copy(altitude=altitude)
                    } else if(collecting=="name" && raw.isNotEmpty()) {
                        if(path.getOrNull(1)=="trk" || path.getOrNull(1)=="rte") {
                            if(name.isEmpty())name=raw
                        } else if(metadataName.isEmpty())metadataName=raw
                    }
                    collecting=""
                }
                if(at("gpx","trk","trkseg","trkpt") || at("gpx","rte","rtept")) {
                    val point=pending ?: invalid("Invalid GPX point.")
                    if(points.lastOrNull()?.segment==point.segment)connected=true
                    points+=point
                    pending=null
                }
                path.removeAt(path.lastIndex)
            }
        }
    }
    if(!connected)invalid("The course needs two points in one track segment or route.")
    return CourseData(courseName(name.ifBlank { metadataName.ifBlank { fallbackName } }),points)
}

/** activeMs on imported courses is a display sequence, so no workout timing is inferred or exported. */
internal fun writeCourseGpx(output:OutputStream,points:List<LocalTrackPoint>,name:String) {
    require(points.isNotEmpty() && points.all { it.runId==points.first().runId && it.latitude in -90.0..90.0 &&
        it.longitude in -180.0..180.0 && it.altitude?.isFinite()!=false })
    val writer=Xml.newSerializer()
    writer.setOutput(output,"UTF-8")
    writer.startDocument("UTF-8",true)
    writer.setPrefix("",GPX_NAMESPACE)
    writer.startTag(GPX_NAMESPACE,"gpx").attribute(null,"version","1.1").attribute(null,"creator","Stride")
    writer.startTag(GPX_NAMESPACE,"trk")
    writer.startTag(GPX_NAMESPACE,"name").text(courseName(name)).endTag(GPX_NAMESPACE,"name")
    var segment:Int?=null
    for(point in points) {
        if(segment!=point.segment) {
            if(segment!=null)writer.endTag(GPX_NAMESPACE,"trkseg")
            writer.startTag(GPX_NAMESPACE,"trkseg")
            segment=point.segment
        }
        // GPX uses XML decimal, which has no exponent form.
        writer.startTag(GPX_NAMESPACE,"trkpt").attribute(null,"lat",point.latitude.toBigDecimal().toPlainString())
            .attribute(null,"lon",point.longitude.toBigDecimal().toPlainString())
        point.altitude?.let { writer.startTag(GPX_NAMESPACE,"ele").text(it.toBigDecimal().toPlainString()).endTag(GPX_NAMESPACE,"ele") }
        writer.endTag(GPX_NAMESPACE,"trkpt")
    }
    writer.endTag(GPX_NAMESPACE,"trkseg").endTag(GPX_NAMESPACE,"trk").endTag(GPX_NAMESPACE,"gpx")
    writer.endDocument()
    writer.flush()
}

private fun courseDir(context:Context)=File(context.noBackupFilesDir,"gpx-courses")
private fun courseFile(context:Context,id:Long)=AtomicFile(File(courseDir(context),"$id.course"))
private const val FORMAT=0x53545231 // STR1

internal suspend fun importCourseGpx(context:Context,input:InputStream,fallback:String):Long=withContext(Dispatchers.IO) {
    saveCourse(context,parseCourseGpx(input,fallback,-1))
}

private fun saveCourse(context:Context,course:CourseData):Long {
    val directory=courseDir(context)
    if(!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory)throw IOException()
    var id:Long
    do { id=UUID.randomUUID().mostSignificantBits or Long.MIN_VALUE } while(courseFile(context,id).baseFile.exists())
    val file=courseFile(context,id)
    val stream=file.startWrite()
    try {
        val data=DataOutputStream(stream.buffered())
        data.writeInt(FORMAT)
        data.writeUTF(course.name)
        data.writeInt(course.points.size)
        for(point in course.points) {
            data.writeInt(point.segment)
            data.writeDouble(point.latitude)
            data.writeDouble(point.longitude)
            data.writeBoolean(point.altitude!=null)
            point.altitude?.let { data.writeDouble(it) }
        }
        data.flush()
        file.finishWrite(stream)
    } catch(e:Throwable) {
        file.failWrite(stream)
        throw e
    }
    return id
}

internal fun waypointCourse(name:String,lines:String):CourseData {
    if(name.isBlank())invalid("Enter a course name.")
    if(lines.length>16_000)invalid("Use up to 250 waypoints.")
    val points=mutableListOf<LocalTrackPoint>()
    for((row,text) in lines.lineSequence().withIndex()) {
        if(text.isBlank())continue
        val pair=text.split(',')
        val lat=pair.getOrNull(0)?.trim()?.toDoubleOrNull()
        val lon=pair.getOrNull(1)?.trim()?.toDoubleOrNull()
        if(pair.size!=2 || lat==null || lat !in -90.0..90.0 || lon==null || lon !in -180.0..180.0)
            invalid("Check latitude and longitude on line ${row+1}.")
        if(points.size>=250)invalid("Use up to 250 waypoints.")
        points+=LocalTrackPoint(-1,points.size.toLong(),0,lat,lon)
    }
    val first=points.firstOrNull()
    if(first==null || points.none { it.latitude!=first.latitude || it.longitude!=first.longitude })
        invalid("Enter at least two different waypoints.")
    return CourseData(courseName(name),points)
}

private fun readHeader(input:DataInputStream,id:Long):CourseSummary {
    if(input.readInt()!=FORMAT)throw IOException()
    val name=input.readUTF()
    val count=input.readInt()
    if(count !in 2..POINT_LIMIT || name.length !in 1..64)throw IOException()
    return CourseSummary(id,name,count)
}

private suspend fun importedCourses(context:Context):List<CourseSummary> = withContext(Dispatchers.IO) {
    courseDir(context).listFiles().orEmpty().mapNotNull { file->
        val id=file.name.takeIf { it.endsWith(".course") }?.removeSuffix(".course")?.toLongOrNull()
        if(id==null || id>=0)return@mapNotNull null
        try { DataInputStream(courseFile(context,id).openRead().buffered()).use { readHeader(it,id) } }
        catch(e:IOException) { null }
    }.sortedBy { it.name.lowercase() }
}

internal suspend fun loadImportedCourse(context:Context,id:Long):List<LocalTrackPoint> = withContext(Dispatchers.IO) {
    if(id>=0)return@withContext emptyList()
    try {
        DataInputStream(courseFile(context,id).openRead().buffered()).use { data->
            val header=readHeader(data,id)
            List(header.count) { index->
                val point=LocalTrackPoint(id,index.toLong(),data.readInt(),data.readDouble(),data.readDouble(),
                    if(data.readBoolean())data.readDouble() else null)
                if(point.latitude !in -90.0..90.0 || point.longitude !in -180.0..180.0 || point.altitude?.isFinite()==false)
                    throw IOException()
                point
            }
        }
    } catch(e:IOException) { emptyList() }
}

private fun displayName(context:Context,uri:Uri):String = context.contentResolver
    .query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use { cursor->
        if(cursor.moveToFirst())cursor.getString(0) else null
    }?.substringBeforeLast('.') ?: "Imported course"

@Composable
internal fun GpxCourseFiles(recorded:List<LocalTrackPoint>,onFollowImported:(Long)->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var courses by remember { mutableStateOf(emptyList<CourseSummary>()) }
    var busy by remember { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf("") }
    var removal by rememberSaveable { mutableStateOf<Long?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var exporting by rememberSaveable { mutableStateOf<Long?>(null) }
    val latest by rememberUpdatedState(recorded)
    val recordedId=recorded.firstOrNull()?.runId
    LaunchedEffect(context) { courses=importedCourses(context) }

    fun work(action:suspend ()->String) {
        if(busy)return
        busy=true
        scope.launch {
            try { message=action() }
            catch(e:CancellationException) { throw e }
            catch(e:InvalidCourse) { message=e.message.orEmpty() }
            catch(e:Exception) { message="Could not read or write the course. Check the file and try again." }
            finally { busy=false }
        }
    }
    val importPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri->
        if(uri!=null)work {
            withContext(Dispatchers.IO) {
                val fallback=try { displayName(context,uri) } catch(e:RuntimeException) { "Imported course" }
                val stream=context.contentResolver.openInputStream(uri) ?: throw IOException()
                stream.use { importCourseGpx(context,it,fallback) }
            }
            courses=importedCourses(context)
            "Course saved on this phone."
        }
    }
    val exportPicker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri->
        val expected=exporting
        exporting=null
        if(uri!=null && expected!=null)work {
            val points=latest
            if(points.isEmpty() || points.any { it.runId!=expected })invalid("Select the recorded track again before exporting.")
            withContext(Dispatchers.IO) {
                val stream=context.contentResolver.openOutputStream(uri,"wt") ?: throw IOException()
                stream.use { writeCourseGpx(it,points,"Stride run $expected") }
            }
            "GPX track exported."
        }
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Text("GPX courses",style=MaterialTheme.typography.titleMedium)
        TextButton(enabled=!busy,onClick={importPicker.launch(arrayOf("*/*"))}) { Text("Import GPX course") }
        TextButton(enabled=!busy,onClick={creating=true}) { Text("Create from waypoints") }
        if(recordedId!=null && recordedId>0) {
            TextButton(enabled=!busy,onClick={
                exporting=recordedId
                exportPicker.launch("Stride-run-$recordedId.gpx")
            }) { Text("Export selected track as GPX") }
            Text("The export includes precise coordinates.",style=MaterialTheme.typography.bodySmall)
        }
        for(course in courses) {
            Text(course.name,style=MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                TextButton(enabled=!busy,onClick={onFollowImported(course.id)}) { Text("Follow") }
                TextButton(enabled=!busy,onClick={removal=course.id}) { Text("Remove") }
            }
        }
        if(message.isNotEmpty())Text(message,style=MaterialTheme.typography.bodySmall)
    }
    if(creating) WaypointEditor(onDismiss={creating=false},onSave={course->
        withContext(Dispatchers.IO) { saveCourse(context,course) }
        courses=importedCourses(context)
        creating=false
        message="Course saved on this phone."
    })
    val target=courses.find { it.id==removal }
    if(target!=null)AlertDialog(onDismissRequest={removal=null},title={Text("Remove ${target.name}?")},
        text={Text("This deletes the imported course from this phone.")},
        confirmButton={TextButton(onClick={
            removal=null
            work {
                withContext(Dispatchers.IO) {
                    val file=courseFile(context,target.id)
                    file.delete()
                    if(file.baseFile.exists())throw IOException()
                }
                courses=importedCourses(context)
                "Course removed."
            }
        }) { Text("Remove course") }},
        dismissButton={TextButton(onClick={removal=null}) { Text("Cancel") }})
}

@Composable
private fun WaypointEditor(onDismiss:()->Unit,onSave:suspend (CourseData)->Unit) {
    val scope=rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    var lines by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<CourseData?>(null) }
    var saving by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest={if(!saving)onDismiss()},title={Text("Create a course")},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value=name,onValueChange={if(it.length<=64) { name=it;preview=null;error="" }},
                    label={Text("Course name")},singleLine=true,enabled=!saving)
                OutlinedTextField(value=lines,onValueChange={if(it.length<=16_000) { lines=it;preview=null;error="" }},
                    label={Text("Waypoints")},minLines=3,maxLines=5,enabled=!saving,
                    supportingText={Text("Enter one latitude, longitude pair per line using decimal degrees.")})
                preview?.let {
                    Text("${it.points.size} waypoints · straight lines in the order entered")
                    TrackDrawing(listOf(it.points),coverage=false)
                }
                if(error.isNotEmpty())Text(error,color=MaterialTheme.colorScheme.error)
            }
        },
        confirmButton={TextButton(enabled=!saving,onClick={
            val confirmed=preview
            if(confirmed==null) {
                try { preview=waypointCourse(name,lines);error="" }
                catch(e:InvalidCourse) { error=e.message.orEmpty() }
            } else {
                saving=true
                scope.launch {
                    try { onSave(confirmed) }
                    catch(e:CancellationException) { throw e }
                    catch(e:Exception) { error="Could not save the course. Try again." }
                    finally { saving=false }
                }
            }
        }) { Text(if(preview==null) "Preview course" else "Save course") }},
        dismissButton={TextButton(enabled=!saving,onClick=onDismiss) { Text("Cancel") }})
}
