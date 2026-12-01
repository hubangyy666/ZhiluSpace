package com.zhilu.space.ui

import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil.EventListener
import coil.decode.DataSource
import coil.decode.Decoder
import coil.request.ImageRequest
import coil.request.Options
import coil.request.SuccessResult
import coil.size.Precision
import com.zhilu.space.R
import com.zhilu.space.ZhiluApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** 真实打包资源：主线程发起请求，后台解码、按尺寸采样，再次加载复用内存缓存。 */
@RunWith(AndroidJUnit4::class)
class LocalImagesTest {
    @Test
    fun bundledImagesDecodeOffMainAtDisplaySizeAndReuseCache() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as ZhiluApp
        val mainDecode = AtomicBoolean(false)
        val decodes = AtomicInteger()
        val base = app.newImageLoader()
        val loader = base.newBuilder().eventListener(object : EventListener {
            override fun decodeStart(request: ImageRequest, decoder: Decoder, options: Options) {
                decodes.incrementAndGet()
                if (Looper.myLooper() == Looper.getMainLooper()) mainDecode.set(true)
            }
        }).build()
        val resources = listOf(R.drawable.illustration_reading, R.drawable.illustration_unboxing,
            R.drawable.illustration_plant, R.drawable.course_mit_01, R.drawable.course_mit_02,
            R.drawable.course_mit_03, R.drawable.course_mit_04, R.drawable.course_mit_05,
            R.drawable.course_mit_06, R.drawable.course_mit_07, R.drawable.course_mit_08)
        try {
            for (id in resources) {
                val request = ImageRequest.Builder(context).data(id).size(384, 288)
                    .precision(Precision.EXACT).allowHardware(false).build()
                val first = withContext(Dispatchers.Main) { loader.execute(request) }
                assertTrue("Resource $id failed: $first", first is SuccessResult)
                val bitmap = (first.drawable as BitmapDrawable).bitmap
                assertTrue("Decoded original-sized bitmap", bitmap.width <= 384 && bitmap.height <= 288)
                assertTrue(bitmap.width > 0 && bitmap.height > 0)
                val before = decodes.get()
                val again = withContext(Dispatchers.Main) { loader.execute(request) }
                assertTrue(again is SuccessResult)
                assertEquals(DataSource.MEMORY_CACHE, (again as SuccessResult).dataSource)
                assertEquals("Cache hit decoded again", before, decodes.get())
            }
            assertEquals(resources.size, decodes.get())
            assertFalse("Bitmap decode ran on Main", mainDecode.get())
        } finally {
            loader.shutdown()
            base.shutdown()
        }
    }
}
