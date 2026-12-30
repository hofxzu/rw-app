/* Native Kotlin port of FlClashX navigation dock motion (GPL-3.0).
 * Original dock: https://github.com/concord-net/FlClash (GPL-3.0).
 * Port source: https://github.com/flclashx/FlClashX/blob/64d0ef0b758f6b466478cd9b38611c569b483133/lib/ui/navigation_dock.dart
 * Ported 2026-12-23: mathematical spring solution, slot geometry, press/drag/release, lift and jelly.
 * See assets/third_party/flclashx-notice.txt and flclashx-gpl-3.txt.
 */
package dev.rw.console

import androidx.compose.runtime.*
import kotlin.math.*

internal data class FlSpringSpec(val stiffness:Double,val ratio:Double) {
    val omega=sqrt(stiffness)
    val damping=2.0*ratio*omega
    companion object {
        fun duration(ms:Int,bounce:Double=0.0):FlSpringSpec {
            // Flutter SpringDescription.withDurationAndBounce, unit mass.
            val seconds=ms/1000.0
            return FlSpringSpec(4.0*PI*PI/(seconds*seconds),if(bounce>0)1-bounce else 1/(bounce+1))
        }
    }
}
internal val FlTravel=FlSpringSpec.duration(400,.15)
internal val FlLift=FlSpringSpec.duration(250)
internal val FlFollow=FlSpringSpec(1024.0,.9)
internal val FlPress=FlSpringSpec(311.0,.593)
internal val FlTrack=FlSpringSpec.duration(120)
internal val FlJelly=FlSpringSpec(100.0,.4)
internal val FlGlowIn=FlSpringSpec.duration(100)
internal val FlGlowOut=FlSpringSpec.duration(500)

/** Continuous critically/under-damped solution, evaluated at elapsed time, not Euler steps. */
internal class FlSpring(initial:Double,private val rest:Double=.001) {
    var value by mutableDoubleStateOf(initial); private set
    var target by mutableDoubleStateOf(initial); private set
    var velocity by mutableDoubleStateOf(0.0); private set
    var running by mutableStateOf(false); private set
    private var spec=FlTravel
    private var from=initial
    private var initialVelocity=0.0
    private var time=0.0
    val acceleration get()=if(running)spec.stiffness*(target-value)-spec.damping*velocity else 0.0
    fun aim(next:Double,spring:FlSpringSpec) {
        if(next==target && spring==spec && running)return
        from=value;initialVelocity=velocity;time=0.0;target=next;spec=spring
        running=abs(target-value)>rest || abs(velocity)>rest*spec.omega
        if(!running)snap()
    }
    fun jump(next:Double) {target=next;snap()}
    fun snap() {value=target;velocity=0.0;running=false}
    fun advance(seconds:Double) {
        if(!running || seconds<=0)return
        time+=seconds
        val a=from-target
        val omega=spec.omega
        val decay=spec.ratio*omega
        val expValue=exp(-decay*time)
        if(spec.ratio>=1.0) {
            // The upstream dock uses only critical or under-damped springs.
            val b=initialVelocity+omega*a
            val x=a+b*time
            value=target+expValue*x
            velocity=expValue*(b-omega*x)
        } else {
            val w=omega*sqrt(1-spec.ratio*spec.ratio)
            val b=(initialVelocity+decay*a)/w
            val c=cos(w*time);val s=sin(w*time)
            value=target+expValue*(a*c+b*s)
            velocity=expValue*((b*w-decay*a)*c+(-a*w-decay*b)*s)
        }
        if(abs(value-target)<rest && abs(velocity)<rest*omega)snap()
    }
}
internal fun flRubber(overshoot:Double,limit:Double):Double = if(limit<=0)0.0 else
    limit*(1-1/(abs(overshoot)*.55/limit+1))*sign(overshoot)

internal data class FlDockLayout(val pitch:Double,val lens:Double,val origin:Double,val count:Int) {
    fun position(x:Double):Double {
        val raw=(x-origin)/pitch-.5
        val last=(count-1).coerceAtLeast(0).toDouble()
        return when {raw<0->flRubber(raw,.35);raw>last->last+flRubber(raw-last,.35);else->raw}
    }
    fun index(position:Double)=position.roundToInt().coerceIn(0,(count-1).coerceAtLeast(0))
    fun center(position:Double)=origin+(position+.5)*pitch
    fun projected(position:Double,pressed:Int,velocity:Double)=
        (position+velocity/pitch*.10).roundToInt().coerceIn(pressed-1,pressed+1).coerceIn(0,(count-1).coerceAtLeast(0))
    companion object {
        fun of(width:Double,density:Double,count:Int):FlDockLayout {
            val pad=4*density;val span=(width-pad*2).coerceAtLeast(1.0)
            if(count<=1)return FlDockLayout((span-pad*2).coerceAtLeast(1.0),span,pad*2,count)
            val pitch=(span-pad*2)/count
            if(pitch+pad*2>=84*density)return FlDockLayout(pitch,pitch+pad*2,pad*2,count)
            val lens=min(84*density,span)
            val closed=((span-lens)/(count-1)).coerceAtLeast(1.0)
            return FlDockLayout(closed,lens,pad+(lens-closed)/2,count)
        }
    }
}

/** Slot units and the original press, follow, lift-release and jelly timing. */
internal class FlDockMotion(initial:Int) {
    val lens=FlSpring(initial.toDouble())
    val lift=FlSpring(0.0)
    val swell=FlSpring(0.0)
    val stretch=FlSpring(0.0)
    val jelly=FlSpring(0.0,.003)
    val glow=FlSpring(0.0)
    val spread=FlSpring(0.0)
    var pressing by mutableStateOf(false); private set
    private var dropping by mutableStateOf(false)
    private val springs=listOf(lens,lift,swell,stretch,jelly,glow,spread)
    val running get()=springs.any {it.running} || (dropping && !pressing)
    fun press(index:Int) {
        pressing=true;dropping=false
        lens.aim(index.toDouble(),FlTravel);lift.aim(1.0,FlLift)
        swell.aim(1.0,FlPress)
        spread.jump(0.0);glow.aim(1.0,FlGlowIn)
    }
    fun slide(position:Double,pull:Double) {
        lens.aim(position,FlFollow);stretch.aim(pull,FlTrack)
    }
    fun release(index:Int) {
        pressing=false;dropping=true
        lens.aim(index.toDouble(),FlTravel);glow.aim(0.0,FlGlowOut);spread.aim(1.0,FlGlowOut)
        stretch.aim(0.0,FlPress);swell.aim(0.0,FlPress);drop()
    }
    fun rest(index:Int) {if(!pressing && lens.target!=index.toDouble())lens.aim(index.toDouble(),FlTravel)}
    private fun drop() {
        if(dropping && !pressing && lift.value>=.975 && abs(lens.target-lens.value)<=.04) {
            dropping=false;lift.aim(0.0,FlLift)
        }
    }
    fun tick(seconds:Double) {
        lens.advance(seconds);lift.advance(seconds);swell.advance(seconds);stretch.advance(seconds)
        glow.advance(seconds);spread.advance(seconds);jelly.advance(seconds)
        val velocity=lens.velocity
        val braking=max(0.0,-lens.acceleration*sign(velocity))
        val deformation=.2*tanh(abs(velocity)/3)-.15*tanh(braking/25)
        if(deformation!=jelly.target)jelly.aim(deformation,FlJelly)
        drop()
    }
    fun snap() {
        springs.forEach {it.snap()};drop();if(!pressing) {lift.jump(0.0);dropping=false;jelly.jump(0.0)}
    }
}
