package com.example.tripexecutor.platform

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.Settings
import androidx.compose.runtime.*
import androidx.core.content.FileProvider
import com.example.tripexecutor.BuildConfig
import java.io.*
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*

internal const val DISTRIBUTION="https://140.83.39.23/along-releases"

@Suppress("DEPRECATION")
internal class Updater(private val ctx:Context,private val scope:CoroutineScope,
    private val testConnection:((java.net.URL)->HttpsURLConnection)?=null){
    init { require(testConnection==null || BuildConfig.DEBUG) }
    private val prefs=ctx.getSharedPreferences("release6",0)
    private val policy by lazy {
        UpdatePolicy(ctx.packageName,if(BuildConfig.DEBUG)"test" else "stable",
            ctx.assets.open("along-feed.pub").bufferedReader().use{it.readText().trim()},DISTRIBUTION)
    }
    private val dir=File(ctx.filesDir,"updates")
    private val apk=File(dir,"along.apk")
    private val part=File(dir,"along.part")
    private class StorageShortage:IOException()
    var offer by mutableStateOf<UpdateManifest?>(null)
        private set
    var status by mutableStateOf(if(BuildConfig.DEBUG)"开发版不接收正式更新" else "当前版本 "+BuildConfig.VERSION_NAME)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var ready by mutableStateOf(false)
        private set
    var showHint by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var receiving by mutableStateOf(false)
        private set
    @Volatile private var downloading:HttpsURLConnection? = null
    private var job:Job?=null
    private var awaiting=false
    private var discard=false
    val network get()=if(ctx.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered)"计费网络" else "非计费网络"

    private fun clear(){
        part.delete();apk.delete()
        prefs.edit().remove("tag").remove("artifact").remove("pending").apply()
        progress=0f;ready=false
    }
    fun resume(){
        if(busy)return
        val installed=BuildConfig.VERSION_CODE
        if(prefs.getInt("pending",Int.MAX_VALUE)<=installed ||
            ((apk.exists() || part.exists()) && prefs.getInt("highest",Int.MAX_VALUE)<=installed)){
            clear()
            offer=null
            showHint=false
            status="已更新至 "+BuildConfig.VERSION_NAME
        }
        if(awaiting){
            awaiting=false
            if(ctx.packageManager.canRequestPackageInstalls())install() else status="未授予安装权限，可稍后重试"
        }else{
            if(offer==null && (part.exists() || apk.exists()))restore()
            if(!BuildConfig.DEBUG && System.currentTimeMillis()>=prefs.getLong("next",0))checkNow(false)
        }
    }
    private fun runTask(onFailure:String,work:suspend()->Unit){
        if(busy)return
        busy=true;discard=false
        // Enter try/finally before exposing the job to an immediate pause.
        job=scope.launch(start=CoroutineStart.UNDISPATCHED){
            try{work()}
            catch(e:CancellationException){status="已暂停";throw e}
            catch(_:StorageShortage){status="可用空间不足，请腾出空间后继续下载"}
            catch(_:Exception){status=onFailure}
            finally{
                if(discard){clear();status="已取消"}
                else offer?.let { v->
                    // An invalid digest or a changed ETag can discard the part.
                    // A link failure can also happen before the next progress tick.
                    ready=apk.isFile && apk.length()==v.sizeBytes
                    progress=((if(ready)apk else part).length().toFloat()/v.sizeBytes).coerceIn(0f,1f)
                }
                receiving=false
                busy=false
            }
        }
    }
    private fun connect(address:String,range:Long=0,tag:String?=null):HttpsURLConnection{
        var u=policy.checkUrl(address)
        repeat(5){
            val c=testConnection?.invoke(u.toURL()) ?: u.toURL().openConnection() as HttpsURLConnection
            try{
                c.instanceFollowRedirects=false;c.connectTimeout=8500;c.readTimeout=20000
                c.useCaches=false;c.setRequestProperty("Accept-Encoding","identity")
                if(range>0 && tag!=null){
                    c.setRequestProperty("Range","bytes=$range-");c.setRequestProperty("If-Range",tag)
                }
                if(c.responseCode !in listOf(301,302,303,307,308))return c
                u=policy.checkUrl(u.resolve(c.getHeaderField("Location")).toString(),true)
            }catch(e:Exception){c.disconnect();throw e}
            c.disconnect()
        }
        error("too many redirects")
    }
    private fun verify(bytes:ByteArray)=policy.verify(bytes,Build.VERSION.SDK_INT,Build.SUPPORTED_ABIS.toList())
    private fun fetchFeed(address:String):Pair<UpdateManifest,ByteArray>{
        val c=connect(address)
        try{
            require(c.responseCode==200)
            val bytes=c.inputStream.use{input->
                val out=ByteArrayOutputStream()
                val buf=ByteArray(4096)
                while(true){
                    val n=input.read(buf);if(n<0)break
                    require(out.size()+n<=65536);out.write(buf,0,n)
                }
                out.toByteArray()
            }
            return verify(bytes) to bytes
        }finally{c.disconnect()}
    }
    private fun restore(){
        val cached=prefs.getString("envelope",null) ?: return
        val v=runCatching{verify(cached.encodeToByteArray())}.getOrNull() ?: return
        if(v.versionCode>BuildConfig.VERSION_CODE)present(v,false)
    }
    private fun present(v:UpdateManifest,manual:Boolean){
        if(v.sha256!=prefs.getString("artifact",null))clear()
        offer=v
        ready=apk.isFile && apk.length()==v.sizeBytes
        if(!ready && apk.exists())apk.delete()
        progress=((if(ready)apk else part).length().toFloat()/v.sizeBytes).coerceIn(0f,1f)
        status=if(ready)"已下载，安装前将重新校验" else "发现新版本 "+v.versionName
        showHint=manual || prefs.getInt("skip",0)!=v.versionCode && prefs.getLong("later",0)<System.currentTimeMillis()
    }
    fun later(skip:Boolean){
        val v=offer ?: return
        if(skip)prefs.edit().putInt("skip",v.versionCode).apply()
        else prefs.edit().putLong("later",System.currentTimeMillis()+86400000).apply()
        showHint=false
    }
    fun checkNow(manual:Boolean=true){
        if(BuildConfig.DEBUG && testConnection==null)return
        runTask("暂时无法验证更新，请稍后重试"){
            status="正在检查版本"
            prefs.edit().putLong("next",System.currentTimeMillis()+3600000).apply()
            val (v,bytes)=withContext(Dispatchers.IO){
                try{fetchFeed("$DISTRIBUTION/stable.json")}catch(_:Exception){fetchFeed(GITHUB_FEED)}
            }
            val high=prefs.getInt("highest",0)
            require(v.versionCode>=high)
            prefs.edit().putString("envelope",bytes.decodeToString()).putInt("highest",v.versionCode)
                .putLong("next",System.currentTimeMillis()+86400000).apply()
            if(v.versionCode>BuildConfig.VERSION_CODE)present(v,manual)
            else{offer=null;status="已是最新版本";showHint=false}
        }
    }
    fun pause(cancel:Boolean=false){
        if(!busy){if(cancel){clear();status="已取消"};return}
        if(!receiving)return
        discard=discard || cancel
        job?.cancel()
        downloading?.let { connection ->
            scope.launch(Dispatchers.IO){runCatching{connection.disconnect()}}
        }
    }
    private fun signatures(info:PackageInfo):Set<String>{
        val certs=if(Build.VERSION.SDK_INT>=28)info.signingInfo?.apkContentsSigners else info.signatures
        return requireNotNull(certs).map{it.toByteArray().hexDigest()}.toSet()
    }
    private fun validate(v:UpdateManifest,file:File){
        require(file.length()==v.sizeBytes)
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use{input->
            val buf=ByteArray(65536)
            while(true){val n=input.read(buf);if(n<0)break;digest.update(buf,0,n)}
        }
        require(digest.digest().joinToString(""){"%02x".format(it)}==v.sha256)
        val flags=if(Build.VERSION.SDK_INT>=28)PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val pm=ctx.packageManager
        val installed=pm.getPackageInfo(ctx.packageName,flags)
        val info=requireNotNull(pm.getPackageArchiveInfo(file.absolutePath,flags))
        val code=if(Build.VERSION.SDK_INT>=28)info.longVersionCode else info.versionCode.toLong()
        validatePackage(v,BuildConfig.VERSION_CODE,info.packageName,code,info.versionName,signatures(installed),signatures(info))
    }
    private suspend fun transfer(v:UpdateManifest,address:String){
        dir.mkdirs()
        // A process can die between the final write and publication. Verify all
        // bytes and the package signature before reusing that complete file.
        if(part.isFile && part.length()==v.sizeBytes && prefs.getString("artifact",null)==v.sha256){
            val valid=runCatching{validate(v,part)}.isSuccess
            currentCoroutineContext().ensureActive()
            if(valid){
                check(part.renameTo(apk))
                return
            }
            part.delete()
        }
        val tag=prefs.getString("tag",null)
        val offset=part.length().takeIf{it in 1 until v.sizeBytes && !tag.isNullOrBlank() && prefs.getString("artifact",null)==v.sha256} ?: 0L
        val c=connect(address,offset,tag)
        try{
            downloading=c
            currentCoroutineContext().ensureActive()
            val append=c.responseCode==206
            val newTag=c.getHeaderField("ETag")?.takeUnless{it.startsWith("W/")}
            if(append && (offset==0L || newTag!=tag || c.getHeaderField("Content-Range")!="bytes $offset-${v.sizeBytes-1}/${v.sizeBytes}")){
                part.delete();throw IOException()
            }
            require(append || c.responseCode==200)
            var read=if(append)offset else 0L
            if(!append)part.delete()
            if(StatFs(dir.absolutePath).availableBytes<=v.sizeBytes-read+8388608L)throw StorageShortage()
            require(c.contentLengthLong<0 || c.contentLengthLong==v.sizeBytes-read)
            require(prefs.edit().putString("tag",newTag).putString("artifact",v.sha256).commit())
            c.inputStream.use{input->part.outputStreamFor(append).use{out->
                val buf=ByteArray(65536)
                var last=0L
                while(true){
                    currentCoroutineContext().ensureActive()
                    val n=input.read(buf);if(n<0)break
                    read+=n;require(read<=v.sizeBytes)
                    out.write(buf,0,n)
                    if(read-last>=262144){last=read;progress=read.toFloat()/v.sizeBytes}
                }
            }}
            currentCoroutineContext().ensureActive()
            try{validate(v,part)}catch(e:Exception){part.delete();throw e}
            require(part.renameTo(apk))
        }finally{downloading=null;c.disconnect()}
    }
    private fun File.outputStreamFor(append:Boolean)=FileOutputStream(this,append).buffered()
    fun download(){
        val v=offer ?: return
        if(ready)return
        runTask("下载或校验失败，请检查网络和空间后重试"){
            receiving=true
            status="正在下载"
            withContext(Dispatchers.IO){
                try{transfer(v,v.url)}catch(e:CancellationException){throw e}catch(e:StorageShortage){throw e}catch(e:Exception){
                    ensureActive()
                    transfer(v,v.fallback ?: throw e)
                }
            }
            progress=1f;ready=true;status="文件已验证"
        }
    }
    fun install(){
        val v=offer ?: return
        runTask("未安装，请重试或重新下载"){
            status="正在核对安装包与签名"
            try{withContext(Dispatchers.IO){validate(v,apk)}}catch(e:CancellationException){throw e}catch(e:Exception){clear();throw e}
            if(!ctx.packageManager.canRequestPackageInstalls()){
                awaiting=true
                status="请允许沿途发起安装，返回后继续"
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }else{
                val uri=FileProvider.getUriForFile(ctx,ctx.packageName+".files",apk)
                prefs.edit().putInt("pending",v.versionCode).apply()
                status="请在系统窗口确认，取消后可再安装"
                ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
}
