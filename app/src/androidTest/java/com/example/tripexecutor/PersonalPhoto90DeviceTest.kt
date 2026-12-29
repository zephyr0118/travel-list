package com.example.tripexecutor

import android.os.Build
import android.provider.Settings
import androidx.activity.compose.setContent
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.ui.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assume
import org.junit.BeforeClass
import org.junit.Test

/** A real viewer and activity lifecycle, with a new private copy of a public
 * asset. No media-store operations, system permission changes or user photos. */
class PersonalPhoto90DeviceTest {
    companion object {
        @BeforeClass @JvmStatic fun isolatedGuestOnly(){
            Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("photoIdentity90")=="yes")
            val ctx=InstrumentationRegistry.getInstrumentation().targetContext
            check(ctx.packageName=="com.example.tripexecutor.debug")
            check(Build.MODEL.contains("sdk",true) || Build.HARDWARE in setOf("ranchu","goldfish"))
            check(Settings.Global.getInt(ctx.contentResolver,Settings.Global.AIRPLANE_MODE_ON,0)==1)
        }
    }

    private val inst get()=InstrumentationRegistry.getInstrumentation()

    // Query the active Android window, including the full-screen Dialog,
    // without reading Compose layout from the instrumentation thread.
    private fun node(label:String):AccessibilityNodeInfo? {
        fun find(n:AccessibilityNodeInfo):AccessibilityNodeInfo?{
            if(n.isVisibleToUser && n.contentDescription?.toString()==label)return n
            for(i in 0 until n.childCount)n.getChild(i)?.let{find(it)}?.let{return it}
            return null
        }
        val root=inst.uiAutomation.rootInActiveWindow ?: return null
        return if(root.packageName==inst.targetContext.packageName)find(root) else null
    }

    private fun await(label:String,predicate:()->Boolean){
        val until=SystemClock.uptimeMillis()+15_000L
        while(!predicate()){
            check(SystemClock.uptimeMillis()<until){"没有进入预期状态 · "+label}
            SystemClock.sleep(100)
        }
        android.util.Log.i("PhotoIdentity90",label)
    }

    private fun background(scenario:ActivityScenario<MainActivity>,action:()->Unit){
        val ctx=inst.targetContext
        check(inst.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME))
        await("回到桌面"){
            scenario.state==Lifecycle.State.CREATED &&
                inst.uiAutomation.rootInActiveWindow?.packageName?.let{it!=ctx.packageName}==true
        }
        action()
        val launch=checkNotNull(ctx.packageManager.getLaunchIntentForPackage(ctx.packageName))
        ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        await("重新打开沿途"){scenario.state==Lifecycle.State.RESUMED}
        inst.waitForIdleSync()
    }

    @Test fun viewerRevalidatesAfterResumeAndAllowsRetryWithoutReopening(){
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val root=File(ctx.filesDir,"attachments").apply{check(isDirectory || mkdirs())}
        val file=File.createTempFile("photo90-",".jpg",root)
        val uri=FileProvider.getUriForFile(ctx,ctx.packageName+".files",file).toString()
        val label="合成个人照片"
        val retry="重新加载图片"
        fun putFixture(){
            ctx.assets.open("landmarks/Q1045582.jpg").use{input->file.outputStream().use{input.copyTo(it)}}
        }
        val scenario=ActivityScenario.launch(MainActivity::class.java)
        try{
            putFixture()
            runBlocking{checkNotNull(Album.load(ctx,Scene.BAY,false,uri))}
            scenario.onActivity{activity->
                activity.setContent{
                    TripExecutorTheme(darkTheme=false){
                        PhotoViewer(listOf(Photo(uri,label)),0){}
                    }
                }
            }
            await("首次打开全屏预览"){node(label)!=null}
            check(Album.peek(uri+"-true")!=null && Album.peek(uri+"-false")!=null)
            background(scenario){}
            await("照片仍可读取"){node(label)!=null}
            background(scenario){check(file.delete())}
            await("失效后显示重试"){node(retry)!=null}
            check(node(label)==null)
            check(Album.peek(uri+"-true")==null && Album.peek(uri+"-false")==null)
            putFixture()
            var button=checkNotNull(node(retry))
            while(!button.isClickable)button=checkNotNull(button.parent)
            check(button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            await("原图恢复后重试成功"){node(label)!=null && node(retry)==null}
            checkNotNull(Album.peek(uri+"-true"))
        }finally{
            try{
                scenario.close()
            }finally{
                Album.evict(uri)
                check(file.name.startsWith("photo90-") && file.canonicalFile.parentFile==root.canonicalFile)
                check(!file.exists() || file.delete())
            }
        }
    }
}
