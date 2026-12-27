package com.example.tripexecutor

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import com.example.tripexecutor.ui.Album
import java.io.File
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

class SharedImages61Test {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.packageName
    private fun image(n:Int)=Uri.parse("content://example.media.local/sheet/$n")

    @Test fun allImagesInSenderOrderWithNoRepeats() {
        val intent=Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type="image/png"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM,arrayListOf(image(1),image(2),image(3),image(4),image(2)))
            clipData=ClipData.newRawUri("example",image(4)).apply{
                addItem(ClipData.Item(image(5)))
                addItem(ClipData.Item(Uri.parse("file:///tmp/local.png")))
                addItem(ClipData.Item(Uri.parse("content://$app.files/internal/1")))
                addItem(ClipData.Item(Uri.parse("content://0@$app.files/internal/2")))
            }
        }
        assertEquals((1..5).map(::image),sharedImages(intent,app))
    }

    @Test fun drawerPhotoAndOcrPreviewHonorMirroredAndRotatedJpegMetadata() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val scratch=File(context.cacheDir,"exports").apply{mkdirs()}
        val file=File.createTempFile("orientation-",".jpg",scratch)
        val original=Bitmap.createBitmap(72,40,Bitmap.Config.ARGB_8888)
        try {
            for(y in 0 until 40)for(x in 0 until 72)original.setPixel(x,y,if(x<36)Color.RED else Color.BLUE)
            file.outputStream().use{ check(original.compress(Bitmap.CompressFormat.JPEG,100,it)) }
            val uri=FileProvider.getUriForFile(context,"$app.files",file)
            for(orientation in 1..8) {
                ExifInterface(file.absolutePath).apply {
                    setAttribute(ExifInterface.TAG_ORIENTATION,orientation.toString())
                    saveAttributes()
                }
                val bitmap=Album.personal(context,uri,512)
                try {
                    assertEquals(if(orientation<5)72 else 40,bitmap.width)
                    assertEquals(if(orientation<5)40 else 72,bitmap.height)
                    val pixel=bitmap.getPixel(8,8)
                    assertEquals("orientation $orientation",orientation in listOf(1,4,5,6),
                        Color.red(pixel)>Color.blue(pixel))
                }finally{bitmap.recycle()}
            }
        }finally{
            original.recycle()
            file.delete()
        }
    }

    @Test fun clipOnlySender() {
        val intent=Intent(Intent.ACTION_SEND).apply {
            type="image/jpeg"
            clipData=ClipData.newRawUri("example",image(9))
        }
        assertEquals(listOf(image(9)),sharedImages(intent,app))
    }
}
