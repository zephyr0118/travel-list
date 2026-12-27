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
    private fun short(name:String)=name.adminStem()
    fun index(ctx:Context):Map<String,GeoPoint>{
        PlaceAreas.index(ctx)
        PoiCatalogue.index(ctx)
        val centers=mutableMapOf<String,GeoPoint>()
        val chunks=mutableListOf<Chunk>()
        ctx.assets.open("cities/districts.tsv").bufferedReader().forEachLine{line->
            val f=line.split('\t')
            if(f[0]=="@") {
                if (!PlaceAreas.ambiguous(f[1])) centers.putIfAbsent(f[1],GeoPoint(f[2].toDouble(),f[3].toDouble()))
            } else if (!PlaceAreas.ambiguous(f[0])) chunks.add(Chunk(f[0],f[1].toLong(),f[2].toInt()))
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
        CityAtlas.index(ctx)
        val local=CityAtlas.localName(city)
        PoiCatalogue.load(ctx,local)
        val chunk=index[local] ?: return@withContext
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
                if (PoiCatalogue.withheld(f[3],f[4])) return@forEachLine
                val site=Site(f[0],GeoPoint(f[1].toDouble(),f[2].toDouble()),f[3],1,f[4])
                rows.getOrPut(site.name){mutableListOf()}.add(site)
            }
            cache.put(chunk.name,rows)
        }
    }
    fun names(city:String?):Map<String,List<Site>>? = index[city]?.let{cache.get(it.name)}
    fun find(city:String?,name:String):Site? = CityAtlas.resolve(city,name)
}
