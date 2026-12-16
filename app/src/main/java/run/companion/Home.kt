package run.companion

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

class Home:ComponentActivity(){
    private val store by lazy{Data.of(this).store()}
    private val prefs by lazy{getSharedPreferences("connection",0)}
    private var message by mutableStateOf("")
    private var openCoach by mutableStateOf(false)
    private var audioSettings by mutableStateOf(false)
    private fun allowed(p:String)=checkSelfPermission(p)==PackageManager.PERMISSION_GRANTED
    private val permissions=registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){begin()}
    private fun command(a:String){startService(Intent(this,Tracker::class.java).setAction(a))}
    private fun voiceConfigured()= !CoachService.state.value.active && prefs.getBoolean("voiceEnabled",true) && prefs.getString("url","").orEmpty().isNotBlank()
    private fun requestRun(){
        val list=mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION)
        if(Build.VERSION.SDK_INT>=33)list.add(Manifest.permission.POST_NOTIFICATIONS)
        if(voiceConfigured())list.add(Manifest.permission.RECORD_AUDIO)
        permissions.launch(list.toTypedArray())
    }
    override fun onNewIntent(intent:Intent){
        super.onNewIntent(intent)
        if(intent.action=="Coach")openCoach=true
    }
    override fun dispatchTouchEvent(event:android.view.MotionEvent):Boolean{
        if(event.actionMasked==android.view.MotionEvent.ACTION_UP) RdTelemetry.event(this,"tap","touch_up")
        return super.dispatchTouchEvent(event)
    }
    override fun onStart(){
        super.onStart()
        RdTelemetry.event(this,"lifecycle","foreground")
    }
    override fun onStop(){
        RdTelemetry.event(this,"lifecycle","background")
        if(!isChangingConfigurations && Tracker.live.value.id==0L && CoachService.state.value.active && !CoachService.state.value.access.handsFree)
            CoachService.stop(this)
        super.onStop()
    }
    private fun begin(){
        if(!allowed(Manifest.permission.ACCESS_FINE_LOCATION)){message="Enable precise location to record distance.";return}
        val voice=voiceConfigured() && allowed(Manifest.permission.RECORD_AUDIO)
        startForegroundService(Intent(this,Tracker::class.java).setAction("Start").putExtra("voice",voice));message=""
    }
    @OptIn(ExperimentalLayoutApi::class)
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        RdTelemetry.start(this)
        openCoach=state==null && intent.action=="Coach"
        TranscriptDelivery.schedule(applicationContext)
        enableEdgeToEdge()
        setContent {
            val scope=rememberCoroutineScope()
            LaunchedEffect(Unit){
                val unfinished=store.unfinishedIds()
                val orphaned=unfinished.filter{it!=Tracker.live.value.id}
                if(orphaned.isNotEmpty())store.recover(orphaned)
            }
            val rows by remember{store.settings()}.collectAsState(emptyList())
            val savedRuns by remember{store.history()}.collectAsState(initial=null)
            val runs=savedRuns.orEmpty()
            val departure=remember(rows){rows.auroraDeparture()}
            var expeditionError by remember{mutableStateOf("")}
            val live by Tracker.live.collectAsState()
            DisposableEffect(live.id){
                val keepOn=live.id!=0L && prefs.getBoolean("keepScreenOn",false)
                if(keepOn)window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                onDispose{if(keepOn)window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)}
            }
            val heartRate by Tracker.heartRate.collectAsState()
            val audio by Tracker.audio.collectAsState()
            val conversation by CoachService.state.collectAsState()
            val review by CoachService.review.collectAsState()
            val startError by Tracker.startError.collectAsState()
            val profile=rows.setting("App","profile","River")
            val profileName=rows.persona(profile).name
            val draftState=rememberSaveable{mutableStateOf(Bundle())}
            var tab by rememberSaveable{mutableStateOf("Run")}
            LaunchedEffect(tab){ RdTelemetry.event(this@Home,"screen",tab) }
            LaunchedEffect(openCoach){if(openCoach){tab="Coach";openCoach=false}}
            var transcriptId by rememberSaveable{mutableLongStateOf(0L)}
            val showingTranscript = tab=="History" && transcriptId!=0L
            BackHandler(enabled=showingTranscript){transcriptId=0L}
            var recapId by rememberSaveable{mutableLongStateOf(0L)}
            val recap=runs.firstOrNull{it.id==recapId && it.status=="Finished"}
            var freshRecapId by rememberSaveable{mutableLongStateOf(0L)}
            var following by rememberSaveable{mutableLongStateOf(0L)}
            var followFrom by rememberSaveable{mutableLongStateOf(-1L)}
            var followTo by rememberSaveable{mutableLongStateOf(-1L)}
            BackHandler(enabled=tab!="Run" && !showingTranscript){tab="Run"}
            StrideTheme{Surface(Modifier.fillMaxSize(),color=MaterialTheme.colors.background){
                review?.let { request ->
                    ReviewAction(request){proposal->
                        val draft=proposal.calendar
                        try {
                            if(draft!=null){
                                val calendar=android.provider.CalendarContract.Events.CONTENT_URI
                                startActivity(Intent(Intent.ACTION_INSERT,calendar)
                                    .putExtra(android.provider.CalendarContract.Events.TITLE,draft.title)
                                    .putExtra(android.provider.CalendarContract.EXTRA_EVENT_BEGIN_TIME,draft.atMs)
                                    .putExtra(android.provider.CalendarContract.EXTRA_EVENT_END_TIME,draft.atMs+draft.minutes*60000L))
                            }
                            proposal.workout?.let { action ->
                                tab="Run"
                                when(action){
                                    "start"->requestRun()
                                    "pause"->command("Pause")
                                    "resume"->command("Resume")
                                    "finish"->{freshRecapId=live.id;recapId=live.id;command("End")}
                                }
                            }
                            true
                        }catch(_:android.content.ActivityNotFoundException){
                            android.widget.Toast.makeText(this@Home,"Open a calendar app to schedule this step.",android.widget.Toast.LENGTH_LONG).show()
                            false
                        }
                    }
                }
                Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()){
                    RouteEntrance(tab,Modifier.fillMaxWidth().weight(1f)){
                    if(showingTranscript) {
                        key(transcriptId){TranscriptReview(store,transcriptId){transcriptId=0L}}
                    } else Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(16.dp)){
                    when(tab){
                        "Run"->{
                            RunMasthead()
                            if(live.id==0L){
                                val startRun:()->Unit=::requestRun
                                if(recap!=null){
                                    RunRecap(recap,runs,celebrate=recap.id==freshRecapId){freshRecapId=0L;tab="History"}
                                    WorkoutJournal(recap,runs,store)
                                    RunAnalysis(recap,store)
                                    if(departure!=null && recap.id>=departure.startedAt && recap.points()>0){
                                        val active=remember(recap,runs,departure){auroraActiveMillis(runs,departure,recap.id)}
                                        val before=remember(recap,runs,departure){auroraActiveMillis(runs,departure,recap.id-1)}
                                        if(active>before) {
                                            val stops=(active/(departure.minutesPerStop*60_000L)).toInt()
                                            TextButton(onClick={tab="Trail"}){
                                                Text("Open expedition · $stops of 3 scenes")
                                            }
                                        }
                                    }
                                    StrideButton("Start run",startRun,Modifier.fillMaxWidth())
                                }else ReadyCard(profileName,startRun)
                            }else{
                                LiveMetrics(profileName,live,if(conversation.active) conversation.status else audio,rows.runDisplay(profile))
                                RaceCard(live)
                                if(profile==RD_PROFILE && live.hasVoice && !conversation.active)RunDeliveryStatus(store,live.id)
                                if(!conversation.active) TextButton(onClick={tab="Coach"}) { Text("Talk to Gemini") }
                                val heartLabel=heartRate.label(System.currentTimeMillis())
                                if(heartLabel.isNotEmpty())Text("Versa 2 heart rate · "+heartLabel)
                                if(live.checkpointFailed)Text("Tracking continues. Check phone storage so Stride can save your progress.")
                                if(live.detailIncomplete)Text("Some distance samples could not be saved. Stride is still tracking distance and active time.")
                            }
                            FollowedRoute(following,followFrom,followTo,store,live){following=0L}
                            if(live.status=="Save failed")Text("Your run is still here. Check phone storage, then retry.")
                            if(live.status=="Running" && live.hasVoice)TextButton(onClick={command("Mute")}){Text("Mute / reconnect headset")}
                            val issue=message.ifBlank{startError}
                            if(issue.isNotBlank() && live.id==0L){
                                Text(issue)
                                val needsPermission=!allowed(Manifest.permission.ACCESS_FINE_LOCATION)
                                val locationOff=!getSystemService(android.location.LocationManager::class.java)
                                    .isProviderEnabled(android.location.LocationManager.GPS_PROVIDER)
                                if(needsPermission || locationOff){
                                    TextButton(onClick={
                                        val intent=if(needsPermission) Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            android.net.Uri.fromParts("package",packageName,null))
                                        else Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                                        try{startActivity(intent)}catch(e:android.content.ActivityNotFoundException){
                                            message="Open Android Settings, enable precise location for Stride, then retry."
                                        }
                                    }){Text(if(needsPermission)"Open app settings" else "Open location settings")}
                                }
                            }
                            if(live.id==0L){
                                WeekSummary(runs){freshRecapId=0L;tab="Trail"}
                                if(recap==null){
                                    val last=runs.firstOrNull{it.status=="Finished"}
                                    if(last!=null)RecentRun(last){freshRecapId=0L;recapId=last.id}
                                    else TextButton(onClick={tab="Settings"}){Text("Choose a companion")}
                                }
                            }
                        }
                        "Coach"->CoachScreen(store,rows,profile,runs,live,conversation){
                            audioSettings=true
                            tab="Settings"
                        }
                        "Trail"->{
                            TrailCard(runs) {
                                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                    PersonalGoals(runs,store)
                                    PlanCalendar(runs,rows,store)
                                    RouteSuggestion(store){id->following=id;followFrom=-1;followTo=-1;tab="Run"}
                                }
                                AuroraPostcard(runs,departure,canStart=savedRuns!=null && live.id==0L,onStart={choice->
                                    scope.launch {
                                        try {
                                            store.startAuroraExpedition(choice)
                                            expeditionError=""
                                        } catch (e:android.database.SQLException) {
                                            expeditionError="Could not save your expedition. Tap Start expedition to retry."
                                        }
                                    }
                                },startError=expeditionError)
                            }
                        }
                        "History"->{
                            val recorded by remember(store){store.transcriptRunIds()}.collectAsState(emptyList())
                            var details by rememberSaveable{mutableStateOf(false)}
                            HistoryHeading(runs)
                            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                HistoryPostcards(runs,live.id==0L){id->freshRecapId=0L;recapId=id;tab="Run"}
                                TrainingLog(runs)
                                if(live.id==0L)RunSearch(runs,store){id->freshRecapId=0L;recapId=id;tab="Run"}
                                RouteLibrary(runs,store,live.id==0L){id,from,to->
                                    following=id;followFrom=from;followTo=to;tab="Run"
                                }
                                ActivityFiles(runs,store){id->if(live.id==0L){freshRecapId=0L;recapId=id;tab="Run"}}
                                androidx.compose.material3.OutlinedButton(onClick={details=!details}){
                                    Text(if(details)"Hide training details" else "Training details")
                                }
                            }
                            if(details){
                                PersonalBests(store)
                                GearSummary(runs,store)
                                TrainingLoad(runs,store)
                            }
                            if(runs.isEmpty())EmptyHistory(profileName){tab="Run"}
                            runs.forEach{run->
                                StridePanel(modifier=Modifier.fillMaxWidth()){
                                    if(run.manual)Text("Manual run",style=MaterialTheme.typography.caption)
                                    Text(java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM,java.text.DateFormat.SHORT).format(java.util.Date(run.id)),
                                        style=MaterialTheme.typography.caption)
                                    Spacer(Modifier.height(8.dp))
                                    Text("%.2f km   ·   %s   ·   %s".format(run.meters/1000,duration(run.ms),run.status),style=MaterialTheme.typography.subtitle1)
                                    if(run.points()>0)Text("+${run.points()} XP",color=MaterialTheme.colors.secondary)
                                    Row(Modifier.fillMaxWidth()){
                                        if(run.status=="Finished" && live.id==0L)TextButton(onClick={freshRecapId=0L;recapId=run.id;tab="Run"}){Text("View recap")}
                                        if(run.id in recorded && run.status in listOf("Finished","Interrupted"))
                                            TextButton(onClick={transcriptId=run.id}){Text("View transcript")}
                                    }
                                }
                            }
                        }
                        "Settings"->StrideSettings(store,rows,profile,prefs,live.id!=0L,draftState,openAudio=audioSettings,
                            onCompanion={name->
                                if(conversation.active)CoachService.stop(this@Home)
                                scope.launch{
                                    store.save(Setting("App","profile",name))
                                    if(Tracker.live.value.id!=0L)command("Profile")
                                }
                            },onSavedConnection={
                                RdTelemetry.start(this@Home)
                                if(conversation.active)CoachService.stop(this@Home)
                                tab=if(audioSettings)"Coach" else "Run"
                                audioSettings=false
                            })
                    }
                    }
                    }
                    if(conversation.active)CoachBar(conversation){tab="Coach"}
                    if((tab=="Run" || tab=="Coach") && live.id!=0L){
                        RunActions(live.status,
                            onPauseResume={command(if(live.status=="Paused")"Resume" else "Pause")},
                            onFinish={freshRecapId=live.id;recapId=live.id;tab="Run";command("End")},
                            onRetry={freshRecapId=live.id;recapId=live.id;command("RetrySave")})
                    }
                    StrideDock(tab){destination->if(destination!="Run")freshRecapId=0L;audioSettings=false;tab=destination;transcriptId=0L}
                }
            }}
        }
    }
}
fun duration(ms:Long)="%d:%02d".format(ms/60000,ms/1000%60)
fun pace(ms:Long,m:Double)=if(m>=15)duration((ms*1000/m).toLong())+"/km" else "—"
