package run.companion

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private val ink=StrideColors.Ink
private val paper=Color(0xFFFFF3D9)
private val pool=Color(0xFF74BDB0)
private val rust=Color(0xFFE58252)
private val honey=Color(0xFFFFCB5A)
private val raceGreen=StrideColors.Lime
private val trackBlue=Color(0xFF73A8CB)
private val paths=ConcurrentHashMap<String,Path>()

// Original illustrations use a 240 × 162 design grid. Parsed paths are reused across animation frames.
private fun shape(data:String):Path=paths.getOrPut(data){PathParser().parsePathString(data).toPath()}

private fun DrawScope.fill(data:String,color:Color,edge:Float=0f){
    val path=shape(data)
    drawPath(path,color)
    if(edge>0f) drawPath(path,ink,style=Stroke(edge,cap=StrokeCap.Round,join=StrokeJoin.Round))
}

private fun DrawScope.line(data:String,color:Color=ink,width:Float=2.6f) {
    drawPath(shape(data),color,style=Stroke(width,cap=StrokeCap.Round,join=StrokeJoin.Round))
}

private fun DrawScope.oval(x:Float,y:Float,w:Float,h:Float,color:Color) =
    drawOval(color,topLeft=Offset(x,y),size=Size(w,h))

private data class Kit(val fur:Color,val shadow:Color,val jersey:Color,val shoe:Color)
private val riverKit=Kit(pool,Color(0xFF4E9289),raceGreen,Color(0xFFF6A374))
private val scoutKit=Kit(rust,Color(0xFFB85F43),Color(0xFF91C6DB),raceGreen)
private val researchKit=Kit(honey,Color(0xFFD79A38),Color(0xFF89B9CA),honey)

/** Decorative character art has a transparent background, so screens can supply their own scene. */
@Composable
fun CompanionArt(profile:String,modifier:Modifier=Modifier,animated:Boolean=true) {
    val kit=when(profile){"Scout"->scoutKit;RD_PROFILE->researchKit;else->riverKit}
    val phase=if(animated){
        val animation=rememberInfiniteTransition(label="companion stride")
        val stride by animation.animateFloat(0f,1f,
            infiniteRepeatable(tween(when(profile){"Scout"->980;RD_PROFILE->1260;else->1160},easing=LinearEasing)),
            label="footfall")
        stride
    }else 0.08f
    val description=when(profile){
        "Scout"->"Scout, a running fox with a green neckerchief"
        RD_PROFILE->"Stride R&D, a running duck wearing field goggles"
        "River"->"River, a running otter with a striped headband"
        else->"A running otter with a striped headband"
    }
    // Fit the drawing inside the measured slot. Forcing an outer aspect ratio can overflow
    // a short picker tile and clip the fox ears or the duck's crest.
    Canvas(modifier.defaultMinSize(minWidth=96.dp,minHeight=65.dp)
        .semantics{contentDescription=description}){
        val artScale=min(size.width/240f,size.height/162f)
        val x=(size.width-240f*artScale)/2f
        val y=(size.height-162f*artScale)/2f
        val angle=phase*2f*PI.toFloat()
        val stride=sin(angle)
        val rise=abs(cos(angle))
        withTransform({translate(x,y);scale(artScale,artScale,pivot=Offset.Zero)}) {
            // Ground and short drafting lines give miniature card renders a clear direction.
            oval(65f+rise*3,145f,111f-rise*7,5f,ink.copy(alpha=.15f))
            line("M30 76 L54 76 M42 84 L57 84 M31 105 L46 105",kit.shadow,.8f)
            translate(left=stride*.7f,top=-rise*2.5f){
                when(profile){
                    "Scout"->scoutTail(stride)
                    RD_PROFILE->duckTail(stride)
                    else->riverTail(stride)
                }
                farLeg(kit,stride)
                nearLeg(kit,stride)
                farArm(kit,stride)
                singlet(kit,profile)
                rotate(-stride*2,Offset(124f,68f)){
                    when(profile){
                        "Scout"->foxFace(stride)
                        RD_PROFILE->duckFace(stride)
                        else->otterFace(stride)
                    }
                }
                nearArm(kit,stride)
            }
        }
    }
}

private fun DrawScope.farLeg(kit:Kit,stride:Float){
    rotate(-11f*stride,Offset(112f,104f)){
        val leg="M113 104 C121 113 134 113 143 105 Q146 103 148 109 L157 130"
        line(leg,ink,13f)
        line(leg,kit.shadow,8f)
        fill("M151 123 L160 120 L164 130 L156 134 Z",paper,2.4f)
        line("M154 126 L161 123",kit.jersey,2.3f)
        fill("M155 131 Q158 129 162 127 L168 132 Q173 134 179 134 Q185 134 186 139 Q185 143 179 143 L159 141 Q154 140 154 137 Z",kit.shoe,3f)
        fill("M154 137 Q165 141 186 138 Q187 143 179 144 L159 142 Q154 142 154 137 Z",paper,2f)
        line("M166 133 L168 130 M170 134 L172 132",ink,1.6f)
    }
}

private fun DrawScope.nearLeg(kit:Kit,stride:Float){
    rotate(10f*stride,Offset(103f,105f)){
        val leg="M107 104 Q99 119 91 127 Q88 131 82 127 L64 115"
        line(leg,ink,14.5f)
        line(leg,kit.fur,9.5f)
        fill("M69 113 L75 117 L69 125 L61 119 Z",paper,2.2f)
        line("M69 116 L64 122",kit.jersey,2.3f)
        // Rear heel is lifted. The two-tone sole makes the silhouette read even at avatar size.
        fill("M66 116 Q68 120 65 123 L60 123 Q56 128 59 132 Q60 137 57 139 Q52 141 48 137 Q43 133 44 127 L50 111 Q51 108 55 109 Z",kit.shoe,3f)
        fill("M50 111 L53 112 Q48 126 49 131 Q50 136 57 137 Q59 141 54 141 Q47 140 44 134 Q42 131 44 125 Z",paper,2f)
        line("M57 118 L61 119 M55 122 L59 123",ink,1.7f)
    }
}

private fun DrawScope.farArm(kit:Kit,stride:Float){
    rotate(10f*stride,Offset(134f,77f)){
        val arm="M134 79 Q143 90 149 89 Q154 87 161 77"
        line(arm,ink,12f)
        line(arm,kit.shadow,7.4f)
        fill("M157 78 Q155 74 157 72 Q159 70 161 72 Q161 67 164 67 Q168 66 171 70 Q173 74 169 79 L163 82 Z",kit.fur,2.6f)
        line("M163 73 L165 71",ink,1.3f)
    }
}

private fun DrawScope.singlet(kit:Kit,profile:String){
    fill("M117 65 Q123 61 134 65 L140 78 Q137 91 126 104 L115 111 L93 104 Q98 94 101 86 Q102 76 108 71 Z",kit.jersey,3.4f)
    fill("M126 66 L130 64 Q135 67 137 72 L135 77 Q129 75 126 66 Z",paper,2f)
    // A broad inclined stripe repeats across the club singlets.
    fill("M100 86 Q115 85 136 75 L135 81 Q117 91 98 93 Z",paper)
    line("M101 87 Q119 85 135 77",ink,1.6f)
    fill("M94 100 Q108 106 128 98 L129 105 Q125 114 114 119 L107 113 L98 114 L89 109 Z",ink,2.5f)
    line("M94 106 L101 110 M118 112 L124 106",kit.shoe,2.2f)
    if(profile==RD_PROFILE){
        fill("M116 88 L127 84 L126 93 Q123 98 117 97 Z",paper,1.8f)
        line("M119 90 L123 89",ink,1.4f)
    }
}

private fun DrawScope.nearArm(kit:Kit,stride:Float){
    rotate(-12f*stride,Offset(114f,77f)){
        val bend="M113 77 Q108 84 99 86 Q96 87 94 83 L89 75"
        line(bend,ink,13f)
        line(bend,kit.fur,8.2f)
        fill("M86 78 Q82 76 81 72 Q80 68 83 67 Q83 63 87 64 L91 67 Q94 65 96 68 Q98 71 94 76 L91 80 Z",kit.fur,2.6f)
        line("M85 68 L88 70",ink,1.5f)
        fill("M92 76 L97 73 L99 79 L94 82 Z",kit.jersey,1.6f)
    }
}

private fun DrawScope.riverTail(stride:Float){
    rotate(-5f*stride,Offset(101f,97f)){
        fill("M105 96 C88 103 75 102 65 96 C54 89 48 87 45 90 C46 98 54 107 67 112 Q86 120 105 109 Z",pool,3f)
        line("M54 98 Q73 114 94 108",Color(0xFF4F968D),2.8f)
    }
}

private fun DrawScope.otterFace(stride:Float){
    // Long tied ends stream behind the otter's headband.
    rotate(-6f*stride,Offset(115f,46f)){
        fill("M117 45 Q104 40 92 44 L97 48 L89 51 Q105 53 118 49 Z",rust,2.4f)
    }
    oval(148f,17f,17f,17f,ink)
    oval(150f,19f,13f,13f,pool)
    fill("M114 39 C116 27 126 21 140 21 C156 19 167 29 170 41 Q171 47 176 50 Q182 54 178 61 Q171 72 151 74 Q129 77 118 66 Q108 58 114 39 Z",pool,3.3f)
    fill("M114 38 Q136 27 165 30 L168 36 Q142 33 113 46 Z",rust,2.3f)
    line("M123 38 Q144 31 160 33",paper,1.7f)
    oval(111f,32f,19f,18f,ink)
    oval(113f,34f,15f,13.5f,pool)
    line("M117 40 Q120 36 123 40",Color(0xFF44877F),2.4f)
    fill("M135 56 Q138 48 148 49 Q153 43 163 45 Q173 44 180 53 Q183 61 172 67 Q158 76 145 70 Q134 67 135 56 Z",Color(0xFFFFDEA9))
    oval(144f,43f,5.4f,7.2f,ink)
    oval(162.5f,39.5f,4.7f,6.5f,ink)
    line("M142 39 Q146 36 150 38 M160 36 L165 34",ink,2.3f)
    fill("M162 48 Q168 44 173 47 Q175 50 170 54 Q166 55 162 50 Z",ink)
    line("M168 54 Q167 61 159 61 Q155 61 153 59",ink,2.15f)
    line("M147 54 L135 51 M146 58 L133 58 M148 62 L139 65",ink,1.25f)
    oval(153f,53f,1.8f,1.8f,ink); oval(151f,56f,1.6f,1.6f,ink)
}

private fun DrawScope.scoutTail(stride:Float){
    rotate(-8f*stride,Offset(104f,100f)){
        fill("M106 94 Q88 97 76 84 Q66 72 46 74 L50 79 L35 82 Q41 93 53 101 L48 101 Q62 113 77 113 Q94 113 106 106 Z",rust,3.2f)
        fill("M46 75 L54 80 L48 85 L62 87 L58 92 L69 93 Q62 98 57 103 Q45 95 36 82 L51 79 Z",paper,1.7f)
        line("M71 103 Q85 109 97 103",Color(0xFFB75F3E),2.4f)
    }
}

private fun DrawScope.foxFace(stride:Float){
    fill("M117 49 L114 14 Q114 10 118 13 L136 26 Q146 21 151 24 L163 9 Q166 7 167 12 L168 36 Q174 43 175 49 L187 53 Q191 56 185 61 L169 70 Q157 77 142 73 L124 68 L117 60 L111 60 Z",rust,3.2f)
    fill("M119 20 L128 27 L120 33 Z",Color(0xFF814C46))
    fill("M156 26 L163 16 L163 31 Z",Color(0xFF814C46))
    fill("M115 50 Q125 50 135 56 Q142 61 147 58 Q154 52 166 50 Q177 49 186 54 Q189 58 181 63 L165 71 Q150 77 137 70 L125 65 L129 64 Q120 59 115 50 Z",paper)
    fill("M174 51 Q181 48 186 52 Q188 56 182 59 Q177 58 174 53 Z",ink)
    line("M154 61 Q161 66 169 58",ink,2.2f)
    line("M133 39 Q139 35 144 38 M156 34 L161 32",ink,2.5f)
    oval(138f,41f,5.2f,7.3f,ink); oval(158f,38.5f,4.4f,6.4f,ink)
    line("M124 47 L130 48 M127 52 L132 52",Color(0xFFAD593C),1.9f)
    rotate(-4f*stride,Offset(125f,67f)){
        fill("M125 63 Q138 72 153 70 L145 77 L137 75 L131 82 L126 71 Q116 73 102 69 L108 67 L102 63 Q115 61 125 65 Z",raceGreen,2.3f)
        line("M129 69 Q135 73 141 73",ink,1.3f)
    }
}

private fun DrawScope.duckTail(stride:Float){
    rotate(-9f*stride,Offset(102f,98f)){
        fill("M108 97 Q93 98 80 85 Q77 83 75 85 Q72 91 77 96 L69 93 Q66 94 69 100 Q78 112 95 110 L106 105 Z",honey,3f)
        line("M78 99 Q82 104 90 105",Color(0xFFCF923F),2f)
    }
}

private fun DrawScope.duckFace(stride:Float){
    fill("M116 49 Q112 32 129 23 Q125 20 123 15 Q132 15 137 19 Q137 13 135 9 Q145 10 150 18 Q153 14 156 13 Q159 18 157 23 Q173 29 175 46 Q177 60 165 68 Q147 79 128 71 Q114 66 114 56 Z",honey,3.2f)
    fill("M115 45 Q123 37 136 36 L139 44 Q125 46 115 52 Z",Color(0xFF487F87),2.2f)
    line("M118 46 L126 43",paper,1.5f)
    // The lenses overlap on the far side of the bill. Reflections remain visible at card size.
    oval(151f,29f,21f,22f,ink);oval(154f,32f,15f,16f,Color(0xFFCDE9D8))
    oval(130f,32f,27f,26f,ink);oval(133f,35f,21f,20f,Color(0xFFD8F1E4))
    oval(145.5f,40f,4.8f,7.1f,ink);oval(162.7f,36.8f,4f,6f,ink)
    line("M136 42 L140 37 M156 37 L158 34",Color.White,2f)
    fill("M158 49 Q168 47 175 48 Q181 47 186 43 Q190 42 190 47 Q190 53 181 58 Q170 64 160 58 Q156 55 158 49 Z",rust,2.7f)
    line("M161 54 Q175 57 186 49",ink,1.8f)
    oval(171f,49.5f,2.4f,1.4f,ink)
    fill("M121 61 Q130 66 140 65 Q137 71 129 71 Q124 70 121 67 Z",Color(0xFFFFE09A))
    line("M119 55 Q121 59 125 59",Color(0xFFD79A38),2f)
    rotate(-3f*stride,Offset(125f,70f)){
        fill("M119 67 L128 71 L131 77 L122 73 L113 80 L117 73 L109 71 Z",rust,1.9f)
    }
}
