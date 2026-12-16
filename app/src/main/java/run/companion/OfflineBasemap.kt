package run.companion

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val MAX_MAP_BYTES=128L*1024*1024
private const val MAX_TILE_BYTES=1024*1024
private const val MERCATOR_LIMIT=85.0511287798066
private const val RADIUS=6_371_008.8
private val mapRevision=MutableStateFlow(0L)
private val mapWrite=Mutex()
private fun mapFile(context:Context)=File(context.noBackupFilesDir,"maps/basemap.mbtiles")
// An interrupted import can leave a temporary copy. Call only under mapWrite.
private fun cleanImports(dir:File) {
    dir.listFiles()?.filter { it.name.matches(Regex("import-[0-9]+\\.mbtiles(?:-(?:wal|shm|journal))?")) }?.forEach { it.delete() }
}
private class BadBasemap(message:String):IOException(message)
private fun bad(message:String):Nothing=throw BadBasemap(message)

private data class TileLayout(val normalized:Boolean) {
    val zoomSource get()=if(normalized) "map" else "tiles"
    val tileSource get()=if(normalized) "map m JOIN images i ON m.tile_id=i.tile_id" else "tiles"
}
internal data class RasterMapInfo(val name:String,val attribution:String,val format:String,val zooms:List<Int>)
private fun openMap(file:File):SQLiteDatabase=SQLiteDatabase.openDatabase(file.path,null,
    SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS) { _ -> }

private fun layout(db:SQLiteDatabase):TileLayout {
    // Use fixed queries against ordinary tables. Normalized files often expose their joined tiles as a view.
    val real=mutableSetOf<String>()
    db.rawQuery("SELECT name,substr(sql,1,40) FROM sqlite_master WHERE type='table' AND name IN ('metadata','tiles','map','images')",null).use {
        while(it.moveToNext())if(it.getString(1).trimStart().startsWith("CREATE TABLE",true))real+=it.getString(0)
    }
    if("metadata" !in real)bad("The MBTiles metadata table is missing.")
    return when {
        "tiles" in real->TileLayout(false)
        "map" in real && "images" in real->TileLayout(true)
        else->bad("Choose a flat or normalized raster MBTiles file.")
    }
}

private fun info(db:SQLiteDatabase,tables:TileLayout):RasterMapInfo {
    val values=mutableMapOf<String,String>()
    db.rawQuery("""SELECT name,substr(value,1,1024) FROM metadata
        WHERE name IN ('name','format','scheme','attribution') LIMIT 12""",null).use {
        while(it.moveToNext())values[it.getString(0)]=it.getString(1).orEmpty()
    }
    val format=values["format"]?.lowercase()
    if(format !in listOf("jpeg","jpg","png","webp"))bad("Choose a JPEG, PNG or WebP raster map.")
    if(values["scheme"]?.lowercase() !in listOf(null,"tms"))bad("Choose an MBTiles map with TMS tile rows.")
    val name=values["name"]?.filterNot { it.isISOControl() }?.trim()?.take(100).orEmpty()
    if(name.isEmpty())bad("The MBTiles map name is missing.")
    val attribution=android.text.Html.fromHtml(values["attribution"].orEmpty(),android.text.Html.FROM_HTML_MODE_COMPACT)
        .toString().replace(Regex("\\s+")," ").trim().take(400)
    val zooms=mutableListOf<Int>()
    db.rawQuery("SELECT DISTINCT zoom_level FROM ${tables.zoomSource} WHERE zoom_level BETWEEN 0 AND 22 ORDER BY zoom_level",null).use {
        while(it.moveToNext())zooms+=it.getInt(0)
    }
    if(zooms.isEmpty())bad("The map has no supported zoom levels.")
    return RasterMapInfo(name,attribution,format!!,zooms)
}

private data class RasterTile(val size:Int,val colors:IntArray)
private fun decodeTile(blob:ByteArray,format:String):RasterTile? {
    val probe=BitmapFactory.Options().apply { inJustDecodeBounds=true }
    BitmapFactory.decodeByteArray(blob,0,blob.size,probe)
    val mime=when(format) { "jpg","jpeg"->"image/jpeg";else->"image/$format" }
    if(probe.outWidth !in 1..1024 || probe.outWidth!=probe.outHeight || probe.outMimeType!=mime)return null
    val options=BitmapFactory.Options().apply {
        inSampleSize=when { probe.outWidth>512->4;probe.outWidth>256->2;else->1 }
        inPreferredConfig=Bitmap.Config.ARGB_8888
    }
    val bitmap=BitmapFactory.decodeByteArray(blob,0,blob.size,options) ?: return null
    return try {
        val size=bitmap.width
        val colors=IntArray(size*size)
        bitmap.getPixels(colors,0,size,0,0,size,size)
        RasterTile(size,colors)
    } finally { bitmap.recycle() }
}

internal suspend fun importRasterMap(context:Context,input:InputStream):RasterMapInfo=withContext(Dispatchers.IO) {
    mapWrite.withLock {
        val active=mapFile(context)
        val dir=active.parentFile ?: throw IOException()
        if(!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory)throw IOException()
        cleanImports(dir)
        val temp=File.createTempFile("import-",".mbtiles",dir)
        try {
            temp.outputStream().use { output->
                val buffer=ByteArray(32*1024)
                var total=0L
                while(true) {
                    currentCoroutineContext().ensureActive()
                    val count=input.read(buffer)
                    if(count<0)break
                    total+=count
                    if(total>MAX_MAP_BYTES)bad("Choose a map up to 128 MB.")
                    output.write(buffer,0,count)
                }
                output.fd.sync()
            }
            val checked=openMap(temp).use { db->
                val tables=layout(db)
                val checked=info(db,tables)
                db.rawQuery("""SELECT tile_data FROM ${tables.tileSource} WHERE zoom_level BETWEEN 0 AND 22
                    AND tile_column BETWEEN 0 AND (1 << zoom_level)-1 AND tile_row BETWEEN 0 AND (1 << zoom_level)-1
                    AND length(tile_data) BETWEEN 1 AND $MAX_TILE_BYTES LIMIT 1""",null).use {
                    if(!it.moveToFirst() || decodeTile(it.getBlob(0),checked.format)==null)bad("The map does not contain a supported raster tile.")
                }
                checked
            }
            Files.move(temp.toPath(),active.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            mapRevision.value++
            checked
        } finally { temp.delete();cleanImports(dir) }
    }
}

internal suspend fun removeRasterMap(context:Context)=withContext(Dispatchers.IO) {
    mapWrite.withLock {
        val file=mapFile(context)
        Files.deleteIfExists(file.toPath())
        file.parentFile?.let { cleanImports(it) }
        mapRevision.value++
    }
}

/** The inverse of TrackDrawing's equirectangular, centered fit. Pixel coordinates refer to pixel centers. */
internal class MapViewport(val origin:LocalTrackPoint,bounds:DoubleArray,val width:Int,val height:Int,padding:Double) {
    private val midEast=(bounds[0]+bounds[1])/2
    private val midNorth=(bounds[2]+bounds[3])/2
    private val eastRadius=RADIUS*cos(Math.toRadians(origin.latitude))
    val scale=minOf((width-2*padding)/(bounds[1]-bounds[0]).coerceAtLeast(1.0),
        (height-2*padding)/(bounds[3]-bounds[2]).coerceAtLeast(1.0))
    fun longitude(x:Double):Double {
        val delta=Math.toDegrees((midEast+(x-width/2.0)/scale)/eastRadius)
        if(!delta.isFinite() || abs(delta)>180)return Double.NaN
        return ((origin.longitude+delta+540)%360)-180
    }
    fun latitude(y:Double)=origin.latitude+Math.toDegrees((midNorth-(y-height/2.0)/scale)/RADIUS)
    val preferredZoom get()=log2((2*PI*eastRadius*scale/256).coerceAtLeast(1.0))
}

private data class TileAxis(val tile:Int,val fraction:Double)
private fun axis(world:Double,count:Int):TileAxis {
    val index=floor(world).toInt().coerceIn(0,count-1)
    return TileAxis(index,(world-index).coerceIn(0.0,0.999999999))
}
internal fun tmsRow(zoom:Int,xyzRow:Int)=(1 shl zoom)-1-xyzRow

internal data class MapFrame(val bitmap:Bitmap,val attribution:String)
private suspend fun sampleMap(db:SQLiteDatabase,source:TileLayout,meta:RasterMapInfo,view:MapViewport):MapFrame? {
    if(!view.scale.isFinite() || view.scale<=0 || abs(view.origin.latitude)>=90)return null
    val reduction=minOf(1.0,1024.0/view.width,512.0/view.height)
    val w=(view.width*reduction).roundToInt().coerceAtLeast(1)
    val h=(view.height*reduction).roundToInt().coerceAtLeast(1)
    val longitudes=DoubleArray(w) { view.longitude((it+.5)*view.width/w) }
    val latitudes=DoubleArray(h) { view.latitude((it+.5)*view.height/h) }
    val desired=view.preferredZoom
    for(zoom in meta.zooms.sortedBy { abs(it-desired) }) {
        currentCoroutineContext().ensureActive()
        val count=1 shl zoom
        val xs=Array(w) { col->longitudes[col].takeIf { it.isFinite() }?.let { axis((it+180)/360*count,count) } }
        val ys=Array(h) { row->latitudes[row].takeIf { abs(it)<=MERCATOR_LIMIT }?.let {
            axis((1-asinh(tan(Math.toRadians(it)))/PI)*.5*count,count)
        } }
        val xTiles=xs.mapNotNull { it?.tile }.toSet()
        val yTiles=ys.mapNotNull { it?.tile }.toSet()
        if(xTiles.isEmpty() || yTiles.isEmpty())return null
        if(xTiles.size*yTiles.size>36)continue
        val tiles=HashMap<Long,RasterTile>()
        fun key(x:Int,y:Int)=x.toLong()*count+y
        val cols=xTiles.joinToString(",") { "?" }
        val rows=yTiles.joinToString(",") { "?" }
        val args=(listOf(zoom)+xTiles+yTiles.map { tmsRow(zoom,it) }).map { it.toString() }.toTypedArray()
        val sql="""SELECT tile_column,tile_row,tile_data FROM ${source.tileSource} WHERE zoom_level=?
            AND tile_column IN ($cols) AND tile_row IN ($rows) AND length(tile_data) BETWEEN 1 AND $MAX_TILE_BYTES LIMIT 36"""
        db.rawQuery(sql,args).use { cursor->
            while(cursor.moveToNext()) {
                currentCoroutineContext().ensureActive()
                val tile=decodeTile(cursor.getBlob(2),meta.format)
                if(tile!=null)tiles[key(cursor.getInt(0),tmsRow(zoom,cursor.getInt(1)))]=tile
            }
        }
        if(tiles.isEmpty())continue
        val colors=IntArray(w*h)
        for(y in 0 until h) {
            currentCoroutineContext().ensureActive()
            val vertical=ys[y] ?: continue
            // A row uses only one TMS row. Cache the current bitmap as columns advance.
            var priorX=-1
            var tile:RasterTile?=null
            for(x in 0 until w) {
                val horizontal=xs[x] ?: continue
                if(priorX!=horizontal.tile) {
                    priorX=horizontal.tile
                    tile=tiles[key(priorX,vertical.tile)]
                }
                val t=tile ?: continue
                colors[y*w+x]=t.colors[(vertical.fraction*t.size).toInt()*t.size+(horizontal.fraction*t.size).toInt()]
            }
        }
        return MapFrame(Bitmap.createBitmap(colors,w,h,Bitmap.Config.ARGB_8888),meta.attribution)
    }
    return null
}

internal suspend fun loadFrame(context:Context,viewport:MapViewport):MapFrame?=withContext(Dispatchers.IO) {
    val file=mapFile(context)
    if(!file.isFile)return@withContext null
    try { openMap(file).use { db->val src=layout(db);sampleMap(db,src,info(db,src),viewport) } }
    catch(e:CancellationException) { throw e }
    catch(e:Exception) { null }
}

@Composable
internal fun OfflineMapLayer(origin:LocalTrackPoint,bounds:DoubleArray,modifier:Modifier=Modifier) {
    val context=LocalContext.current
    val revision by mapRevision.collectAsState()
    var size by remember { mutableStateOf(IntSize.Zero) }
    val padding=with(LocalDensity.current) { 16.dp.toPx().toDouble() }
    // Reset a previous image when the selected route or its screen projection changes.
    key(revision,origin,bounds.toList(),size,padding) {
        val frame by produceState<MapFrame?>(null) {
            if(size.width>padding*2 && size.height>padding*2 && bounds.size==4 && bounds.all { it.isFinite() })
                value=loadFrame(context,MapViewport(origin,bounds,size.width,size.height,padding))
        }
        Box(modifier.onSizeChanged { size=it }) {
            frame?.let { map->
                Image(map.bitmap.asImageBitmap(),null,Modifier.matchParentSize(),contentScale=ContentScale.FillBounds)
                if(map.attribution.isNotEmpty())Text(map.attribution,Modifier.align(Alignment.BottomEnd)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha=.9f)).padding(horizontal=3.dp),
                    style=MaterialTheme.typography.labelSmall,maxLines=2)
            }
        }
    }
}

@Composable
internal fun OfflineMapFiles() {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val revision by mapRevision.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf("") }
    val state by produceState<Pair<Boolean,RasterMapInfo?>>(false to null,revision) {
        value=withContext(Dispatchers.IO) {
            mapWrite.withLock {
                val file=mapFile(context)
                file.parentFile?.let { cleanImports(it) }
                val summary=try { if(file.isFile)openMap(file).use { info(it,layout(it)) } else null }
                    catch(e:Exception) { null }
                file.isFile to summary
            }
        }
    }
    val summary=state.second
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result->
        val uri=result.data?.data
        if(result.resultCode!=Activity.RESULT_OK || uri?.scheme!="content")return@rememberLauncherForActivityResult
        busy=true
        scope.launch {
            try {
                val saved=withContext(Dispatchers.IO) {
                    val input=context.contentResolver.openInputStream(uri) ?: throw IOException()
                    input.use { importRasterMap(context,it) }
                }
                message="Imported ${saved.name}."
            } catch(e:CancellationException) { throw e }
            catch(e:BadBasemap) { message=e.message.orEmpty() }
            catch(e:Exception) { message="Could not open this raster MBTiles file." }
            finally { busy=false }
        }
    }
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Text("Offline basemap",style=MaterialTheme.typography.titleMedium)
        summary?.let { Text(it.name);if(it.attribution.isNotEmpty())Text(it.attribution,style=MaterialTheme.typography.bodySmall) }
        Text("Choose a raster MBTiles file up to 128 MB. Stride keeps one map on this phone.",style=MaterialTheme.typography.bodySmall)
        Row {
            TextButton(enabled=!busy,onClick={
                try { picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*").putExtra(Intent.EXTRA_LOCAL_ONLY,true)) }
                catch(e:android.content.ActivityNotFoundException) { message="The Android file picker is unavailable." }
            }) { Text(if(busy)"Importing…" else if(!state.first)"Import map" else "Replace map") }
            if(state.first)TextButton(enabled=!busy,onClick={confirm=true}) { Text("Remove map") }
        }
        if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodySmall)
    }
    if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("Remove offline map?")},
        text={Text("This removes the map copy stored by Stride.")},
        confirmButton={TextButton(onClick={
            confirm=false
            scope.launch {
                try { removeRasterMap(context);message="Offline map removed." }
                catch(e:IOException) { message="Could not remove the offline map." }
            }
        }) { Text("Remove map") }},
        dismissButton={TextButton(onClick={confirm=false}) { Text("Cancel") }})
}
