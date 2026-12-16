package run.companion

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import kotlinx.coroutines.launch
import java.util.Locale

private const val LIVE_VOICE="GeminiVoice"
private val sensitivity=listOf("Default","Low","High")
private val thinking=listOf("Minimal","Low","Medium","High")
private val presets=listOf("Zephyr","Kore","Puck","Aoede","Charon","Fenrir","Leda","Orus","Sulafat","Callirrhoe")
private val limits=linkedMapOf(
    "prefixPaddingMs" to ("Speech lead-in (ms)" to 0..2000),
    "silenceDurationMs" to ("Pause before replying (ms)" to 100..5000),
    "temperature" to ("Temperature" to 0..2),
    "topP" to ("Top P" to 0..1),
    "topK" to ("Top K" to 1..100),
    "maxOutputTokens" to ("Reply token limit" to 64..8192)
)

internal data class LiveVoice(
    val voice:String="", val locale:String="", val reasoning:String="Minimal",
    val start:String="Default",val end:String="Default",val tuning:Map<String,String> = emptyMap(),
    val brief:Boolean=false, val showCaptions:Boolean=true
) {
    val deep get()=reasoning!="Minimal"
    init {
        require(voice.isEmpty() || (voice.matches(Regex("[A-Za-z][A-Za-z0-9_. -]{0,79}")) &&
            !voice.startsWith("voicekey_") && !voice.startsWith("voice_"))) { "Use a preset voice name." }
        require(locale.isEmpty() || (locale.matches(Regex("[a-zA-Z]{2,3}(-[a-zA-Z]{2,4})?(-[0-9]{3})?")) &&
            Locale.forLanguageTag(locale).language.isNotEmpty())) { "Use a language tag such as en-US." }
        require(start in sensitivity && end in sensitivity && reasoning in thinking)
        for((id,value) in tuning){
            val (label,range)=limits.getValue(id)
            val decimal=id in listOf("temperature","topP")
            val n=if(decimal)value.toDoubleOrNull() else value.toIntOrNull()?.toDouble()
            require(n!=null && n.isFinite() && n>=range.first && n<=range.last && (id!="topP" || n>0)) {
                "$label must be ${range.first}–${range.last}"+if(id=="topP")" and above zero." else "."
            }
        }
    }
    fun encode()=JSONObject().put("voice",voice).put("locale",locale).put("reasoning",reasoning)
        .put("start",start).put("end",end).put("tuning",JSONObject(tuning)).put("brief",brief)
        .put("captions",showCaptions).toString()

    fun applyTo(setup:JSONObject){
        val gen=setup.getJSONObject("generationConfig")
        val speech=JSONObject()
        if(voice.isNotEmpty())speech.put("voiceConfig",JSONObject().put("prebuiltVoiceConfig",JSONObject().put("voiceName",voice)))
        if(locale.isNotEmpty())speech.put("languageCode",locale)
        if(speech.length()>0)gen.put("speechConfig",speech)
        if(deep)gen.put("thinkingConfig",JSONObject().put("thinkingLevel",reasoning.uppercase()))
        val vad=JSONObject()
        if(start!="Default")vad.put("startOfSpeechSensitivity","START_SENSITIVITY_"+start.uppercase())
        if(end!="Default")vad.put("endOfSpeechSensitivity","END_SENSITIVITY_"+end.uppercase())
        for((id,value) in tuning)when(id){
            "prefixPaddingMs","silenceDurationMs"->vad.put(id,value.toInt())
            "topP","temperature"->gen.put(id,value.toDouble())
            else -> gen.put(id,value.toInt())
        }
        if(vad.length()>0)setup.put("realtimeInputConfig",JSONObject().put("automaticActivityDetection",vad))
    }
}

internal fun List<Setting>.liveVoice(profile:String):LiveVoice = runCatching {
    val raw=setting(profile,LIVE_VOICE)
    if(raw.isBlank())return LiveVoice()
    val j=JSONObject(raw)
    val values=j.getJSONObject("tuning")
    LiveVoice(j.getString("voice"),j.getString("locale"),j.getString("reasoning"),j.getString("start"),
        j.getString("end"),values.keys().asSequence().associateWith{values.getString(it)},j.getBoolean("brief"),j.optBoolean("captions",true))
}.getOrDefault(LiveVoice())

@Composable private fun VoiceOptions(label:String,choices:List<String>,selected:String,change:(String)->Unit){
    Text(label,style=MaterialTheme.typography.titleSmall)
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        for(choice in choices) FilterChip(selected==choice,{change(choice)},label={Text(choice)})
    }
}

@Composable internal fun LiveVoiceSettings(store:Store,rows:List<Setting>,profile:String) = key(profile) {
    val saved=rows.liveVoice(profile)
    val scope=rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    StridePanel(Modifier.fillMaxWidth()){
        Text("Gemini voice",style=MaterialTheme.typography.titleLarge)
        Text(saved.voice.ifBlank{"Default voice"}+" · "+saved.locale.ifBlank{"Auto language"}+" · "+saved.reasoning+" thinking")
        TextButton(onClick={open=true}){Text("Customize voice and timing")}
    }
    if(open){
        var voice by remember{mutableStateOf(saved.voice)}
        var locale by remember{mutableStateOf(saved.locale)}
        var level by remember{mutableStateOf(saved.reasoning)}
        var start by remember{mutableStateOf(saved.start)}
        var end by remember{mutableStateOf(saved.end)}
        var values by remember{mutableStateOf(saved.tuning)}
        var brief by remember{mutableStateOf(saved.brief)}
        var captions by remember{mutableStateOf(saved.showCaptions)}
        var advanced by remember{mutableStateOf(false)}
        var error by remember{mutableStateOf("")}
        AlertDialog(onDismissRequest={open=false},title={Text(rows.persona(profile).name+" · Voice")},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("Applies to the next conversation. Leave a field empty for Google’s default.")
                VoiceOptions("Preset voice",presets,voice){voice=it}
                OutlinedTextField(voice,{voice=it.take(80)},label={Text("Any Google preset name")},singleLine=true)
                OutlinedTextField(locale,{locale=it.take(15)},label={Text("Language, e.g. en-US")},singleLine=true)
                VoiceOptions("Thinking",thinking,level){level=it}
                Text("Minimal replies fastest. Deeper thinking can take longer and use more tokens.")
                Row { Checkbox(brief,{brief=it}); Text("Keep answers to one sentence",Modifier.padding(top=12.dp)) }
                Row { Checkbox(captions,{captions=it}); Text("Show live captions",Modifier.padding(top=12.dp)) }
                VoiceOptions("Detect my voice",sensitivity,start){start=it}
                Text("Low helps ignore background sound. High detects more interruptions.")
                VoiceOptions("Detect the end of my turn",sensitivity,end){end=it}
                Text("Low gives you more room to pause.")
                TextButton(onClick={advanced=!advanced}){Text("Advanced timing and generation")}
                if(advanced) {
                    Text("Custom values depend on model support. Reset if the connection fails.")
                    for((id,limit) in limits)OutlinedTextField(values[id].orEmpty(),{
                        values=if(it.isBlank())values-id else values+(id to it.take(10))
                    },label={Text(limit.first)},singleLine=true)
                }
                TextButton(onClick={voice="";locale="";level="Minimal";start="Default";end="Default"
                    values=emptyMap();brief=false;captions=true;error=""}){Text("Reset to defaults")}
                if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
            }
        },confirmButton={TextButton(onClick={scope.launch{
            try {
                val next=LiveVoice(voice.trim(),locale.trim(),level,start,end,values,brief,captions)
                if(store.saveLiveVoice(profile,saved.encode(),next.encode()))open=false
                else error="Profile changed. Reopen voice settings."
            } catch(e:IllegalArgumentException){error=e.message.orEmpty()}
            catch(_:android.database.SQLException){error="Unable to save voice settings."}
        }}){Text("Save voice")}},dismissButton={TextButton(onClick={open=false}){Text("Cancel")}})
    }
}
