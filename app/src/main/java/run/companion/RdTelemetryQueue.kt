package run.companion

import androidx.room.*
import org.json.JSONArray
import org.json.JSONObject

// Do not couple the disposable diagnostics queue to the user's workout database.
@Entity
internal data class RdItem(@PrimaryKey val id:String, val grant:String, val json:String)

@Dao
internal abstract class RdQueue {
    @Insert(onConflict=OnConflictStrategy.IGNORE) abstract suspend fun insert(row:RdItem)
    @Query("DELETE FROM RdItem WHERE rowid <= (SELECT rowid FROM RdItem ORDER BY rowid DESC LIMIT 1 OFFSET 2048)")
    abstract suspend fun trim()
    @Query("DELETE FROM RdItem WHERE grant NOT IN (:grants)") abstract suspend fun revoke(grants:List<String>)
    @Query("SELECT * FROM RdItem WHERE grant IN (:grants) ORDER BY rowid LIMIT 16")
    abstract suspend fun batch(grants:List<String>):List<RdItem>
    @Query("DELETE FROM RdItem WHERE id IN (:ids)") abstract suspend fun remove(ids:List<String>)
    @Transaction open suspend fun enqueue(row:RdItem) {
        insert(row)
        trim()
    }
    suspend fun deliver(grants:List<String>,post:(String)->String):Boolean {
        val rows=batch(grants)
        if(rows.isEmpty())return false
        val body=JSONArray()
        rows.forEach { body.put(JSONObject(it.json)) }
        val reply=JSONObject(post(body.toString()))
        val ids=reply.getJSONArray("ids")
        check(reply.opt("ok")==true && ids.length()==rows.size && rows.indices.all{ids.opt(it)==rows[it].id})
        remove(rows.map{it.id})
        return true
    }
}

@Database(entities=[RdItem::class],version=1,exportSchema=false)
internal abstract class RdDatabase:RoomDatabase() {
    abstract fun queue():RdQueue
}

internal object RdFields {
    val labels=setOf("tap","screen","lifecycle","coach","tool","tracker","connection","audio",
        "error","feature","cue","tool_result")
    val metrics=setOf("tool_ms","first_audio_ms","run_meters","active_seconds","pace_seconds_km","elapsed_seconds")
    val identifier=Regex("[a-z][a-z0-9_]{0,47}")
    val counts=0L..1_000_000_000L
    private val credential=Regex("""(?i)(?:bearer\s+\S+|(?:AIza|sk-|auth_tokens/)[a-z0-9_.=/-]{8,}|[a-z0-9_-]{32,})""")
    fun transcript(text:String)=credential.replace(text.trim(),"[redacted]").take(2048).dropLastWhile{it.isHighSurrogate()}
    fun usage(raw:JSONObject):JSONObject {
        val result=JSONObject()
        fun add(key:String,number:Any?) {
            if(number is Number && number.toLong() in counts)result.put(key,number.toLong())
        }
        for((prefix,key) in mapOf("prompt" to "prompt","response" to "response","candidates" to "response",
            "toolUsePrompt" to "tool","cachedContent" to "cached","total" to "total","thoughts" to "thoughts")){
            add(key,raw.opt(prefix+"TokenCount"))
            if(key=="total" || key=="thoughts")continue
            val details=raw.optJSONArray((if(prefix=="cachedContent")"cache" else prefix)+"TokensDetails") ?: continue
            for(i in 0 until details.length()){
                val item=details.optJSONObject(i) ?: continue
                val modality=item.optString("modality").lowercase()
                if(modality in setOf("audio","text","image","video"))add(key+"_"+modality,item.opt("tokenCount"))
            }
        }
        return result
    }
}
