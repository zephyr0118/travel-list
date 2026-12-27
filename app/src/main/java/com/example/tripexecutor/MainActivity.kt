package com.example.tripexecutor

import android.content.Intent
import android.os.Bundle
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.example.tripexecutor.ui.MainViewModel
import com.example.tripexecutor.ui.TripExecutorRoot
import com.example.tripexecutor.ui.TripExecutorTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if(savedInstanceState==null)handleShare(intent)
        setContent { TripExecutorTheme { TripExecutorRoot(viewModel) } }
    }
    override fun onResume(){
        super.onResume()
        viewModel.updates.resume()
    }
    public override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handleShare(intent) }
    private fun handleShare(value: Intent?) {
        if(value?.type=="text/html" && value.action in listOf(Intent.ACTION_VIEW,Intent.ACTION_SEND)){
            val uri=if(value.action==Intent.ACTION_VIEW)value.data else IntentCompat.getParcelableExtra(value,Intent.EXTRA_STREAM,Uri::class.java)
            if(uri?.scheme=="content" && uri.authority!=packageName+".files")viewModel.readGuide(uri)
            else viewModel.report("请选择一个本地 HTML 文件")
            return
        }
        if(value!=null && value.action in listOf(Intent.ACTION_SEND,Intent.ACTION_SEND_MULTIPLE) &&
            value.type?.startsWith("image/")==true){
            val images=sharedImages(value,packageName)
            if(images.isEmpty()) {
                viewModel.report("未收到可读取的图片，请从相册重新选择")
                return
            }
            viewModel.appendTo=null
            viewModel.studio.open(null,text=value.getStringExtra(Intent.EXTRA_TEXT).orEmpty(),
                category="导入",photos=images,fresh=true)
            return
        }
        if (value?.action == Intent.ACTION_SEND && value.type == "text/plain") value.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }?.let(viewModel::parseText)
    }
}

/** Keep the sender's order, including ClipData-only shares. Resizing, OCR and
 * checked payload limits happen after the user's preview and consent. */
internal fun sharedImages(intent:Intent, appId:String):List<Uri> {
    val streams=runCatching {
        if(intent.action==Intent.ACTION_SEND_MULTIPLE){
            IntentCompat.getParcelableArrayListExtra(intent,Intent.EXTRA_STREAM,Uri::class.java)
                .orEmpty().filterIsInstance<Uri>()
        }else listOfNotNull(IntentCompat.getParcelableExtra(intent,Intent.EXTRA_STREAM,Uri::class.java))
    }.getOrDefault(emptyList())
    val clips=intent.clipData
    val extras=if(clips==null)emptyList() else (0 until clips.itemCount).mapNotNull{clips.getItemAt(it).uri}
    return (streams+extras).filter{
        it.scheme=="content" && !it.authority.isNullOrBlank() &&
            !it.authority.orEmpty().substringAfterLast('@').equals("$appId.files",true)
    }.distinct()
}
