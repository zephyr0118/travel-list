package com.example.tripexecutor.provider

class GatewayFailure(val hint:String):Exception()
fun checkCode(code:Int) {
    if(code !in 200..299) throw GatewayFailure(when(code) {
        401->"密钥未通过验证，请在设置中更新"
        402->"可用余额不足"
        403->"此密钥未开通该能力"
        429->"服务繁忙或已达限额，稍后再试"
        400,404,422->"服务不支持这项请求，核对模型与接口"
        else->"服务暂时不可用"
    }+" ($code)")
}
