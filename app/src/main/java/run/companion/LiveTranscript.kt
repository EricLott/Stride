package run.companion

import android.content.Context
import org.json.JSONObject

/** Keep partial captions only for the same uninterrupted transcript grant. */
internal class LiveTranscript(private val context:Context) {
    private var grant=""
    private val user=StringBuilder()
    private val assistant=StringBuilder()
    fun receive(event:JSONObject){
        val content=event.optJSONObject("serverContent")
        if(event.optJSONObject("voiceActivity")?.optString("type")=="ACTIVITY_START") flush()
        if(content==null || (!content.has("inputTranscription") && !content.has("outputTranscription") &&
                !content.optBoolean("turnComplete") && !content.optBoolean("interrupted")))return
        val current=RdTelemetry.access(context).turns
        if(current!=grant){user.clear();assistant.clear();grant=current}
        if(grant.isEmpty())return
        user.append(content.optJSONObject("inputTranscription")?.optString("text").orEmpty())
        assistant.append(content.optJSONObject("outputTranscription")?.optString("text").orEmpty())
        if(content.optBoolean("turnComplete") || content.optBoolean("interrupted") ||
            user.length>2000 || assistant.length>2000) flush()
    }
    fun flush(){
        if(grant.isNotEmpty() && RdTelemetry.access(context).turns==grant){
            RdTelemetry.transcript(context,"user",user.toString())
            RdTelemetry.transcript(context,"assistant",assistant.toString())
        }
        user.clear();assistant.clear()
    }
}
