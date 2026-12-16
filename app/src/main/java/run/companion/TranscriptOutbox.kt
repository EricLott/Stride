package run.companion

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest

internal class DesktopHttpError(val code:Int):IOException("Desktop HTTP $code")
internal data class DeliveryResult(val accepted:Int,val blocked:Int)

internal fun validDesktopReceipt(body:String,runId:Long):Boolean {
    val ack=runCatching{JSONObject(body)}.getOrNull() ?: return false
    val acknowledged=ack.opt("runId")
    return ack.opt("ok")==true &&
        ((acknowledged is Long && acknowledged==runId) || (acknowledged is Int && acknowledged.toLong()==runId))
}

/** The phone retains every local turn. A receipt means this specific desktop acknowledged the turn. */
internal class TranscriptOutbox(
    private val store:Store,
    private val post:suspend (runId:Long,body:String)->Unit
) {
    private suspend fun send(runId:Long,rows:List<TranscriptEntry>) {
        var batch=JSONArray()
        var bytes=0
        suspend fun flush(){
            if(batch.length()==0)return
            post(runId,JSONObject().put("runId",runId).put("entries",batch).toString())
            batch=JSONArray()
            bytes=0
        }
        for(row in rows){
            // A long utterance can exceed the receiver's individual text limit. Only the
            // wire representation is split. All parts use stable IDs across retries.
            val needsParts=row.text.length>32768
            val hashedId=if(needsParts || row.itemId.length>256) MessageDigest.getInstance("SHA-256")
                .digest(row.itemId.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)} else null
            var start=0
            var part=0
            do{
                var end=minOf(start+32768,row.text.length)
                if(end<row.text.length && Character.isHighSurrogate(row.text[end-1]))end--
                val id=when{
                    needsParts->"stride-part-$hashedId-${(++part).toString().padStart(6,'0')}"
                    hashedId!=null->"stride-item-$hashedId"
                    else->row.itemId
                }
                val entry=JSONObject().put("itemId",id)
                    .put("role",if(row.role=="marker")"event" else row.role)
                    .put("text",row.text.substring(start,end)).put("atMs",row.atMs)
                    .put("marked",row.marked || row.role=="marker")
                val entryBytes=entry.toString().toByteArray(Charsets.UTF_8).size+1
                // Allow room for the envelope and JSON escaping. No request exceeds 256 KiB.
                if(batch.length()>=64 || bytes+entryBytes>230*1024)flush()
                batch.put(entry)
                bytes+=entryBytes
                start=end
            }while(start<row.text.length)
        }
        flush()
    }

    suspend fun drain(destination:String):DeliveryResult {
        var cursor=0L
        var accepted=0
        var blocked=0
        suspend fun deliver(runId:Long,rows:List<TranscriptEntry>){
            currentCoroutineContext().ensureActive()
            try{
                send(runId,rows)
                store.acknowledgeTranscripts(rows.map{TranscriptReceipt(destination,runId,it.itemId,it.role)})
                accepted+=rows.size
            }catch(e:DesktopHttpError){
                if(e.code !in setOf(400,409,413,422))throw e
                // An immutable identity conflict must not block unrelated turns or runs.
                if(rows.size==1){blocked++;return}
                val half=rows.size/2
                deliver(runId,rows.subList(0,half))
                deliver(runId,rows.subList(half,rows.size))
            }
        }
        while(true){
            currentCoroutineContext().ensureActive()
            val page=store.pendingTranscripts(destination,cursor)
            if(page.isEmpty())return DeliveryResult(accepted,blocked)
            for((runId,turns) in page.groupBy{it.entry.runId})deliver(runId,turns.map{it.entry})
            cursor=page.last().cursor
        }
    }
}
