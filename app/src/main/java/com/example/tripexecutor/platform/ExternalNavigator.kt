package com.example.tripexecutor.platform

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.tripexecutor.data.ItemEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import javax.inject.Inject

data class NavigationApp(val id: String, val label: String, val packageName: String?)
internal fun selectPreferredNavigationApp(apps: List<NavigationApp>, preferred: String?): NavigationApp? = apps.firstOrNull { it.id == preferred }

class ExternalNavigator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsStore,
) {
    fun availableApps(): List<NavigationApp> {
        val candidates = listOf(NavigationApp("amap", "高德地图", "com.autonavi.minimap"), NavigationApp("google", "Google Maps", "com.google.android.apps.maps"), NavigationApp("system", "系统地图", null))
        return candidates.filter { it.packageName == null || runCatching { context.packageManager.getPackageInfo(it.packageName, 0) }.isSuccess }
    }
    suspend fun navigate(item: ItemEntity, forceChooser: Boolean = false): Result<Boolean> = runCatching {
        val apps = availableApps(); val preferred = settings.values.first().defaultMap
        val selected = if (!forceChooser) selectPreferredNavigationApp(apps, preferred) else null
        if (selected == null) return@runCatching false
        open(selected, item); true
    }
    suspend fun choose(app: NavigationApp, item: ItemEntity) { settings.setDefaultMap(app.id); open(app, item) }
    suspend fun navigateRoute(items: List<ItemEntity>): Result<Boolean> = runCatching {
        val points = items.filter { it.latitude != null && it.longitude != null }
        if (points.size < 2) return@runCatching false
        val apps = availableApps(); val preferred = settings.values.first().defaultMap
        val selected = selectPreferredNavigationApp(apps, preferred) ?: return@runCatching false
        openRoute(selected, points.first(), points.last())
        true
    }
    fun copyAddress(item: ItemEntity) { (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("目的地", item.boarding ?: item.address ?: item.title)) }
    private fun open(app: NavigationApp, item: ItemEntity) {
        val q = Uri.encode(item.boarding ?: item.address ?: item.title)
        val wgs=if(item.datum=="WGS84" && item.latitude!=null && item.longitude!=null)"${item.latitude},${item.longitude}" else null
        val uri = when (app.id) {
            "amap" -> if (item.datum=="GCJ-02" && item.latitude != null && item.longitude != null) Uri.parse("androidamap://navi?sourceApplication=TripExecutor&lat=${item.latitude}&lon=${item.longitude}&poiname=${Uri.encode(item.title)}&dev=0") else Uri.parse("androidamap://keywordNavi?sourceApplication=TripExecutor&keyword=$q&style=2")
            "google" -> Uri.parse("google.navigation:q="+(wgs ?: q))
            else -> if(wgs==null)Uri.parse("geo:0,0?q=$q") else Uri.parse("geo:$wgs?q=$wgs($q)")
        }
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).apply { app.packageName?.let(::setPackage); addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
    }

    private fun openRoute(app: NavigationApp, start: ItemEntity, end: ItemEntity) {
        val uri = when (app.id) {
            "amap" -> Uri.parse("androidamap://route?sourceApplication=TripExecutor&slat=${start.latitude}&slon=${start.longitude}&sname=${Uri.encode(start.title)}&dlat=${end.latitude}&dlon=${end.longitude}&dname=${Uri.encode(end.title)}&dev=0&t=2")
            "google" -> Uri.parse("google.navigation:q=${Uri.encode(end.address ?: end.title)}&mode=w")
            else -> Uri.parse("geo:${end.latitude},${end.longitude}?q=${Uri.encode(end.address ?: end.title)}")
        }
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).apply { app.packageName?.let(::setPackage); addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
    }
}
