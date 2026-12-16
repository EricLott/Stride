package run.companion

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.database.sqlite.SQLiteException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.io.IOException
import java.io.Writer
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun manualWorkout(km:String,minutes:String,seconds:String,start:LocalDateTime,zone:ZoneId,
                           occurrence:Int,asOf:Instant):Workout{
    val meters=positiveDecimal(km,"distance")*1000
    val min=minutes.trim().ifEmpty{"0"}.toLongOrNull()
    val sec=seconds.trim().ifEmpty{"0"}.toLongOrNull()
    require(min!=null && min>=0 && sec!=null && sec in 0L..59L){"Enter whole minutes and seconds from 0 to 59."}
    val offset=zone.rules.getValidOffsets(start).getOrNull(occurrence)
        ?: throw IllegalArgumentException("This local time does not exist. Choose another start time.")
    val id=start.toInstant(offset).toEpochMilli()
    val now=asOf.toEpochMilli()
    require(id in 1..now){"Choose a start time in the past."}
    require(min<=(now-id)/60_000){"Active time exceeds the time since the run started."}
    val ms=min*60_000+sec*1000
    require(ms>0){"Enter an active time greater than zero."}
    require(ms<=now-id){"Active time exceeds the time since the run started."}
    return Workout(id,ms,meters,"Finished",manual=true)
}

internal fun writeWorkoutCsv(writer:Writer,history:List<Workout>,zone:ZoneId){
    writer.write("run_id,start_time,status,source,distance_m,active_ms\r\n")
    val rows=history.filter{it.id>0 && it.status in setOf("Finished","Interrupted")}
        .distinctBy{it.id}.sortedBy{it.id}
    for(run in rows){
        val start=Instant.ofEpochMilli(run.id).atZone(zone).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        val source=if(run.manual)"manual" else "tracked"
        val meters=run.meters.takeIf{it.isFinite() && it>=0}?.toString().orEmpty()
        val time=run.ms.takeIf{it>=0}?.toString().orEmpty()
        writer.write("${run.id},$start,${run.status},$source,$meters,$time\r\n")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ActivityFiles(history:List<Workout>,store:Store,onSaved:(Long)->Unit){
    val scope=rememberCoroutineScope()
    val context=LocalContext.current
    val zone=ZoneId.systemDefault()
    var open by rememberSaveable{mutableStateOf(false)}
    var status by rememberSaveable{mutableStateOf("")}
    var exporting by remember{mutableStateOf(false)}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")){uri->
        if(uri!=null)scope.launch{
            exporting=true
            try{
                withContext(Dispatchers.IO){
                    val rows=store.history().first()
                    val output=context.contentResolver.openOutputStream(uri,"wt") ?: throw IOException()
                    output.bufferedWriter(Charsets.UTF_8).use{writeWorkoutCsv(it,rows,zone)}
                }
                status="Workout summary saved."
            }catch(_:IOException){status="Could not save the file. Choose another location."}
            catch(_:SecurityException){status="Stride could not write to that location."}
            catch(_:SQLiteException){status="Could not read saved workouts. Try again."}
            finally{exporting=false}
        }
    }
    OutlinedButton(onClick={status="";open=true}){Text("Add or export activities")}
    if(!open)return
    var manual by rememberSaveable{mutableStateOf(false)}
    ModalBottomSheet(onDismissRequest={open=false},sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start=20.dp,end=20.dp,bottom=20.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text(if(manual)"Add a manual run" else "Activity files",Modifier.semantics{heading()},
                style=MaterialTheme.typography.headlineSmall)
            if(manual){
                ManualRunEditor(store,zone){id->open=false;onSaved(id)}
                TextButton(onClick={manual=false;status=""}){Text("Back")}
            }else{
                StrideButton("Add a manual run",{manual=true;status=""},Modifier.fillMaxWidth())
                Text("Export dates, distance, active time, status, and recording source for saved workouts.")
                Button(onClick={status="";picker.launch("stride-workouts-${LocalDate.now(zone)}.csv")},
                    enabled=!exporting && history.any{it.status=="Finished" || it.status=="Interrupted"}){
                    Text(if(exporting)"Saving CSV…" else "Save workout CSV")
                }
                if(status.isNotEmpty())Text(status)
                TextButton(onClick={open=false}){Text("Close")}
            }
        }
    }
}

@Composable private fun ManualRunEditor(store:Store,zone:ZoneId,onSaved:(Long)->Unit){
    val scope=rememberCoroutineScope()
    val context=LocalContext.current
    val initial=remember{LocalDateTime.now(zone).minusHours(1)}
    var epochDay by rememberSaveable{mutableLongStateOf(initial.toLocalDate().toEpochDay())}
    var minute by rememberSaveable{mutableIntStateOf(initial.hour*60+initial.minute)}
    var occurrence by rememberSaveable(epochDay,minute){mutableIntStateOf(0)}
    var km by rememberSaveable{mutableStateOf("")}
    var minutes by rememberSaveable{mutableStateOf("")}
    var seconds by rememberSaveable{mutableStateOf("")}
    var message by rememberSaveable{mutableStateOf("")}
    var saving by remember{mutableStateOf(false)}
    val date=LocalDate.ofEpochDay(epochDay)
    val time=LocalTime.of(minute/60,minute%60)
    val start=date.atTime(time)
    val offsets=zone.rules.getValidOffsets(start)
    Text("Choose the start date and time. Stride records your distance and active time as a manual run.")
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
        OutlinedButton(onClick={
            DatePickerDialog(context,{_,year,month,day->epochDay=LocalDate.of(year,month+1,day).toEpochDay()},
                date.year,date.monthValue-1,date.dayOfMonth).apply{datePicker.maxDate=System.currentTimeMillis()}.show()
        },modifier=Modifier.weight(1f)){Text(date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)))}
        OutlinedButton(onClick={
            TimePickerDialog(context,{_,hour,min->minute=hour*60+min},time.hour,time.minute,
                android.text.format.DateFormat.is24HourFormat(context)).show()
        },modifier=Modifier.weight(1f)){Text(time.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)))}
    }
    if(offsets.size>1){
        Text("This start time occurs twice. Choose the offset.")
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            offsets.forEachIndexed{index,offset->FilterChip(selected=occurrence==index,onClick={occurrence=index},
                label={Text("UTC$offset")})}
        }
    }
    NumericField("Distance (km)",km,{km=it})
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
        NumericField("Active minutes",minutes,{minutes=it},whole=true,modifier=Modifier.weight(1f))
        NumericField("Seconds",seconds,{seconds=it},whole=true,modifier=Modifier.weight(1f))
    }
    StrideButton("Save manual run",{
        if(!saving){
            val row=try{manualWorkout(km,minutes,seconds,start,zone,occurrence,Instant.now())}
                catch(e:IllegalArgumentException){message=e.message.orEmpty();null}
            if(row!=null){
                saving=true
                scope.launch{
                    try{
                        if(store.insertCheckpoint(row)==-1L)message="A run already starts at this time. Check the start date and time."
                        else onSaved(row.id)
                    }catch(_:SQLiteException){message="Could not save this run. Try again."}
                    finally{saving=false}
                }
            }
        }
    },Modifier.fillMaxWidth(),enabled=!saving)
    if(message.isNotEmpty())Text(message,style=MaterialTheme.typography.bodyMedium)
}
