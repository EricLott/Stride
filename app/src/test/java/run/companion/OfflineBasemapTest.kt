package run.companion

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlinx.coroutines.runBlocking

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=[33])
class OfflineBasemapTest {
    @get:Rule val temp=TemporaryFolder()
    private val app:Context get()=object:ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getNoBackupFilesDir():File=temp.root
    }
    private fun png(color:Int):ByteArray {
        val bitmap=Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val out=ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG,100,out)
        bitmap.recycle()
        return out.toByteArray()
    }
    private fun fixture(name:String,normalized:Boolean=false,format:String="png",scheme:String="tms"):File {
        val file=File(temp.root,name)
        SQLiteDatabase.openOrCreateDatabase(file,null).use { db->
            db.execSQL("CREATE TABLE metadata(name TEXT,value TEXT)")
            db.execSQL("INSERT INTO metadata VALUES ('name','Synthetic'),('attribution','Fixture'),('format',?),('scheme',?)",
                arrayOf(format,scheme))
            if(normalized) {
                db.execSQL("CREATE TABLE map(zoom_level INTEGER,tile_column INTEGER,tile_row INTEGER,tile_id TEXT)")
                db.execSQL("CREATE TABLE images(tile_id TEXT,tile_data BLOB)")
                db.execSQL("CREATE VIEW tiles AS SELECT zoom_level,tile_column,tile_row,tile_data FROM map JOIN images USING(tile_id)")
            } else db.execSQL("CREATE TABLE tiles(zoom_level INTEGER,tile_column INTEGER,tile_row INTEGER,tile_data BLOB)")
            for(row in 0..1) {
                val tile=png(if(row==1)Color.RED else Color.BLUE)
                if(normalized) {
                    db.execSQL("INSERT INTO map VALUES(1,1,?,?)",arrayOf(row,"row$row"))
                    db.execSQL("INSERT INTO images VALUES(?,?)",arrayOf("row$row",tile))
                } else db.execSQL("INSERT INTO tiles VALUES(1,1,?,?)",arrayOf(row,tile))
            }
        }
        return file
    }
    private fun view(lon:Double)=MapViewport(LocalTrackPoint(1,0,0,0.0,lon),doubleArrayOf(-1000.0,1000.0,-1000.0,1000.0),64,64,16.0)
    @Test fun flatAndNormalizedTmsImagesAlignAcrossTheEquatorAndFallbackOutsideCoverage()=runBlocking {
        for(normalized in listOf(false,true)) {
            val file=fixture("file-$normalized.mbtiles",normalized)
            val info=file.inputStream().use { importRasterMap(app,it) }
            assertEquals(listOf(1),info.zooms)
            val frame=loadFrame(app,view(30.0))!!
            assertEquals("Fixture",frame.attribution)
            assertEquals(Color.RED,frame.bitmap.getPixel(32,16))
            assertEquals(Color.BLUE,frame.bitmap.getPixel(32,48))
            assertNull(loadFrame(app,view(-30.0)))
        }
        removeRasterMap(app)
        assertNull(loadFrame(app,view(30.0)))
    }
    @Test fun invalidReplacementPreservesPreviousMap()=runBlocking {
        fixture("original.mbtiles").inputStream().use { importRasterMap(app,it) }
        for(file in listOf(fixture("vector.mbtiles",format="pbf"),fixture("xyz.mbtiles",scheme="xyz"))) {
            var rejected=false
            try { file.inputStream().use { importRasterMap(app,it) } } catch(e:IOException) { rejected=true }
            assertTrue(rejected)
            assertEquals(Color.RED,loadFrame(app,view(30.0))!!.bitmap.getPixel(32,16))
        }
    }
    @Test fun inverseViewMatchesTheRouteProjectionIncludingAntimeridian() {
        val origin=LocalTrackPoint(42,0,0,64.0,179.99)
        val end=projectPoint(64.02,-179.98,origin)
        val bounds=doubleArrayOf(0.0,end.east,0.0,end.north)
        val viewport=MapViewport(origin,bounds,560,400,16.0)
        val x=280+end.east/2*viewport.scale
        val y=200-end.north/2*viewport.scale
        assertEquals(-179.98,viewport.longitude(x),1e-8)
        assertEquals(64.02,viewport.latitude(y),1e-8)
        assertEquals(4,tmsRow(3,3))
    }
}
