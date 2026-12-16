package run.companion

import android.database.sqlite.SQLiteException
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.launch

private const val GOAL_OWNER="training:personal-goals"
internal data class PersonalTargets(val km:Double?=null,val minutes:Double?=null,val frequency:Int?=null)
private fun Double?.inputNumber()=this?.let{BigDecimal.valueOf(it).stripTrailingZeros().toPlainString()}.orEmpty()
private val decimalInput=Regex("""(?:\d+(?:[.,]\d*)?|[.,]\d+)""")

internal fun positiveDecimal(input:String,field:String):Double{
    val text=input.trim()
    val value=text.replace(',','.').toDoubleOrNull()
    require(text.length<=20 && decimalInput.matches(text) && value!=null && value.isFinite() && value>0){
        "Enter a positive number for $field."
    }
    return value
}

internal fun goalTargets(km:String,minutes:String,runs:String):PersonalTargets{
    val frequency=if(runs.isBlank())null else {
        runs.trim().toIntOrNull()?.takeIf{it>0}
            ?: throw IllegalArgumentException("Enter a positive whole number of runs.")
    }
    return PersonalTargets(km.takeIf{it.isNotBlank()}?.let{positiveDecimal(it,"distance")},
        minutes.takeIf{it.isNotBlank()}?.let{positiveDecimal(it,"active minutes")},frequency)
}

internal suspend fun Store.saveGoals(period:LogPeriod,km:String,minutes:String,runs:String){
    val goal=goalTargets(km,minutes,runs)
    if(goal==PersonalTargets())clear(GOAL_OWNER,period.name)
    else save(Setting(GOAL_OWNER,period.name,listOf(goal.km.inputNumber(),goal.minutes.inputNumber(),
        goal.frequency?.toString().orEmpty()).joinToString("|")))
}

internal fun List<Setting>.goals(period:LogPeriod):PersonalTargets{
    val values=setting(GOAL_OWNER,period.name).split('|')
    return if(values.size==3)runCatching{goalTargets(values[0],values[1],values[2])}.getOrDefault(PersonalTargets())
        else PersonalTargets()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun PersonalGoals(history:List<Workout>,store:Store){
    var open by rememberSaveable{mutableStateOf(false)}
    OutlinedButton(onClick={open=true}){Text("Personal goals")}
    if(!open)return
    val settings by remember(store){store.settings()}.collectAsState(initial=null)
    var period by rememberSaveable{mutableStateOf(LogPeriod.Week)}
    val scope=rememberCoroutineScope()
    val zone=ZoneId.systemDefault()
    val now=remember(history,period){Instant.now()}
    val log=remember(history,period,now,zone){trainingLogPeriod(history,period,now.atZone(zone).toLocalDate(),now,zone)}
    val date=DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    ModalBottomSheet(onDismissRequest={open=false},sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start=20.dp,end=20.dp,bottom=20.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text("Personal goals",Modifier.semantics{heading()},style=MaterialTheme.typography.headlineSmall)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                for(option in LogPeriod.values())FilterChip(selected=option==period,onClick={period=option},label={Text(option.label)})
            }
            Text("${log.start.format(date)} – ${log.next.minusDays(1).format(date)}",style=MaterialTheme.typography.titleMedium)
            settings?.let{rows->
                val saved=rows.goals(period)
                key(period){
                    var editing by rememberSaveable{mutableStateOf(false)}
                    var status by rememberSaveable{mutableStateOf("")}
                    var saving by remember{mutableStateOf(false)}
                    var km by rememberSaveable{mutableStateOf("")}
                    var minutes by rememberSaveable{mutableStateOf("")}
                    var frequency by rememberSaveable{mutableStateOf("")}
                    if(editing){
                        Text("Set a target for each ${period.label.lowercase()}. Leave a field empty to remove its target.")
                        NumericField("Distance (km)",km,{km=it})
                        NumericField("Active minutes",minutes,{minutes=it})
                        NumericField("Number of runs",frequency,{frequency=it},whole=true)
                        StrideButton("Save targets",{
                            if(!saving){
                                saving=true
                                val selected=period
                                scope.launch{
                                    try{store.saveGoals(selected,km,minutes,frequency);editing=false;status="Targets saved."}
                                    catch(e:IllegalArgumentException){status=e.message.orEmpty()}
                                    catch(_:SQLiteException){status="Could not save targets. Try again."}
                                    finally{saving=false}
                                }
                            }
                        },Modifier.fillMaxWidth(),enabled=!saving)
                        TextButton(onClick={editing=false;status=""},enabled=!saving){Text("Cancel")}
                    }else{
                        GoalMeter("Distance","km",log.totalMeters/1000,saved.km)
                        GoalMeter("Active time","min",log.activeMs/60000.0,saved.minutes)
                        GoalMeter("Frequency","runs",log.runs.size.toDouble(),saved.frequency?.toDouble())
                        StrideButton(if(saved==PersonalTargets())"Set targets" else "Edit targets",{
                            km=saved.km.inputNumber();minutes=saved.minutes.inputNumber()
                            frequency=saved.frequency?.toString().orEmpty();status="";editing=true
                        },Modifier.fillMaxWidth())
                    }
                    if(status.isNotEmpty())Text(status,style=MaterialTheme.typography.bodySmall)
                }
            }
            TextButton(onClick={open=false}){Text("Close")}
        }
    }
}

@Composable private fun GoalMeter(label:String,unit:String,value:Double,target:Double?){
    val shown=if(unit=="runs")value.toInt().toString() else "%.1f".format(value)
    val result=if(target==null)"$shown $unit" else "$shown / ${target.inputNumber()} $unit"
    Text("$label · $result",style=MaterialTheme.typography.bodyLarge)
    if(target!=null)LinearProgressIndicator(progress={ (value/target).coerceIn(0.0,1.0).toFloat() },
        modifier=Modifier.fillMaxWidth())
}

@Composable internal fun NumericField(label:String,value:String,onChange:(String)->Unit,whole:Boolean=false,modifier:Modifier=Modifier){
    OutlinedTextField(value=value,onValueChange=onChange,label={Text(label)},singleLine=true,
        modifier=modifier.fillMaxWidth(),keyboardOptions=KeyboardOptions(keyboardType=if(whole)KeyboardType.Number else KeyboardType.Decimal))
}
