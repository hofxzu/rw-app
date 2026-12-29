package dev.rw.console

import org.junit.Assert.*
import org.junit.Test

class MotionTest {
    @Test fun tabsSlideInBothDirectionsAndDetailsStayVertical() {
        assertEquals(1,tabSlideDirection(0,1))
        assertEquals(1,tabSlideDirection(0,3))
        assertEquals(-1,tabSlideDirection(3,0))
        assertEquals(-1,tabSlideDirection(2,1))
        assertEquals(0,tabSlideDirection(1,1))
    }
    @Test fun lensHasVisibleFirstFrameWithoutAbruptJump() {
        val spring=FlSpring(0.0)
        spring.aim(1.0,FlTravel);spring.advance(.016)
        assertTrue(spring.value>0 && spring.value<.04)
        repeat(80){spring.advance(.016)}
        assertEquals(1.0,spring.value,.001)
    }

}
