package run.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.launch

internal data class RunPlan(val start:LocalDate, val weeks:Int, val days:Int, val minutes:Int){
    init{require(weeks in 1..52 && days in 1..127 && minutes in 1..600)}
    fun dates():List<LocalDate> = (0 until weeks*7).map{start.plusDays(it.toLong())}
        .filter{days and (1 shl (it.dayOfWeek.value-1)) != 0}
    fun encode()="$start/$weeks/$days/$minutes"
    companion object{
        fun parse(input:String):RunPlan?=runCatching{
            val fields=input.split('/')
            require(fields.size==4)
            RunPlan(LocalDate.parse(fields[0]),fields[1].toInt(),fields[2].toInt(),fields[3].toInt())
        }.getOrNull()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun PlanCalendar(history:List<Workout>,rows:List<Setting>,store:Store){
    val owner="training"
    val key="runCalendar"
    val plan=remember(rows){RunPlan.parse(rows.setting(owner,key))}
    val zone=ZoneId.systemDefault()
    val today=LocalDate.now(zone)
    var open by rememberSaveable{mutableStateOf(false)}
    OutlinedButton(onClick={open=true}){Text("Training calendar")}
    if(!open)return
    val scope=rememberCoroutineScope()
    var editing by rememberSaveable{mutableStateOf(plan==null)}
    var days by rememberSaveable{mutableIntStateOf(plan?.days ?: 0)}
    var weeks by rememberSaveable{mutableStateOf((plan?.weeks ?: 4).toString())}
    var minutes by rememberSaveable{mutableStateOf((plan?.minutes ?: 20).toString())}
    var message by rememberSaveable{mutableStateOf("")}
    val activeByDate=remember(history,zone){history.filter{it.status=="Finished"}.groupBy{
        Instant.ofEpochMilli(it.id).atZone(zone).toLocalDate()
    }.mapValues{(_,runs)->runs.sumOf{it.ms.coerceAtLeast(0)}}}
    ModalBottomSheet(onDismissRequest={open=false},sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start=20.dp,end=20.dp,bottom=20.dp),
            verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Training calendar",style=MaterialTheme.typography.headlineSmall)
            if(editing || plan==null){
                Text("Choose your run days. Each planned run has an active-time goal.")
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                    for(day in DayOfWeek.values()){
                        val bit=1 shl (day.value-1)
                        FilterChip(selected=days and bit != 0,onClick={days=days xor bit},label={Text(day.getDisplayName(TextStyle.SHORT,Locale.getDefault()))})
                    }
                }
                OutlinedTextField(weeks,{weeks=it},label={Text("Weeks (1–52)")},singleLine=true)
                OutlinedTextField(minutes,{minutes=it},label={Text("Minutes per run (1–600)")},singleLine=true)
                Text("Starts ${plan?.start ?: today}",style=MaterialTheme.typography.bodySmall)
                StrideButton("Save schedule",{
                    val draft=runCatching{RunPlan(plan?.start ?: today,weeks.toInt(),days,minutes.toInt())}.getOrNull()
                    if(draft==null){message="Select at least one day and enter valid weeks and minutes."}
                    else scope.launch{
                        try{store.save(Setting(owner,key,draft.encode()));editing=false;message=""}
                        catch(e:android.database.SQLException){message="Could not save the schedule. Try again."}
                    }
                })
            }else{
                val dates=plan.dates()
                val count=dates.count{(activeByDate[it] ?: 0)>=plan.minutes*60_000L}
                Text("$count of ${dates.size} planned days completed · ${plan.minutes} active min per day")
                val upcoming=dates.filter{it>=today}.take(5)
                if(upcoming.isEmpty())Text("Schedule finished")
                upcoming.forEach{day->
                    val actual=(activeByDate[day] ?: 0)/60_000
                    Text("$day · "+if(actual>=plan.minutes)"Complete" else "$actual of ${plan.minutes} min")
                }
                TextButton(onClick={editing=true}){Text("Edit schedule")}
                TextButton(onClick={scope.launch{
                    try{store.clear(owner,key);open=false}
                    catch(e:android.database.SQLException){message="Could not clear the schedule. Try again."}
                }}){Text("Clear schedule")}
            }
            if(message.isNotBlank())Text(message,color=MaterialTheme.colorScheme.error)
            TextButton(onClick={open=false}){Text("Close calendar")}
        }
    }
}
