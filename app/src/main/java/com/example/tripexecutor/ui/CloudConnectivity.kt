package com.example.tripexecutor.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*

/** A connection is an opportunity to refresh, never a server receipt.
 * An unavailable connectivity API leaves timed polling in place. */
internal fun Context.cloudConnectivity():Flow<Boolean> = callbackFlow<Boolean> {
    val service=getSystemService(ConnectivityManager::class.java)
    // Reading activeNetwork inside onLost can still see the old default.
    // API 26+ orders capabilities after onAvailable. Never allow a delayed
    // loss of the previous network to override its replacement.
    val state=DefaultConnection<Network>()
    fun NetworkCapabilities?.online()=this?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)==true
    val listener=object:ConnectivityManager.NetworkCallback(){
        override fun onAvailable(network:Network){synchronized(state){state.available(network)}}
        override fun onLost(network:Network){synchronized(state){if(state.lost(network))trySend(false)}}
        override fun onCapabilitiesChanged(network:Network,capabilities:NetworkCapabilities){
            synchronized(state){if(state.active==network)trySend(capabilities.online())}
        }
    }
    if(runCatching{service.registerDefaultNetworkCallback(listener)}.isFailure){
        trySend(true)
        close()
        return@callbackFlow
    }
    synchronized(state){
        if(!state.observed)trySend(runCatching{
            val initial=service.activeNetwork
            state.available(initial)
            service.getNetworkCapabilities(initial).online()
        }.getOrDefault(true))
    }
    awaitClose{runCatching{service.unregisterNetworkCallback(listener)}}
}.distinctUntilChanged()

internal class DefaultConnection<N:Any>{
    var active:N?=null
        private set
    var observed=false
        private set
    fun available(value:N?){active=value;observed=true}
    fun lost(value:N):Boolean{
        if(active!=null && active!=value)return false
        available(null)
        return true
    }
}

internal fun CloudJob.afterReconnect(now:Long):Boolean=needsSync && (retryAt<=now ||
    traces.lastOrNull()?.let{it.code==0 && it.event=="同步连接中断"}==true)

internal fun CloudJob.offlineMessage()=when{
    !needsSync->null
    !accepted->"手机未联网。本次要求已保存在本机，尚未确认接收，请勿关机。"
    command!=null->"手机未联网。操作尚未确认，恢复连接后继续核对。"
    needsResult->"手机未联网。已收到成稿消息，恢复连接后自动取回。"
    else->"手机未联网。这里显示上次进度，联网后自动更新。"
}
