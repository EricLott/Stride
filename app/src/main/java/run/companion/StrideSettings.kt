package run.companion

import android.content.SharedPreferences
import android.os.Bundle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable internal fun StrideSettings(
    store:Store, rows:List<Setting>, profile:String, prefs:SharedPreferences, running:Boolean,
    draftState:MutableState<Bundle>, onCompanion:(String)->Unit, onSavedConnection:()->Unit, openAudio:Boolean=false
) {
    var section by rememberSaveable{mutableStateOf(if(openAudio)"Audio" else "Companion")}
    var drafts by draftState
    val scope=rememberCoroutineScope()
    val context=LocalContext.current.applicationContext
    Text("Preferences",style=MaterialTheme.typography.headlineLarge,fontWeight=FontWeight.Black)
    SettingSections(section){section=it}
    LaunchedEffect(section){RdTelemetry.event(context,"screen","settings_"+section.lowercase())}
    if(section=="Training"){
        RunDisplaySettings(store,rows,profile)
        var autoPause by remember{mutableStateOf(prefs.getBoolean("autoPause",false))}
        var screenOn by remember{mutableStateOf(prefs.getBoolean("keepScreenOn",false))}
        var tracks by remember{mutableStateOf(prefs.getBoolean("savePrivateTrack",false))}
        var confirmErase by remember{mutableStateOf(false)}
        var result by remember{mutableStateOf("")}
        StridePanel(Modifier.fillMaxWidth()){
            SettingToggle("Auto-pause when stopped",autoPause){autoPause=it;prefs.edit().putBoolean("autoPause",it).apply()}
            SettingToggle("Keep the screen on during a run",screenOn){screenOn=it;prefs.edit().putBoolean("keepScreenOn",it).apply()}
            Text("Recording options apply to your next run.",style=MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            SettingToggle("Save GPS tracks on this phone",tracks){enabled->
                tracks=enabled
                prefs.edit().putBoolean("savePrivateTrack",enabled).apply()
            }
            Text("Save precise locations for route following and your personal heatmap. Turning this on applies to new runs.",
                style=MaterialTheme.typography.bodyMedium)
            if(!running){
                if(confirmErase){
                    Text("Erase the coordinates from every recorded run on this phone? Run summaries stay in History.")
                    Row {
                        TextButton(onClick={confirmErase=false}){Text("Keep tracks")}
                        TextButton(onClick={scope.launch{
                            if(Tracker.live.value.id!=0L)return@launch
                            result=try{store.eraseAllTracks();"Recorded GPS tracks erased."}
                            catch(e:android.database.SQLException){"Could not erase tracks. Try again."}
                            confirmErase=false
                        }}){Text("Erase all coordinates")}
                    }
                }else TextButton(onClick={confirmErase=true;result=""}){Text("Erase recorded GPS tracks")}
            }
            if(result.isNotEmpty())Text(result)
        }
    }
    if(section=="Companion"){
        val persona=rows.persona(profile)
        CompanionPicker(profile,onCompanion,persona)
        PersonaSettings(store,rows,profile,onCompanion)
        LiveVoiceSettings(store,rows,profile)
        if(profile==RD_PROFILE){
            var conversation by remember { mutableStateOf(prefs.getBoolean("researchConversation",true)) }
            StridePanel(Modifier.fillMaxWidth()){
                SettingToggle("Conversation mode",conversation){
                    conversation=it
                    prefs.edit().putBoolean("researchConversation",it).apply()
                }
                Text(if(conversation)"Talk naturally. Ask for a pace alert or say “mark that” to save a moment."
                     else "The companion waits for a question or a request. You can still mark feedback.",
                    style=MaterialTheme.typography.bodyMedium)
                if(running)Text("Voice mode changes apply on reconnect.",style=MaterialTheme.typography.labelMedium)
            }
        }
        StridePanel(Modifier.fillMaxWidth()){
            var global by rememberSaveable{mutableStateOf(false)}
            val owner=if(global)"All" else profile
            TextButton(onClick={global=!global}){Text(if(global)"Editing shared defaults" else "Editing "+persona.name)}
            for(dial in Dial.values().filter{global || profile!=RD_PROFILE || it!=Dial.Chattiness}){
                var value by remember(rows,owner,dial){mutableFloatStateOf(rows.dial(owner,dial).toFloat())}
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    Text(dial.name,style=MaterialTheme.typography.titleMedium)
                    Text(value.toInt().toString(),style=MaterialTheme.typography.labelLarge)
                }
                Slider(value=value,onValueChange={value=it},valueRange=0f..100f,
                    onValueChangeFinished={scope.launch{store.save(Setting(owner,dial.name,value.toInt().toString()))}})
                if(!global)TextButton(onClick={scope.launch{store.clear(owner,dial.name)}}){Text("Use shared "+dial.name.lowercase())}
            }
        }
    }
    val fields=when(section){"Companion"->listOf("Instructions","Memory");"Training"->listOf("Goal","Plan");else->emptyList()}
    for(field in fields){
        val target=if(section=="Training")"All" else profile
        val key="$target/$field"
        val value=drafts.getString(key) ?: rows.setting(target,field)
        StridePanel(Modifier.fillMaxWidth()){
            OutlinedTextField(value=value,onValueChange={edit->drafts=Bundle(drafts).apply{putString(key,edit.take(600))}},
                label={Text("$field · "+if(target=="All")target else rows.persona(profile).name)},modifier=Modifier.fillMaxWidth(),minLines=2,shape=MaterialTheme.shapes.medium)
            TextButton(onClick={scope.launch{
                store.save(Setting(target,field,value))
                if(drafts.getString(key)==value)drafts=Bundle(drafts).apply{remove(key)}
            }}){Text("Save "+field.lowercase())}
        }
    }
    // Leave unsaved connection values in memory while moving between sections.
    var url by remember{mutableStateOf(prefs.getString("url","").orEmpty())}
    var token by remember{mutableStateOf(DeviceKey.open(prefs.getString("token","")))}
    var interval by remember{mutableStateOf(prefs.getInt("interval",3).toString())}
    var splits by remember{mutableStateOf(prefs.getBoolean("splits",false))}
    var voice by remember{mutableStateOf(prefs.getBoolean("voiceEnabled",!openAudio || url.isNotBlank()))}
    var fitbit by remember{mutableStateOf(prefs.getBoolean("fitbitHeartRate",false))}
    if(section=="Audio"){
        StridePanel(Modifier.fillMaxWidth()){
            SettingToggle("Speak kilometer splits in offline mode",splits){splits=it;prefs.edit().putBoolean("splits",it).apply()}
            HorizontalDivider()
            SettingToggle("Start legacy voice with a run",voice){voice=it}
            Text("Starts the original OpenAI coach with a run. To use Gemini instead, turn this off and start a conversation from Coach.",style=MaterialTheme.typography.bodySmall)
            SettingToggle("Show Versa 2 heart rate",fitbit){fitbit=it}
            if(fitbit)Text("For watches with Stride Pulse already installed, open it and tap Start sharing. Google ended third-party gallery installs on Versa 2 in November 2026.")
        }
        StridePanel(Modifier.fillMaxWidth()){
            Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("Run connections",style=MaterialTheme.typography.titleLarge)
                if(running)Text("Saved connection changes apply to your next run.")
                OutlinedTextField(url,{url=it},Modifier.fillMaxWidth(),label={Text("Backend HTTPS URL")},singleLine=true,shape=MaterialTheme.shapes.medium)
                OutlinedTextField(token,{token=it},Modifier.fillMaxWidth(),label={Text("Device token")},singleLine=true,
                    visualTransformation=PasswordVisualTransformation(),shape=MaterialTheme.shapes.medium)
                OutlinedTextField(interval,{interval=it},Modifier.fillMaxWidth(),label={Text("Decision interval in seconds")},singleLine=true,shape=MaterialTheme.shapes.medium)
                val error=if(fitbit && url.isBlank())"Enter your Fitbit relay HTTPS address." else connectionError(url,token,interval)
                var saveError by remember(url,token,interval,voice,fitbit){mutableStateOf<String?>(null)}
                (error ?: saveError)?.let{Text(it,color=MaterialTheme.colorScheme.error)}
                StrideButton("Save connection",onClick={
                    val sealed=try{DeviceKey.seal(token.trim())}catch(e:Exception){
                        saveError="Android couldn’t secure the device token. Unlock your phone and try saving again."
                        return@StrideButton
                    }
                    prefs.edit().putString("url",url.trim()).putString("token",sealed).putInt("interval",interval.trim().toInt())
                        .putBoolean("voiceEnabled",voice).putBoolean("fitbitHeartRate",fitbit).apply()
                    TranscriptDelivery.schedule(context)
                    onSavedConnection()
                },modifier=Modifier.fillMaxWidth(),enabled=error==null)
            }
        }
        RdTelemetrySettings()
        DesktopSyncSettings(store,prefs)
    }
}

@Composable private fun DesktopSyncSettings(store:Store,prefs:SharedPreferences){
    val context=LocalContext.current.applicationContext
    val url=prefs.getString("url","").orEmpty()
    val destination=TranscriptDelivery.destination(url)
    var enabled by remember(url){mutableStateOf(TranscriptDelivery.enabled(context,url))}
    val status by TranscriptDelivery.status.collectAsState()
    val pending by remember(store,destination){store.pendingTranscriptCount(destination.orEmpty())}.collectAsState(-1)
    StridePanel(Modifier.fillMaxWidth()){
        Text("Desktop transcripts",style=MaterialTheme.typography.titleLarge)
        if(destination==null) Text("Save your PC’s HTTPS address and device token first.")
        else {
            Text("Sync saved and future R&D transcripts and bookmarks to $destination.",style=MaterialTheme.typography.bodyMedium)
            SettingToggle("Sync to paired desktop",enabled){
                if(it) TranscriptDelivery.enable(context,url) else TranscriptDelivery.disable(context)
                enabled=TranscriptDelivery.enabled(context,url)
            }
            if(enabled){
                if(pending>=0)Text(if(pending==0)"No entries waiting to sync." else "$pending entries waiting to sync.")
                if(status.isNotBlank())Text(status,style=MaterialTheme.typography.bodyMedium)
                TextButton(onClick={TranscriptDelivery.schedule(context)}){Text("Sync now")}
            }
        }
    }
}

@Composable private fun SettingToggle(name:String,value:Boolean,onChange:(Boolean)->Unit){
    Row(Modifier.fillMaxWidth().heightIn(min=56.dp).toggleable(value=value,role=Role.Checkbox,onValueChange=onChange),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
        Text(name,Modifier.weight(1f),style=MaterialTheme.typography.bodyLarge)
        Switch(checked=value,onCheckedChange=null)
    }
}
