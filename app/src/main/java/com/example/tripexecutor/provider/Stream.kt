package com.example.tripexecutor.provider

class GatewayFailure(val hint:String,val submitted:Boolean?=null,val statusCode:String?=null):Exception()

internal enum class Transfer { CONNECTING, WRITING, WAITING, RECEIVING }
internal data class NetworkIssue(val code:String,val label:String,val canRetry:Boolean=false)

/** Never log exception text, host, URL, headers or payload. A DNS/TCP/TLS
 * failure before the body is written has no uncertain provider charge. */
internal fun networkIssue(error:java.io.IOException,phase:Transfer):NetworkIssue=when {
    phase==Transfer.CONNECTING && error is java.net.UnknownHostException->
        NetworkIssue("dns","未能解析服务地址",true)
    phase==Transfer.CONNECTING && error is javax.net.ssl.SSLException->
        NetworkIssue("tls","无法建立安全连接，请检查网络与系统时间")
    error is java.net.SocketTimeoutException && phase==Transfer.CONNECTING->
        NetworkIssue("timeout-connect","连接服务超时",true)
    phase==Transfer.CONNECTING->NetworkIssue("connect","暂时连不上服务",true)
    error is java.net.SocketTimeoutException->NetworkIssue("timeout-response","发送后等待服务超时")
    phase==Transfer.WRITING->NetworkIssue("write","上传过程中连接中断")
    phase==Transfer.RECEIVING->NetworkIssue("stream","接收回复时连接中断，已保留已有内容")
    else->NetworkIssue("no-response","请求已发出，未收到完整回复")
}
fun checkCode(code:Int) {
    if(code !in 200..299) throw GatewayFailure(when(code) {
        401->"密钥未通过验证，请在设置中更新"
        402->"可用余额不足"
        403->"此密钥未开通该能力"
        429->"网关暂时限流，请稍后再试"
        400,404,422->"服务不支持这项请求，核对模型与接口"
        else->"服务暂时不可用"
    }+" ($code)",submitted=true,statusCode="http-$code")
}

/** A new phrase or station cannot fix a closed search entitlement, missing
 * account balance or an active throttle. Keep local sources available. */
internal fun GatewayFailure.blockedSearchReason():String?=when(statusCode){
    "http-401"->"联网研究未通过身份验证，请检查服务设置"
    "http-402"->"联网研究余额不足"
    "http-403"->"当前服务未授权联网研究"
    "http-404"->"当前服务没有可用的联网研究接口"
    "http-429"->"联网研究暂时限流"
    else->null
}
