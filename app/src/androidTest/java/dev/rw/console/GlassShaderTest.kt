package dev.rw.console

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GlassShaderTest {
    @Test fun runtimeRefractionCompilesOnAndroid13Plus() {
        assumeTrue(Build.VERSION.SDK_INT>=33)
        // Verify the exact private shader, not just the graceful blur fallback.
        val f=Class.forName("dev.rw.console.GlassDockKt").getDeclaredMethod("glassRefraction",
            Float::class.javaPrimitiveType,Float::class.javaPrimitiveType,Float::class.javaPrimitiveType,RenderEffect::class.java)
        f.isAccessible=true
        val blur=RenderEffect.createBlurEffect(10f,10f,Shader.TileMode.CLAMP)
        check(f.invoke(null,640f,120f,6f,blur) is RenderEffect)
    }
}
