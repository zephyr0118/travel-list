package com.example.tripexecutor.ui

import com.example.tripexecutor.provider.ALONG
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal class CloudRequest(
    val method:String,val path:String,val body:ByteArray?=null,
    val idem:String?=null,val session:String?=null,val legacy:Boolean=false
) {
    init {
        require(method in setOf("GET","DELETE","POST"))
        require((body!=null)==(method=="POST") && (body?.size ?: 0)<=UPLOAD_LIMIT)
        require(idem==null || clientId.matches(idem))
        require(session==null || clientId.matches(session))
        // The server never chooses a URL. No other host can receive any of
        // the three credentials, even if a valid source URL redirects.
        require((if(legacy)legacyPath else pathPattern).matches(path))
        if("/album?" in path)require(method=="GET" && idem==null && session==null)
        if(path.endsWith("/album"))require(!legacy && (method=="GET" ||
            method=="POST" && idem!=null && body!=null && body.size<=256))
        if(path.endsWith("/preflight"))require(!legacy && session==null && (method=="GET" && idem==null ||
            method=="POST" && idem!=null && body!=null && body.size<=1024))
        if(path=="/places")require(method=="POST" && !legacy && body!=null && body.size<=1024)
        if(path.endsWith("/segment"))require(method=="POST" && idem!=null && body!=null && body.size<=1024)
    }
    companion object {
        private val pathPattern=Regex("""/(?:enroll|revoke|places|plans(?:\?before=\d+(?:\.\d+)?|/pln_[0-9a-f]{32}(?:/(?:result|pause|resume|cancel|supplement|undo|segment|preflight|album(?:\?image=[0-9a-f]{64}&digest=[0-9a-f]{64})?|events\?after=\d+))?)?)""")
        private val legacyPath=Regex("""/tasks(?:/tsk_[0-9a-f]{32}(?:/(?:result|pause|resume|cancel|events\?after=\d+))?)?""")
    }
}
internal fun interface CloudTransport {
    suspend fun request(req:CloudRequest,identity:CloudIdentity):JsonObject
}

internal fun cloudHttpError(status:Int,retry:Long=0):CloudFailure {
    val text=when(status){
        400,422->"请求内容未通过检查，请核对日期、要求与资料"
        401->"授权未通过，请检查个人 AI 服务"
        403->"云端授权已撤销，请重新开启"
        404->"记录已到期或不属于当前授权"
        409->"状态或版本已变化，请刷新核对"
        413->"资料超过上传限制，请减少图片或拆分内容"
        429->"队列繁忙，稍后将自动重试"
        507->"服务存储暂不可用，已保留本机进度"
        else->"云端暂未响应，已保留上次进度"
    }
    return CloudFailure(text,status in 400..499 && status !in setOf(408,425,429),status,retry)
}

/** The authorization provider is consulted on every connection. Once the
 * account changes no queued request can silently run as the new account. */
internal class CloudHttps(private val account:String,private val authorization:()->String?):CloudTransport {
    override suspend fun request(req:CloudRequest,identity:CloudIdentity):JsonObject=withContext(Dispatchers.IO) {
        val bearer=authorization()?.takeIf{CloudVault.owner(it)==account} ?: throw cloudHttpError(401)
        if(!req.legacy && req.path!="/enroll" && identity.token==null)throw cloudHttpError(401)
        val conn=URL((if(req.legacy)ALONG else TRAVEL_API)+req.path).openConnection() as HttpsURLConnection
        val ctx=currentCoroutineContext()
        suspendCancellableCoroutine { continuation->
            continuation.invokeOnCancellation{runCatching{conn.disconnect()}}
            try {
                ctx.ensureActive()
                conn.connectTimeout=12_000
                conn.readTimeout=when{
                    req.path.endsWith("/segment")->44_000
                    req.body!=null && req.body.size>500_000->90_000
                    else->26_000
                }
                conn.instanceFollowRedirects=false
                conn.useCaches=false
                conn.requestMethod=req.method
                conn.setRequestProperty("Authorization","Bearer $bearer")
                conn.setRequestProperty("X-Client-Token",identity.client)
                if(!req.legacy && req.path!="/enroll")conn.setRequestProperty("X-Travel-Authorization",identity.token)
                req.idem?.let{conn.setRequestProperty("Idempotency-Key",it)}
                req.session?.let{conn.setRequestProperty("session-id",it)}
                req.body?.let{bytes->
                    conn.doOutput=true
                    conn.setFixedLengthStreamingMode(bytes.size)
                    conn.setRequestProperty("Content-Type","application/json; charset=utf-8")
                    ctx.ensureActive()
                    conn.outputStream.use{it.write(bytes)}
                }
                val status=conn.responseCode
                if(status !in 200..299)throw cloudHttpError(status,
                    conn.getHeaderField("Retry-After")?.toLongOrNull()?.coerceIn(1,3600)?.times(1000) ?: 0)
                val result=if(status==204)JsonObject(emptyMap()) else conn.inputStream.use{input->
                    val out=ByteArrayOutputStream()
                    val buf=ByteArray(16*1024)
                    while(true){
                        ctx.ensureActive()
                        val n=input.read(buf)
                        if(n<0)break
                        if(out.size()+n>UPLOAD_LIMIT)throw CloudFailure("云端资料过大，请分段读取",true)
                        out.write(buf,0,n)
                    }
                    if(out.size()==0 && req.method=="DELETE")JsonObject(emptyMap())
                    else Json.parseToJsonElement(out.toString("UTF-8")).jsonObject
                }
                continuation.resumeWith(Result.success(result))
            } catch(e:Exception) {
                continuation.resumeWith(Result.failure(e))
            } finally {conn.disconnect()}
        }
    }
}

internal fun CloudJob.pollRequest()=CloudRequest("GET",remotePath()+"/events?after="+cursor,legacy=legacy)
internal fun CloudJob.resultRequest()=CloudRequest("GET",remotePath()+"/result",legacy=legacy)
internal fun CloudJob.remotePath():String {
    require(accepted)
    return (if(legacy)"/tasks/" else "/plans/")+remote
}
internal fun CloudJob.sendRequest(body:ByteArray)=CloudRequest("POST",if(legacy)"/tasks" else "/plans",
    body,key,session,legacy)
internal fun CloudJob.commandRequest():CloudRequest {
    val action=requireNotNull(command)
    if(action.name=="delete")return CloudRequest("DELETE",remotePath(),idem=action.key,session=session)
    val operation=if(action.name in albumActions)"album" else action.name
    return CloudRequest("POST",remotePath()+"/"+operation,action.body.encodeToByteArray(),action.key,session,legacy)
}

/** Failure is about the last HTTP operation, not about the workflow. Only
 * server snapshots are allowed to assert a terminal state for a received job. */
internal fun CloudJob.disconnected(e:Exception,now:Long=System.currentTimeMillis()):CloudJob {
    val error=when(e){
        is CloudFailure->e
        is IOException->CloudFailure("连接已断开，会在联网后重试")
        else->CloudFailure("同步数据未通过检查，请刷新核对",true)
    }
    val delayMillis=maxOf(error.retryAfter,(2_000L shl failures.coerceIn(0,6)))
    val denied=error.code in setOf(401,403)
    val gone=error.code==404 && accepted
    val needsReview=error.permanent && (!accepted || denied || error.code !in setOf(404,409))
    val prefix=when {
        command!=null && !error.permanent ->"操作尚未确认。"
        command!=null ->"操作未确认。"
        status=="sending"->"尚不能关机。"
        else->""
    }
    val returned=command?.takeIf{it.name=="supplement" && error.permanent}?.let{pending->
        runCatching{cloudCodec.parseToJsonElement(pending.body).jsonObject.cloudString("text")}.getOrNull()
    }
    return copy(failures=failures+1,failure=prefix+error.explanation,heldSupplement=returned ?: heldSupplement,
        status=if(gone)"expired" else status,localOnly=gone || localOnly,
        requiresAction=needsReview,retryAt=now+delayMillis,
        command=if(error.permanent) null else command,unread=unread || gone)
        .trace(when{
            e is IOException->"同步连接中断"
            denied->"同步授权未通过"
            gone->"云端记录已移除或到期"
            error.code>0->"云端请求未确认"
            else->"本机同步未完成"
        },error.code,now)
}

