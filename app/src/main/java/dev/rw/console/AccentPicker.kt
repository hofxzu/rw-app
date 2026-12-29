package dev.rw.console

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.*

private val hexPattern=Regex("#?[0-9a-fA-F]{6}")
internal fun parseAccentHex(text:String)=text.takeIf(hexPattern::matches)?.removePrefix("#")?.toInt(16)
internal fun accentHex(rgb:Int)=String.format(Locale.ROOT,"#%06X",rgb)

internal data class AccentHsv(val hue:Float,val saturation:Float,val value:Float) {
    fun rgb()=Color.hsv(hue%360f,saturation,value).toArgb() and 0xffffff

    fun at(x:Float,y:Float):AccentHsv {
        val distance=hypot(x,y)
        val angle=if(distance<.001f)hue else (Math.toDegrees(atan2(y,x).toDouble()).toFloat()+360f)%360f
        return copy(hue=angle,saturation=distance.coerceAtMost(1f))
    }
}

internal fun accentHsv(rgb:Int):AccentHsv {
    val r=(rgb shr 16 and 255)/255f
    val g=(rgb shr 8 and 255)/255f
    val b=(rgb and 255)/255f
    val high=maxOf(r,g,b)
    val delta=high-minOf(r,g,b)
    if(delta==0f)return AccentHsv(0f,0f,high)
    val sector=when(high) {
        r -> (g-b)/delta
        g -> (b-r)/delta+2f
        else -> (r-g)/delta+4f
    }
    return AccentHsv((sector*60f+360f)%360f,delta/high,high)
}

@Composable private fun ColorSample(rgb:Int) {
    Box(Modifier.size(32.dp).background(Color(rgb or 0xff000000.toInt()),CircleShape)
        .border(1.dp,palette.outline,CircleShape))
}

@Composable internal fun AccentSetting(saved:Int?,apply:(Int?)->Unit) {
    var open by remember { mutableStateOf(false) }
    val dark=Dark.current
    val original=appearanceScheme(Appearance.SYSTEM,dark).primary.toArgb() and 0xffffff
    val title=tr("Цвет акцента","Accent color")
    Row(Modifier.fillMaxWidth().heightIn(min=52.dp).testTag("accent-open")
        .clickable(role=Role.Button,onClick={open=true}).padding(horizontal=8.dp,vertical=4.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        ColorSample(saved ?: original)
        Column(Modifier.weight(1f)) {
            Text(title,style=MaterialTheme.typography.bodyMedium)
            Small(saved?.let(::accentHex) ?: tr("По умолчанию","Default"))
        }
        MenuChevron(open)
    }
    if(open)AccentDialog(title,saved,original,{open=false}) {rgb->
        open=false
        apply(rgb)
    }
}

@Composable private fun AccentDialog(title:String,saved:Int?,original:Int,close:()->Unit,apply:(Int?)->Unit) {
    // The draft lives only in the open dialog. Reset is also reversible until Apply.
    var draft by remember { mutableStateOf(saved) }
    var hsv by remember { mutableStateOf(accentHsv(saved ?: original)) }
    var hex by remember { mutableStateOf(accentHex(saved ?: original)) }
    fun change(color:AccentHsv) {
        hsv=color
        val rgb=color.rgb()
        draft=rgb
        hex=accentHex(rgb)
    }
    val valid=parseAccentHex(hex)!=null
    val rgb=draft ?: original
    val dark=Dark.current
    val sample=remember(draft,dark) {
        val base=appearanceScheme(Appearance.SYSTEM,dark)
        draft?.let { AccentPalette(it,dark).scheme(base) } ?: base
    }
    AlertDialog(onDismissRequest=close,title={Text(title)},text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                ColorSample(rgb)
                Column(Modifier.weight(1f)) {
                    Small("RGB  "+listOf(rgb shr 16,rgb shr 8 and 255,rgb and 255).joinToString(", "))
                    Text(if(draft==null)tr("Исходный цвет","Original color") else tr("С учётом контраста","Contrast adjusted"),
                        style=MaterialTheme.typography.labelSmall)
                }
                Text("Aa",Modifier.background(sample.primary,radius).padding(9.dp),color=sample.onPrimary,
                    style=MaterialTheme.typography.titleSmall)
            }
            AccentWheel(hsv,Modifier.align(Alignment.CenterHorizontally),::change)
            AccentSlider(tr("Тон","Hue"),"hue",hsv.hue,360f,"°") {change(hsv.copy(hue=it))}
            AccentSlider(tr("Насыщенность","Saturation"),"saturation",hsv.saturation*100f,100f,"%") {
                change(hsv.copy(saturation=it/100f))
            }
            AccentSlider(tr("Яркость","Brightness"),"brightness",hsv.value*100f,100f,"%") {
                change(hsv.copy(value=it/100f))
            }
            OutlinedTextField(hex,{text->
                hex=text
                parseAccentHex(text)?.let { draft=it;hsv=accentHsv(it) }
            },Modifier.fillMaxWidth().testTag("accent-hex"),label={Text("HEX · #RRGGBB")},
                singleLine=true,isError=!valid,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Ascii,imeAction=ImeAction.Done))
            if(!valid)Small(tr("Введите 6 цифр HEX","Enter 6 hex digits"),color=palette.error)
            TextButton(onClick={
                draft=null
                hsv=accentHsv(original)
                hex=accentHex(original)
            },modifier=Modifier.testTag("accent-default")) { Text(tr("По умолчанию","Default")) }
        }
    },dismissButton={
        TextButton(close,Modifier.testTag("accent-cancel")) { Text(tr("Отмена","Cancel")) }
    },confirmButton={
        TextButton({apply(draft)},Modifier.testTag("accent-apply"),enabled=valid) { Text(tr("Применить","Apply")) }
    })
}

@Composable private fun AccentSlider(label:String,tag:String,value:Float,limit:Float,unit:String,change:(Float)->Unit) {
    val reading=value.roundToInt().toString()+unit
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(.42f).clearAndSetSemantics {}) {
            Text(label,style=MaterialTheme.typography.labelSmall)
            Small(reading)
        }
        Slider(value,change,Modifier.weight(.58f).testTag("accent-"+tag)
            .semantics {contentDescription=label;stateDescription=reading},valueRange=0f..limit)
    }
}

@Composable private fun AccentWheel(color:AccentHsv,modifier:Modifier,change:(AccentHsv)->Unit) {
    val current by rememberUpdatedState(color)
    val update by rememberUpdatedState(change)
    // Sliders expose the same values to keyboard and screen-reader users.
    Canvas(modifier.size(174.dp).padding(7.dp).testTag("accent-wheel").pointerInput(Unit) {
        awaitEachGesture {
            val down=awaitFirstDown()
            val radius=minOf(size.width,size.height)/2f
            fun pick(position:Offset) {
                update(current.at((position.x-size.width/2f)/radius,(position.y-size.height/2f)/radius))
            }
            down.consume()
            pick(down.position)
            while(true) {
                val pointer=awaitPointerEvent().changes.firstOrNull { it.id==down.id } ?: break
                if(!pointer.pressed)break
                pointer.consume()
                pick(pointer.position)
            }
        }
    }) {
        val r=size.minDimension/2f
        // Hue arcs instead of a sweep gradient: the latter leaves a bright horizontal seam at 0 degrees.
        val wheel=Offset(center.x-r,center.y-r) to Size(r*2,r*2)
        for(step in 0 until 120) {
            drawArc(Color.hsv(step*3f+1.5f,1f,1f),step*3f,3.4f,true,wheel.first,wheel.second)
        }
        drawCircle(Brush.radialGradient(listOf(Color.White,Color.White.copy(alpha=0f)),radius=r),r)
        drawCircle(Color.Black.copy(alpha=1f-color.value),r)
        val a=Math.toRadians(color.hue.toDouble())
        val pos=center+Offset(cos(a).toFloat(),sin(a).toFloat())*(r*color.saturation)
        drawCircle(Color.Black,5.dp.toPx(),pos,style=Stroke(3.dp.toPx()))
        drawCircle(Color.White,5.dp.toPx(),pos,style=Stroke(1.7.dp.toPx()))
    }
}
