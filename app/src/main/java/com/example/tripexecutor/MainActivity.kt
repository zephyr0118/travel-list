package com.example.tripexecutor

import android.content.Intent
import android.os.Bundle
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
            val uri=if(value.action==Intent.ACTION_VIEW)value.data else value.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)
            if(uri?.scheme=="content" && uri.authority!=packageName+".files")viewModel.readGuide(uri)
            else viewModel.report("请选择一个本地 HTML 文件")
            return
        }
        if(value?.action==Intent.ACTION_SEND_MULTIPLE && value.type?.startsWith("image/")==true){
            val images=value.getParcelableArrayListExtra<android.net.Uri>(Intent.EXTRA_STREAM).orEmpty().filter{it.scheme=="content"}
            if(images.isNotEmpty()){
                viewModel.appendTo=null
                viewModel.studio.open(null,text=value.getStringExtra(Intent.EXTRA_TEXT).orEmpty(),category="导入",photos=images.take(3),fresh=true)
                if(images.size>3)viewModel.report("一次最多处理 3 张，其余图片请分批导入")
            }
        }
        if(value?.action==Intent.ACTION_SEND && value.type?.startsWith("image/")==true){
            viewModel.appendTo=null
            val img=value.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)
            if(img?.scheme=="content")viewModel.studio.open(null,category="导入",photos=listOf(img),fresh=true)
        }
        if (value?.action == Intent.ACTION_SEND && value.type == "text/plain") value.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }?.let(viewModel::parseText)
    }
}
