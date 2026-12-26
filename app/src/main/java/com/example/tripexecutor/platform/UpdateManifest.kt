package com.example.tripexecutor.platform

import java.net.URI
import java.security.*
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.Base64
import kotlinx.serialization.*
import kotlinx.serialization.json.*

internal const val REPOSITORY="https://github.com/zephyr0118/travel-list/releases"
internal const val GITHUB_FEED="$REPOSITORY/latest/download/stable.json"
@Serializable internal data class UpdateManifest(
    val schemaVersion:Int,val applicationId:String,val channel:String,val versionCode:Int,val versionName:String,
    val minSdk:Int,val abi:List<String>,val publishedAt:String,val changelog:String,val sizeBytes:Long,
    val sha256:String,val url:String,val fallback:String?,val commit:String
)
@Serializable internal data class Envelope(val payload:String,val signature:String)
internal class UpdatePolicy(val applicationId:String,val channel:String,val publicKey:String,val origin:String){
    fun checkUrl(address:String,redirect:Boolean=false):URI{
        val u=URI(address)
        require(u.scheme=="https" && u.host!=null && u.port==-1 && u.userInfo==null && u.fragment==null &&
            u.normalize()==u && u.rawPath==u.path && !u.path.contains('\\'))
        val cdn=redirect && u.host in setOf("release-assets.githubusercontent.com","objects.githubusercontent.com","github-releases.githubusercontent.com")
        require(cdn || u.rawQuery==null && (address.startsWith("$REPOSITORY/") ||
            origin.isNotBlank() && address.startsWith(origin.trimEnd('/')+"/")))
        return u
    }
    fun verify(bytes:ByteArray,sdk:Int,supported:List<String>):UpdateManifest{
        require(bytes.size in 1..65536)
        val env=Json.decodeFromString<Envelope>(bytes.decodeToString())
        val decoder=Base64.getDecoder()
        val data=decoder.decode(env.payload)
        val pub=KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(decoder.decode(publicKey)))
        require(Signature.getInstance("SHA256withRSA").run{
            initVerify(pub);update(data);verify(decoder.decode(env.signature))
        })
        return Json.decodeFromString<UpdateManifest>(data.decodeToString()).also{v->
            require(v.schemaVersion==1 && v.applicationId==applicationId && v.channel==channel && v.versionCode>0)
            require(v.minSdk in 1..sdk && ("universal" in v.abi || v.abi.any{it in supported}))
            require(v.sizeBytes in 1..536870912 && v.sha256.matches(Regex("[0-9a-f]{64}")))
            require(v.commit.matches(Regex("[0-9a-f]{40}")) && v.versionName.matches(Regex("[0-9]+[.][0-9]+[.][0-9]+")))
            require(v.changelog.length in 1..1500)
            Instant.parse(v.publishedAt)
            listOfNotNull(v.url,v.fallback).forEach{
                val path=checkUrl(it).path
                require(path.endsWith("/v${v.versionName}/Along-${v.versionName}.apk"))
            }
        }
    }
}

internal fun ByteArray.hexDigest()=MessageDigest.getInstance("SHA-256").digest(this).joinToString(""){"%02x".format(it)}
internal fun validatePackage(v:UpdateManifest,current:Int,name:String,version:Long,label:String?,installed:Set<String>,archive:Set<String>){
    require(v.versionCode>current && name==v.applicationId && version==v.versionCode.toLong() && label==v.versionName)
    require(installed.isNotEmpty() && installed==archive)
}
