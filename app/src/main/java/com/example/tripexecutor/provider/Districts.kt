package com.example.tripexecutor.provider

import android.content.Context
import java.io.*
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Source and license in the corresponding Geofabrik provincial manifests.
 * Read only the local administrative areas in view, including incomplete city sheets. */
internal object Districts {
    private data class Chunk(val name:String,val offset:Long,val bytes:Int)
    private val lock=Mutex()
    private val cache by lazy{android.util.LruCache<String,Map<String,List<Site>>>(8)}
    @Volatile private var index=emptyMap<String,Chunk>()
    private fun short(name:String)=name.trimEnd('市','县','区')
    fun index(ctx:Context):Map<String,GeoPoint>{
        val centers=mutableMapOf<String,GeoPoint>()
        val chunks=mutableListOf<Chunk>()
        ctx.assets.open("cities/districts.tsv").bufferedReader().forEachLine{line->
            val f=line.split('\t')
            if(f[0]=="@")centers.putIfAbsent(f[1],GeoPoint(f[2].toDouble(),f[3].toDouble()))
            else chunks.add(Chunk(f[0],f[1].toLong(),f[2].toInt()))
        }
        val aliases=chunks.groupBy{short(it.name)}.mapNotNull{(k,group)->
            val v=group.singleOrNull() ?: return@mapNotNull null
            centers[v.name]?.let{centers[k]=it}
            k to v
        }.toMap()
        index=aliases+chunks.associateBy{it.name}
        return centers
    }
    suspend fun load(ctx:Context,city:String?)=withContext(Dispatchers.IO){
        val chunk=index[city] ?: return@withContext
        lock.withLock{
            if(cache.get(chunk.name)!=null)return@withLock
            val rows=mutableMapOf<String,MutableList<Site>>()
            val bytes=ByteArray(chunk.bytes)
            DataInputStream(ctx.assets.open("cities/districts.bin")).use{input->
                var left=chunk.offset
                while(left>0){val n=input.skip(left);require(n>0);left-=n}
                input.readFully(bytes)
            }
            GZIPInputStream(bytes.inputStream()).bufferedReader().forEachLine{line->
                val f=line.split('\t')
                val site=Site(f[0],GeoPoint(f[1].toDouble(),f[2].toDouble()),f[3],1,f[4])
                rows.getOrPut(site.name){mutableListOf()}.add(site)
            }
            cache.put(chunk.name,rows)
        }
    }
    fun find(city:String?,name:String):Site?{
        val key=index[city] ?: return null
        val rows=cache.get(key.name) ?: return null
        if(name.length<2 || name in setOf("公园","博物馆","古城","老街","火车站","酒店","餐厅","学校","车站","景区","古镇"))return null
        fun candidates(q:String)=rows[q].orEmpty().filter{
            when(it.kind){
                "station"->name.endsWith("站")
                "village","hamlet"->name.endsWith("村")
                "town"->name.endsWith("镇") || name.endsWith("乡")
                else->!name.endsWith("站")
            }
        }
        val base=name.removePrefix(short(key.name))
        val options=candidates(name).ifEmpty{
            if(name.endsWith("站"))candidates(name.dropLast(1))
            else listOf(base,name+"公园",name+"风景区",name+"风景名胜区",name+"景区",name.removePrefix("北岳"))
                .distinct().filter{it.length>=2}.flatMap(::candidates)
        }.distinctBy{it.id}
        val first=options.firstOrNull() ?: return null
        return first.takeIf{options.all{s->s.point.metres(first.point)<250}}
    }
}
