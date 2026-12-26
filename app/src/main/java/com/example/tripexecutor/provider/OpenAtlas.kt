package com.example.tripexecutor.provider

import android.content.Context
import android.graphics.*
import com.example.tripexecutor.domain.str
import java.io.File
import java.net.*
import javax.net.ssl.HttpsURLConnection
import java.security.MessageDigest
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.*
import kotlinx.serialization.json.*

// User initiated only. Separate WGS84 layer, never superimposed on the GCJ base.
class OpenAtlas(private val context:Context) {
    companion object {
        private val requests=Mutex()
        private var last=0L
        private val tiles=Semaphore(2)
    }
    private suspend fun load(url:String,ttl:Long=7L*86400000,cacheOnly:Boolean=false):ByteArray=withContext(Dispatchers.IO){
        val key=MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString(""){"%02x".format(it)}
        val file=File(context.cacheDir,"atlas/$key")
        if(file.isFile && System.currentTimeMillis()-file.lastModified()<ttl)return@withContext file.readBytes()
        if(cacheOnly)throw java.io.FileNotFoundException()
        val connection=URL(url).openConnection() as HttpsURLConnection
        try{
            connection.instanceFollowRedirects=false
            connection.connectTimeout=6500;connection.readTimeout=10000
            connection.setRequestProperty("User-Agent","AlongAndroid/2.0 (com.example.tripexecutor; Android travel itinerary)")
            connection.setRequestProperty("Accept-Language","zh-CN,zh;q=0.9,en;q=0.5")
            require(connection.responseCode==200)
            val bytes=java.io.ByteArrayOutputStream()
            connection.inputStream.use {input->
                val buf=ByteArray(8192)
                while(true){
                    ensureActive()
                    val n=input.read(buf);if(n<0)break
                    require(bytes.size()+n<2000000)
                    bytes.write(buf,0,n)
                }
            }
            file.parentFile?.mkdirs()
            val data=bytes.toByteArray()
            val tmp=File.createTempFile("geo",".tmp",file.parentFile)
            tmp.writeBytes(data);if(!tmp.renameTo(file))tmp.delete()
            data
        }finally{connection.disconnect()}
    }
    private suspend fun limited(url:String)=requests.withLock {
        delay((last+1150-android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
        last=android.os.SystemClock.elapsedRealtime()
        Json.parseToJsonElement(load(url,86400000).decodeToString())
    }
    suspend fun find(query:String):List<PlaceResult> {
        val q=URLEncoder.encode(query.trim(),"UTF-8")
        return limited("https://nominatim.openstreetmap.org/search?q=$q&format=jsonv2&limit=5").jsonArray.map{e->
            val p=e.jsonObject
            PlaceResult(p.str("place_id")!!,p.str("name") ?: query,p.str("display_name"),GeoPoint(p.str("lat")!!.toDouble(),p.str("lon")!!.toDouble()))
        }
    }
    suspend fun routes(a:GeoPoint,b:GeoPoint,mode:String,cacheOnly:Boolean=false):RouteResult {
        val profile=when(mode){"步行"->"foot";"骑行"->"bike";"驾车"->"car";else->error("交通方式暂不支持")}
        val url="https://routing.openstreetmap.de/routed-$profile/route/v1/driving/${a.longitude},${a.latitude};${b.longitude},${b.latitude}?overview=simplified&geometries=geojson"
        val root=(if(cacheOnly)Json.parseToJsonElement(load(url,86400000,true).decodeToString()) else limited(url)).jsonObject
        require(root.str("code")=="Ok" && root.getValue("waypoints").jsonArray.all{it.jsonObject.str("distance")!!.toDouble()<500})
        val r=root.getValue("routes").jsonArray.first().jsonObject
        val points=r.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map{
            GeoPoint(it.jsonArray[1].jsonPrimitive.double,it.jsonArray[0].jsonPrimitive.double)
        }
        return RouteResult(points,ceil(r.str("duration")!!.toDouble()/60).toInt(),r.str("distance")!!.toDouble().roundToInt(),cacheOnly)
    }
    suspend fun tile(z:Int,x:Int,y:Int):Bitmap?=tiles.withPermit {
        runCatching{
            val bytes=load("https://tile.openstreetmap.org/$z/$x/$y.png",10*86400000L)
            BitmapFactory.decodeByteArray(bytes,0,bytes.size)
        }.getOrNull()
    }
}
