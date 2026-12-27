package com.example.tripexecutor.platform

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.domain.destination
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.URLEncoder
import kotlinx.coroutines.flow.first
import javax.inject.Inject

data class NavigationApp(val id:String,val label:String,val packageName:String?)
internal fun selectPreferredNavigationApp(apps:List<NavigationApp>,preferred:String?) =
    apps.firstOrNull { it.id == preferred }

internal data class NavigationRequest(
    val end:ItemEntity,
    val start:ItemEntity?=null,
    val mode:String?=null
) {
    val isRoute get()=start!=null && mode!=null
    val exact get()=end.usablePoint() &&
        (start==null || (start.usablePoint() && start.datum==end.datum))
    val label get()=end.boarding ?: end.title
    val query get()=end.destination().let { text->
        val town=end.city?.takeIf{it.isNotBlank() && it !in text && end.boarding==null}
        listOfNotNull(town,text).joinToString(" ")
    }
}

private fun ItemEntity.usablePoint():Boolean {
    val lat=latitude ?: return false
    val lon=longitude ?: return false
    return datum in setOf("WGS84","GCJ-02") && lat in -90.0..90.0 &&
        lon in -180.0..180.0 && (lat!=0.0 || lon!=0.0)
}

private fun escape(value:String)=URLEncoder.encode(value,"UTF-8").replace("+","%20")

/**
 * No private notes, contact details or source material. AMap needs the datum
 * flag for both endpoints. Other map apps receive WGS84 or a text search.
 * https://lbs.amap.com/api/amap-mobile/guide/android/route
 * https://developers.google.com/maps/documentation/urls/get-started
 */
internal fun NavigationRequest.mapLink(app:String):String {
    val from=start
    val source="sourceApplication=Along"
    val q=escape(query)
    val title=escape(label)
    val wgs=end.usablePoint() && end.datum=="WGS84"
    val point="${end.latitude},${end.longitude}"
    val dev=if(end.datum=="WGS84")1 else 0
    if(app=="amap") {
        if(!exact)return "androidamap://poi?$source&keywords=$q"
        if(from!=null && isRoute) {
            val t=when(mode){"步行"->2;"骑行"->3;"公交","公共交通"->1;else->0}
            val name=escape(from.dropoff ?: from.title)
            return "amapuri://route/plan/?$source&slat=${from.latitude}&slon=${from.longitude}&sname=$name"+
                "&dlat=${end.latitude}&dlon=${end.longitude}&dname=$title&dev=$dev&t=$t&m=0"
        }
        return "androidamap://navi?$source&poiname=$title&lat=${end.latitude}&lon=${end.longitude}&dev=$dev&style=2"
    }
    if(app=="google" && from!=null && isRoute && wgs && exact) {
        val travel=when(mode){"步行"->"walking";"骑行"->"bicycling";"公交","公共交通"->"transit";else->"driving"}
        return "https://www.google.com/maps/dir/?api=1&origin="+escape("${from.latitude},${from.longitude}")+
            "&destination="+escape(point)+"&travelmode=$travel"
    }
    if(app=="google" && wgs && !isRoute)return "google.navigation:q=$point"
    return if(wgs)"geo:$point?q=$point($title)" else "geo:0,0?q=$q"
}

class ExternalNavigator @Inject constructor(
    @ApplicationContext private val context:Context,
    private val settings:SettingsStore,
) {
    fun availableApps():List<NavigationApp> {
        val apps=listOf(
            NavigationApp("amap","高德地图","com.autonavi.minimap"),
            NavigationApp("google","Google Maps","com.google.android.apps.maps"),
            NavigationApp("system","系统地图",null)
        )
        return apps.filter { app->
            if(app.packageName==null) {
                Intent(Intent.ACTION_VIEW,Uri.parse("geo:0,0?q=map")).resolveActivity(context.packageManager)!=null
            }else runCatching{context.packageManager.getPackageInfo(app.packageName,0)}.isSuccess
        }
    }
    suspend fun navigate(item:ItemEntity,forceChooser:Boolean=false):Result<Boolean> = runCatching {
        if(forceChooser || !item.usablePoint())return@runCatching false
        val selected=selectPreferredNavigationApp(availableApps(),settings.values.first().defaultMap)
            ?: return@runCatching false
        open(selected,NavigationRequest(item))
        true
    }
    internal suspend fun choose(app:NavigationApp,request:NavigationRequest) {
        open(app,request)
        settings.setDefaultMap(app.id)
    }
    suspend fun navigateRoute(items:List<ItemEntity>):Result<Boolean> = runCatching {
        if(items.size<2)return@runCatching false
        val selected=selectPreferredNavigationApp(availableApps(),settings.values.first().defaultMap)
            ?: return@runCatching false
        val request=NavigationRequest(items.last(),items.first(),"步行")
        if(!request.exact || selected.id=="system" || selected.id=="google" && request.end.datum!="WGS84")
            return@runCatching false
        open(selected,request)
        true
    }
    fun copyAddress(item:ItemEntity) {
        val clipboard=context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("目的地",item.destination()))
    }
    private fun open(app:NavigationApp,request:NavigationRequest) {
        val intent=Intent(Intent.ACTION_VIEW,Uri.parse(request.mapLink(app.id))).apply{
            app.packageName?.let(::setPackage)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try{context.startActivity(intent)}
        catch(_:ActivityNotFoundException){error("此地图无法打开这个地点，请换用其他地图或复制目的地")}
        catch(_:SecurityException){error("无法打开地图，请复制目的地后手动查找")}
    }
}
