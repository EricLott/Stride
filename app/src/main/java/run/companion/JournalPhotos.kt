package run.companion

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val JOURNAL_PHOTO_BYTES=384*1024
internal const val JOURNAL_PHOTO_LIMIT=4
private const val MAX_SOURCE_BYTES=16*1024*1024

internal fun journalPhotoId(bytes:ByteArray):String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** Re-encode only pixels. The local copy contains no source filename, location or EXIF fields. */
internal fun prepareJournalPhoto(input:InputStream):ByteArray {
    val raw=ByteArrayOutputStream()
    val buffer=ByteArray(8192)
    while(true) {
        val size=input.read(buffer)
        if(size<0)break
        if(raw.size()+size>MAX_SOURCE_BYTES)throw IOException("Photo exceeds the source limit")
        raw.write(buffer,0,size)
    }
    val source=ImageDecoder.createSource(ByteBuffer.wrap(raw.toByteArray()))
    val image=ImageDecoder.decodeBitmap(source) { decoder,info,_->
        val width=info.size.width
        val height=info.size.height
        if(width<=0 || height<=0 || width.toLong()*height>100_000_000L)throw IOException("Unsupported dimensions")
        val scale=minOf(1.0,960.0/maxOf(width,height))
        decoder.setTargetSize((width*scale).roundToInt().coerceAtLeast(1),(height*scale).roundToInt().coerceAtLeast(1))
        decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
    }
    try {
        for(quality in listOf(85,65,42)) {
            val encoded=ByteArrayOutputStream()
            if(!image.compress(Bitmap.CompressFormat.JPEG,quality,encoded))throw IOException("Encoding failed")
            if(encoded.size() in 1..JOURNAL_PHOTO_BYTES)return encoded.toByteArray()
        }
        throw IOException("Image exceeds the local copy limit")
    } finally { image.recycle() }
}

@Composable
internal fun JournalPhotos(runId:Long,store:Store) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val ids by remember(store,runId) { store.photoIds(runId) }.collectAsState(emptyList())
    var selected by rememberSaveable(runId) { mutableStateOf<String?>(null) }
    var message by rememberSaveable(runId) { mutableStateOf("") }
    var importing by remember(runId) { mutableStateOf(false) }
    var pickingFor by rememberSaveable { mutableLongStateOf(0L) }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result->
        val target=pickingFor
        pickingFor=0L
        if(result.resultCode!=Activity.RESULT_OK || target!=runId)return@rememberLauncherForActivityResult
        val uri=result.data?.data ?: return@rememberLauncherForActivityResult
        if(uri.scheme!="content") { message="Choose a photo from the Android file picker.";return@rememberLauncherForActivityResult }
        importing=true
        scope.launch {
            try {
                val outcome=withContext(Dispatchers.IO) {
                    val input=context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException()
                    store.attachPhoto(target,input.use(::prepareJournalPhoto))
                }
                message=when(outcome) {
                    PhotoResult.Added->"Photo saved on this phone."
                    PhotoResult.Duplicate->"This photo is already in the journal."
                    PhotoResult.Full->"Remove a photo before adding another."
                }
            } catch(e:CancellationException) { throw e }
            catch(e:SecurityException) { message="Photo access expired. Choose the photo again." }
            catch(e:FileNotFoundException) { message="The file is unavailable. Choose another photo." }
            catch(e:Exception) { message="Could not add this photo. Choose a readable image under 16 MB." }
            finally { importing=false }
        }
    }
    if(ids.isNotEmpty()) {
        Text("Run photos",style=MaterialTheme.typography.titleSmall)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            ids.forEachIndexed { index,id->
                Box(Modifier.weight(1f).height(62.dp).clickable { selected=id }) {
                    LocalPhoto(store,runId,id,thumbnail=true,label="Open run photo ${index+1}")
                }
            }
        }
    }
    if(ids.size<JOURNAL_PHOTO_LIMIT) TextButton(enabled=!importing,onClick={
        pickingFor=runId
        try {
            picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*").putExtra(Intent.EXTRA_LOCAL_ONLY,true))
        } catch(e:android.content.ActivityNotFoundException) { message="The Android file picker is unavailable." }
    }) { Text(if(importing) "Adding photo…" else "Add photo") }
    if(message.isNotEmpty())Text(message,style=MaterialTheme.typography.bodySmall)
    val chosen=selected
    if(chosen!=null && chosen in ids)AlertDialog(onDismissRequest={selected=null},title={Text("Run photo")},
        text={ Box(Modifier.fillMaxWidth().height(240.dp)) { LocalPhoto(store,runId,chosen,false,"Run photo") } },
        confirmButton={ TextButton(onClick={selected=null}) { Text("Close") } },
        dismissButton={ TextButton(onClick={
            scope.launch {
                try { store.removePhoto(runId,chosen);selected=null;message="Photo removed from this journal." }
                catch(e:android.database.SQLException) { message="Could not remove the photo. Try again." }
            }
        }) { Text("Remove photo") } })
}

@Composable
private fun LocalPhoto(store:Store,runId:Long,id:String,thumbnail:Boolean,label:String) {
    val decoded by produceState<Pair<Boolean,Bitmap?>>(false to null,store,runId,id,thumbnail) {
        value=true to withContext(Dispatchers.IO) {
            try {
                val bytes=store.photoBytes(runId,id) ?: return@withContext null
                BitmapFactory.decodeByteArray(bytes,0,bytes.size,BitmapFactory.Options().apply { inSampleSize=if(thumbnail) 4 else 1 })
            } catch(e:android.database.SQLException) { null }
        }
    }
    decoded.second?.let { Image(it.asImageBitmap(),label,Modifier.fillMaxSize(),contentScale=if(thumbnail)ContentScale.Crop else ContentScale.Fit) }
        ?: Text(if(decoded.first) "Photo unavailable" else "Loading photo…",style=MaterialTheme.typography.labelSmall)
}
