package dev.rw.console

import androidx.test.platform.app.InstrumentationRegistry

/** System compositor capture, excluding system bars. Keep no screenshot or pixel data. */
internal fun assertScreenVisible() {
    val bitmap=checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
    try {
        val colors=mutableSetOf<Int>()
        for(x in 1..24)for(y in 2..22)colors+=bitmap.getPixel(bitmap.width*x/25,bitmap.height*y/25)
        check(colors.size>5) { "step-screen-blank" }
    } finally { bitmap.recycle() }
}
