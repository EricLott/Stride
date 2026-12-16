package run.companion

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CompanionPicker(profile:String,onSelect:(String)->Unit,persona:Persona) {
    var pendingConsent by rememberSaveable { mutableStateOf(false) }
    val haptics=LocalHapticFeedback.current
    val colors=MaterialTheme.colorScheme
    val companions=listOf("River" to "Steady guide","Scout" to "Upbeat coach",RD_PROFILE to "Quiet tester")
    val featureColor=when(profile) {"Scout"->colors.tertiaryContainer; RD_PROFILE->colors.primaryContainer; else->colors.secondaryContainer}
    val featureInk=when(profile) {"Scout"->colors.onTertiaryContainer; RD_PROFILE->colors.onPrimaryContainer; else->colors.onSecondaryContainer}
    val featureDescription=when(profile) {
        "Scout" -> "An upbeat fox for trail days."
        RD_PROFILE -> "A quiet field partner for test runs."
        "River" -> "An otter for everyday runs."
        else -> persona.style.label+" · Your companion"
    }
    Surface(shape=RoundedCornerShape(24.dp),color=featureColor,modifier=Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth()) {
            RosterBackdrop(profile,featureInk,Modifier.matchParentSize())
            Row(Modifier.fillMaxWidth().padding(start=18.dp,end=4.dp,top=6.dp,bottom=6.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text(persona.name,color=featureInk,style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Black)
                    Text(featureDescription,color=featureInk,style=MaterialTheme.typography.bodyMedium)
                }
                CompanionArt(persona.name,Modifier.weight(1.12f).height(119.dp))
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val minimum=104.dp*LocalDensity.current.fontScale.coerceAtLeast(1f)
        val tileWidth=((maxWidth-16.dp)/3).coerceAtLeast(minimum)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
            horizontalArrangement=Arrangement.spacedBy(8.dp)
        ) {
            for((name,description) in companions) {
                val chosen=name==profile
                val shape=RoundedCornerShape(22.dp)
                val landscape=when(name) {
                    "River" -> colors.secondaryContainer
                    "Scout" -> colors.tertiaryContainer
                    else -> colors.primaryContainer
                }
                Surface(
                    modifier=Modifier.width(tileWidth).clip(shape).selectable(
                        selected=chosen, role=Role.RadioButton, onClick={
                            if(!chosen) {
                                if(name==RD_PROFILE) pendingConsent=true else {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onSelect(name)
                                }
                            }
                        }
                    ),
                    shape=shape,color=colors.surfaceContainerLow,
                    border=BorderStroke(if(chosen) 2.dp else 1.dp,if(chosen) colors.primary else colors.outlineVariant)
                ) {
                    Column(horizontalAlignment=Alignment.CenterHorizontally) {
                        Box(Modifier.fillMaxWidth().background(landscape),contentAlignment=Alignment.Center) {
                            CompanionArt(name,Modifier.fillMaxWidth().height(62.dp).padding(vertical=4.dp),animated=false)
                        }
                        Column(Modifier.fillMaxWidth().padding(horizontal=4.dp,vertical=10.dp),
                            horizontalAlignment=Alignment.CenterHorizontally) {
                            Text(if(chosen)"✓ $name" else name,style=MaterialTheme.typography.titleSmall,
                                fontWeight=FontWeight.Bold,textAlign=TextAlign.Center)
                            Text(description,style=MaterialTheme.typography.labelSmall,color=colors.onSurfaceVariant,
                                textAlign=TextAlign.Center)
                        }
                    }
                }
            }
        }
    }
    if(profile==RD_PROFILE) {
        Text("Say “mark that” to bookmark the exchange for review.",
            style=MaterialTheme.typography.bodyMedium,color=colors.onSurfaceVariant)
    }
    if(pendingConsent) {
        ModalBottomSheet(
            onDismissRequest={pendingConsent=false},
            sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),
            shape=RoundedCornerShape(topStart=32.dp,topEnd=32.dp),
            containerColor=colors.surface
        ) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start=24.dp,end=24.dp,bottom=16.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text("Use Stride R&D?",style=MaterialTheme.typography.headlineSmall)
                Text("With voice on, OpenAI transcribes your speech. Stride saves the text and bookmarks on this phone. Desktop sync sends a copy to your paired PC when enabled in Audio settings. You can review the text in History.",
                    style=MaterialTheme.typography.bodyLarge)
                StrideButton("Use Stride R&D",{
                    pendingConsent=false
                    onSelect(RD_PROFILE)
                },Modifier.fillMaxWidth())
                TextButton(onClick={pendingConsent=false},modifier=Modifier.align(Alignment.CenterHorizontally)){Text("Cancel")}
            }
        }
    }
}

@Composable
private fun RosterBackdrop(profile:String,ink:Color,modifier:Modifier) {
    Canvas(modifier) {
        val w=size.width
        val h=size.height
        val stroke=ink.copy(alpha=.15f)
        when(profile) {
            "Scout" -> {
                for(i in 0..2) {
                    val base=w*(.44f+i*.21f)
                    val ridge=Path().apply {
                        moveTo(base,h); lineTo(base+w*.21f,h*(.42f-i*.06f)); lineTo(base+w*.47f,h)
                    }
                    drawPath(ridge,stroke,style=Stroke(1.3.dp.toPx()))
                }
            }
            RD_PROFILE -> {
                for(col in 0..6) for(row in 0..4) {
                    drawCircle(stroke,1.6.dp.toPx(),Offset(w*(.53f+col*.075f),h*(.1f+row*.2f)))
                }
            }
            else -> {
                for(i in 0..2) {
                    val y=h*(.73f+i*.13f)
                    val wave=Path().apply {
                        moveTo(w*.37f,y+h*.22f)
                        cubicTo(w*.62f,y-h*.5f,w*.79f,y+h*.25f,w*1.1f,y-h*.14f)
                    }
                    drawPath(wave,stroke,style=Stroke(1.6.dp.toPx()))
                }
            }
        }
    }
}
