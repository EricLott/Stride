package run.companion

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JournalPhotoTest {
    @Test fun copiedPhotoIsResizedAndDoesNotKeepSourceMetadata() {
        val source=Bitmap.createBitmap(1600,400,Bitmap.Config.ARGB_8888)
        val raw=ByteArrayOutputStream()
        source.compress(Bitmap.CompressFormat.JPEG,95,raw)
        source.recycle()
        val jpeg=raw.toByteArray()
        val marker="test-only location metadata".toByteArray()
        val annotated=jpeg.copyOfRange(0,2)+byteArrayOf(-1,-2,0,(marker.size+2).toByte())+marker+jpeg.copyOfRange(2,jpeg.size)
        val copy=prepareJournalPhoto(annotated.inputStream())
        assertTrue(copy.size in 1..JOURNAL_PHOTO_BYTES)
        assertFalse(String(copy,Charsets.ISO_8859_1).contains(String(marker)))
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeByteArray(copy,0,copy.size,bounds)
        assertEquals(960,bounds.outWidth)
        assertEquals(240,bounds.outHeight)
    }
}
