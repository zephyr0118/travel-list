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
    fun report(){
        trySend(runCatching{
            service.getNetworkCapabilities(service.activeNetwork)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)==true
        }.getOrDefault(true))
    }
    val listener=object:ConnectivityManager.NetworkCallback(){
        override fun onAvailable(network:Network){report()}
        override fun onLost(network:Network){report()}
        override fun onCapabilitiesChanged(network:Network,capabilities:NetworkCapabilities){report()}
    }
    if(runCatching{service.registerDefaultNetworkCallback(listener)}.isFailure){
        trySend(true)
        close()
        return@callbackFlow
    }
    report()
    awaitClose{runCatching{service.unregisterNetworkCallback(listener)}}
}.distinctUntilChanged()

internal fun CloudJob.afterReconnect(now:Long):Boolean=needsSync && (retryAt<=now ||
    traces.lastOrNull()?.let{it.code==0 && it.event=="同步连接中断"}==true)

internal fun CloudJob.offlineMessage()=when{
    !needsSync->null
    !accepted->"手机未联网。本次要求已保存在本机，尚未确认接收，请勿关机。"
    command!=null->"手机未联网。操作尚未确认，恢复连接后继续核对。"
    needsResult->"手机未联网。已收到成稿消息，恢复连接后自动取回。"
    else->"手机未联网。这里显示上次进度，联网后自动更新。"
}
