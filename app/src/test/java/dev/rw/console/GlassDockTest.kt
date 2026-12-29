package dev.rw.console

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI

class GlassDockTest {
    @Test fun exactTravelSpecAndSlotGeometry() {
        assertEquals(4*PI*PI/(.4*.4),FlTravel.stiffness,1e-8)
        assertEquals(.85,FlTravel.ratio,1e-9)
        val layout=FlDockLayout.of(341.0,1.0,4)
        assertEquals(81.25,layout.pitch,1e-8)
        assertEquals(89.25,layout.lens,1e-8)
        assertEquals(48.625,layout.center(0.0),1e-8)
        assertEquals(292.375,layout.center(3.0),1e-8)
        assertEquals(0,layout.index(layout.position(-30.0)))
        assertEquals(3,layout.index(layout.position(500.0)))
        assertEquals(2,layout.projected(1.0,1,10000.0))
        assertEquals(1,layout.projected(2.0,2,-10000.0))
    }
    @Test fun elapsedTimeIsIndependentOfFrameDrop() {
        val a=FlSpring(0.0); val b=FlSpring(0.0)
        a.aim(3.0,FlTravel); b.aim(3.0,FlTravel)
        a.advance(.128);repeat(8){b.advance(.016)}
        assertEquals(a.value,b.value,1e-9)
        assertEquals(a.velocity,b.velocity,1e-9)
    }
    @Test fun retargetPreservesPositionAndVelocity() {
        val spring=FlSpring(0.0)
        spring.aim(3.0,FlTravel);spring.advance(.064)
        val x=spring.value;val v=spring.velocity
        assertTrue(x>0 && v>0)
        spring.aim(1.0,FlTravel)
        assertEquals(x,spring.value,0.0);assertEquals(v,spring.velocity,0.0)
        repeat(150){spring.advance(.016)}
        assertEquals(1.0,spring.value,.001);assertFalse(spring.running)
    }
    @Test fun briefTapLiftsBeforeDroppingAndSettlesAtDestination() {
        val motion=FlDockMotion(0)
        motion.press(2);motion.release(2)
        repeat(4){motion.tick(.016)}
        assertTrue(motion.lens.value>0 && motion.lens.value<2)
        assertTrue(motion.lift.value>0 && motion.lift.value<1)
        repeat(180){motion.tick(.016)}
        assertEquals(2.0,motion.lens.value,.001)
        assertEquals(0.0,motion.lift.value,.001)
        assertFalse(motion.running)
    }
    @Test fun tapsScaleTheWholeBarAndSettleWithoutStretch() {
        val motion=FlDockMotion(0)
        motion.press(2)
        assertEquals(1.0,motion.swell.target,0.0)
        motion.tick(.016)
        assertTrue(motion.swell.value>0)
        assertEquals(0.0,motion.stretch.value,0.0)
        repeat(30){motion.tick(.016)}
        assertEquals(1.0,motion.swell.value,.02)
        motion.release(2)
        assertEquals(0.0,motion.swell.target,0.0)
        repeat(180){motion.tick(.016)}
        assertEquals(0.0,motion.swell.value,.001)
        motion.press(1);motion.tick(.016);motion.release(1)
        assertTrue(motion.swell.value>0)
        repeat(180){motion.tick(.016)}
        assertEquals(0.0,motion.swell.value,.001)
        assertEquals(0.0,motion.stretch.value,.001)
        assertEquals(1.0,motion.lens.value,.001)
        assertFalse(motion.running)
    }
    @Test fun dragCancelReturnsToPreviousSelection() {
        val motion=FlDockMotion(1)
        motion.press(1);motion.slide(2.4,8.0)
        repeat(5){motion.tick(.016)}
        assertTrue(motion.lens.value>1)
        assertTrue(motion.swell.value>0)
        motion.release(1)
        repeat(180){motion.tick(.016)}
        assertEquals(1.0,motion.lens.value,.001)
        assertEquals(0.0,motion.stretch.value,.001)
        assertEquals(0.0,motion.swell.value,.001)
        assertFalse(motion.running)
    }
}
