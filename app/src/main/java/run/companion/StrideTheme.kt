package run.companion

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.MaterialTheme as ClassicTheme
import androidx.compose.material.LocalContentColor as ClassicContentColor
import androidx.compose.material.Shapes as ClassicShapes
import androidx.compose.material.Typography as ClassicTypography
import androidx.compose.material.darkColors
import androidx.compose.material.lightColors
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object StrideColors {
    val Cream = Color(0xFFFFF8E9)
    val Ink = Color(0xFF192C3B)
    val Lime = Color(0xFFCEEF70)
    val Clay = Color(0xFFDD8159)
    val Teal = Color(0xFF62A9A1)
    val Sky = Color(0xFFAACBDF)
    val Night = Color(0xFF142430)
    val NightSurface = Color(0xFF203340)
}

private val day = lightColorScheme(
    primary = StrideColors.Ink, onPrimary = StrideColors.Cream,
    primaryContainer = StrideColors.Lime, onPrimaryContainer = StrideColors.Ink,
    secondary = Color(0xFF286C66), onSecondary = Color.White,
    secondaryContainer = Color(0xFFC5E7DF), onSecondaryContainer = Color(0xFF163F3D),
    tertiary = Color(0xFF984622), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFD9BD), onTertiaryContainer = Color(0xFF522911),
    background = StrideColors.Cream, onBackground = StrideColors.Ink,
    surface = Color(0xFFFFFBF3), onSurface = StrideColors.Ink,
    surfaceVariant = Color(0xFFEFE9DD), onSurfaceVariant = Color(0xFF4A595C),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFFFBF3),
    surfaceContainer = Color(0xFFF5EFDF), surfaceContainerHigh = Color(0xFFEEE6D6),
    surfaceContainerHighest = Color(0xFFE6DFCF), surfaceTint = StrideColors.Ink,
    outline = Color(0xFF68756E), outlineVariant = Color(0xFFCDC8B9),
    inverseSurface = StrideColors.NightSurface, inverseOnSurface = StrideColors.Cream,
    inversePrimary = StrideColors.Lime, error = Color(0xFF9F382C), onError = Color.White
)

private val night = darkColorScheme(
    primary = StrideColors.Lime, onPrimary = StrideColors.Ink,
    primaryContainer = StrideColors.Lime, onPrimaryContainer = StrideColors.Ink,
    secondary = Color(0xFF9DDED3), onSecondary = Color(0xFF133C37),
    secondaryContainer = Color(0xFF2F514D), onSecondaryContainer = Color(0xFFD6F3E7),
    tertiary = Color(0xFFFFBC96), onTertiary = Color(0xFF4B291B),
    tertiaryContainer = Color(0xFF634234), onTertiaryContainer = Color(0xFFFFDECA),
    background = StrideColors.Night, onBackground = StrideColors.Cream,
    surface = StrideColors.NightSurface, onSurface = StrideColors.Cream,
    surfaceVariant = Color(0xFF2F424A), onSurfaceVariant = Color(0xFFB7C5C3),
    surfaceContainerLowest = Color(0xFF11202A), surfaceContainerLow = Color(0xFF1B2D39),
    surfaceContainer = StrideColors.NightSurface, surfaceContainerHigh = Color(0xFF2A404C),
    surfaceContainerHighest = Color(0xFF374C55), surfaceTint = StrideColors.Lime,
    outline = Color(0xFF8B9D9F), outlineVariant = Color(0xFF435962),
    inverseSurface = StrideColors.Cream, inverseOnSurface = StrideColors.Ink,
    inversePrimary = StrideColors.Ink, error = Color(0xFFFFB3A7), onError = Color(0xFF561D17)
)

@OptIn(ExperimentalTextApi::class)
private val nunito = FontFamily(
    *listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold,
        FontWeight.ExtraBold, FontWeight.Black).map { weight ->
        Font(R.font.nunito, weight = weight,
            variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))
    }.toTypedArray()
)

private fun type(size:Int,line:Int,weight:FontWeight,spacing:Float=0f) =
    TextStyle(fontFamily=nunito,fontWeight=weight,fontSize=size.sp,lineHeight=line.sp,letterSpacing=spacing.sp)

private val type = Typography(
    displayLarge=type(52,56,FontWeight.Black,-1.6f), displayMedium=type(44,48,FontWeight.Black,-1.2f),
    displaySmall=type(36,40,FontWeight.Black,-1f),
    headlineLarge=type(32,37,FontWeight.Black,-0.7f), headlineMedium=type(28,33,FontWeight.ExtraBold,-0.5f),
    headlineSmall=type(24,30,FontWeight.ExtraBold,-0.35f),
    titleLarge=type(22,28,FontWeight.ExtraBold,-0.35f), titleMedium=type(18,24,FontWeight.ExtraBold,-0.15f),
    titleSmall=type(15,20,FontWeight.Bold),
    bodyLarge=type(17,25,FontWeight.Medium), bodyMedium=type(15,22,FontWeight.Medium),
    bodySmall=type(13,18,FontWeight.Medium),
    labelLarge=type(16,22,FontWeight.ExtraBold), labelMedium=type(13,18,FontWeight.Bold,0.1f),
    labelSmall=type(11,16,FontWeight.ExtraBold,0.2f)
)

private val classicType = ClassicTypography(defaultFontFamily=nunito,
    h1=type.displayLarge,h2=type.displayMedium,h3=type.displaySmall,h4=type.headlineLarge,
    h5=type.headlineSmall,h6=type.titleLarge,subtitle1=type.titleMedium,subtitle2=type.titleSmall,
    body1=type.bodyLarge,body2=type.bodyMedium,button=type.labelLarge,caption=type.bodySmall,overline=type.labelSmall)

@Composable
fun StrideTheme(darkTheme:Boolean=isSystemInDarkTheme(),content:@Composable ()->Unit) {
    val scheme=if(darkTheme) night else day
    val classic=if(darkTheme) darkColors() else lightColors()
    ClassicTheme(
        colors=classic.copy(primary=scheme.primary,primaryVariant=scheme.primaryContainer,
            onPrimary=scheme.onPrimary,secondary=scheme.secondary,onSecondary=scheme.onSecondary,
            background=scheme.background,onBackground=scheme.onBackground,surface=scheme.surface,
            onSurface=scheme.onSurface,error=scheme.error,onError=scheme.onError),
        typography=classicType,shapes=ClassicShapes(small=RoundedCornerShape(12.dp),
            medium=RoundedCornerShape(20.dp),large=RoundedCornerShape(28.dp))) {
        MaterialTheme(colorScheme=scheme,typography=type,shapes=Shapes(
            extraSmall=RoundedCornerShape(8.dp),small=RoundedCornerShape(12.dp),medium=RoundedCornerShape(18.dp),
            large=RoundedCornerShape(24.dp),extraLarge=RoundedCornerShape(32.dp))) {
            CompositionLocalProvider(LocalContentColor provides scheme.onBackground,
                ClassicContentColor provides scheme.onBackground,content=content)
        }
    }
}

@Composable
fun StrideButton(text:String,onClick:()->Unit,modifier:Modifier=Modifier,enabled:Boolean=true) {
    val shape=RoundedCornerShape(16.dp)
    val outline=if(enabled) StrideColors.Ink else MaterialTheme.colorScheme.outlineVariant
    val interaction=remember{MutableInteractionSource()}
    val pressed by interaction.collectIsPressedAsState()
    val down by animateDpAsState(if(pressed)3.dp else 0.dp,tween(65),label="button depth")
    val view=LocalView.current
    Button(onClick={view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);onClick()},
        enabled=enabled,shape=shape,interactionSource=interaction,
        modifier=modifier.padding(bottom=3.dp).offset(y=down).defaultMinSize(minHeight=52.dp).drawBehind {
            drawRoundRect(color=outline,topLeft=Offset(0f,(3.dp-down).toPx()),size=size,
                cornerRadius=CornerRadius(16.dp.toPx()))
        }.border(1.5.dp,outline,shape),
        colors=ButtonDefaults.buttonColors(containerColor=StrideColors.Lime,contentColor=StrideColors.Ink),
        contentPadding=PaddingValues(horizontal=22.dp,vertical=10.dp)) {
        Text(text,style=MaterialTheme.typography.labelLarge)
    }
}

@Composable
fun StridePanel(modifier:Modifier=Modifier,content:@Composable ColumnScope.()->Unit) {
    val shape=RoundedCornerShape(24.dp)
    Surface(modifier=modifier,shape=shape,color=MaterialTheme.colorScheme.surface,
        border=androidx.compose.foundation.BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant)) {
        Column(modifier=Modifier.padding(18.dp),content=content)
    }
}
