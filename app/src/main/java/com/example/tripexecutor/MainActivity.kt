package com.example.tripexecutor

import android.content.Intent
import android.os.Bundle
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import com.example.tripexecutor.ui.LocalNoteInbox
import com.example.tripexecutor.ui.NoteInbox
import com.example.tripexecutor.ui.ReviewNotes
import com.example.tripexecutor.ui.noteLinks
import com.example.tripexecutor.ui.noteParcel
import com.example.tripexecutor.ui.receiptAliasFor
import com.example.tripexecutor.ui.sharedTexts
import com.example.tripexecutor.ui.MainViewModel
import com.example.tripexecutor.ui.TripExecutorRoot
import com.example.tripexecutor.ui.TripExecutorTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private val inbox:NoteInbox by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if(savedInstanceState==null)handleShare(intent)
        setContent {
            CompositionLocalProvider(LocalNoteInbox provides inbox) {
                TripExecutorTheme {
                    TripExecutorRoot(viewModel)
                    ReviewNotes(viewModel,inbox)
                }
            }
        }
    }
    override fun onResume(){
        super.onResume()
        viewModel.updates.resume()
    }
    public override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // A follow-up share is consumed once. Do not replace the activity's
        // original launch intent with a copy of the user's incoming material.
        handleShare(intent)
    }
    private fun handleShare(value: Intent?) {
        // A later launch or share supersedes an unconsumed notification.
        // Do not replace the original activity intent with incoming photos.
        viewModel.cloud.noticeTap=value?.receiptAliasFor(packageName)
        if(viewModel.cloud.noticeTap!=null)return
        if(value?.type=="text/html" && value.action in listOf(Intent.ACTION_VIEW,Intent.ACTION_SEND)){
            val uri=if(value.action==Intent.ACTION_VIEW)value.data else IntentCompat.getParcelableExtra(value,Intent.EXTRA_STREAM,Uri::class.java)
            if(uri?.scheme=="content" && uri.authority!=packageName+".files")viewModel.readGuide(uri)
            else viewModel.report("请选择一个本地 HTML 文件")
            return
        }
        if(value==null || value.action !in listOf(Intent.ACTION_SEND,Intent.ACTION_SEND_MULTIPLE))return
        val image=value.type?.startsWith("image/")==true
        if(!image && value.type!="text/plain")return
        runCatching {
            val texts=value.sharedTexts()
            val images=if(image)sharedImages(value,packageName) else emptyList()
            if(image && images.isEmpty()){
                viewModel.report("未收到可读取的图片，请从相册重新选择")
                return
            }
            if(!image && texts.size==1 && texts.single().noteLinks().isEmpty() &&
                !texts.single().contains("小红书") && !texts.single().contains("://") &&
                inbox.draft==null){
                viewModel.parseText(texts.single())
                return
            }
            val parcel=noteParcel(texts,images)
            if(parcel.notes.isEmpty() && parcel.photos.isEmpty()){
                viewModel.report("分享中没有可用的文字或图片，请补充正文或截图")
                return
            }
            viewModel.appendTo=null
            inbox.add(parcel)
        }.onFailure { viewModel.report("分享资料无法读取，请移除敏感内容或分批导入") }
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
