package com.example.tripexecutor.platform

import android.content.Context
import com.example.tripexecutor.data.fingerprint
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SecureKeyStore @Inject constructor(@ApplicationContext context: Context) {
    private val preferences = context.getSharedPreferences("secure_keys", Context.MODE_PRIVATE)
    private val alias = "trip-executor-master"

    fun put(provider: String, value: String) {
        if (value.isBlank()) { delete(provider); return }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = cipher.doFinal(value.toByteArray())
        preferences.edit().putString(provider, "${Base64.encodeToString(cipher.iv, Base64.NO_WRAP)}:${Base64.encodeToString(encrypted, Base64.NO_WRAP)}").apply()
    }
    fun get(provider: String): String? = runCatching {
        val stored = preferences.getString(provider, null) ?: return null; val (iv, encrypted) = stored.split(':', limit = 2)
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            String(doFinal(Base64.decode(encrypted, Base64.NO_WRAP)))
        }
    }.getOrNull()
    fun has(provider: String) = preferences.contains(provider)
    fun delete(provider: String) { preferences.edit().remove(provider).apply() }
    fun clear() { preferences.edit().clear().apply() }

    // Private writing has a separate lifecycle from provider credentials.
    // A sign-out or removal of a cloud key must not delete a travel diary.
    private val journals=context.getSharedPreferences("journals90",Context.MODE_PRIVATE)
    private fun journalPrefix(trip:String)=trip.encodeToByteArray().fingerprint()+"."
    private fun slot(trip:String,day:String)=journalPrefix(trip)+day.encodeToByteArray().fingerprint()

    @Synchronized internal fun readJournal(trip:String,day:String):String?{
        val id=slot(trip,day)
        val stored=journals.getString(id,null) ?: return null
        val (iv,encrypted)=stored.split(':',limit=2)
        return Cipher.getInstance("AES/GCM/NoPadding").run{
            init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,Base64.decode(iv,Base64.NO_WRAP)))
            updateAAD(id.encodeToByteArray())
            doFinal(Base64.decode(encrypted,Base64.NO_WRAP)).decodeToString()
        }
    }
    @Synchronized internal fun writeJournal(trip:String,day:String,prior:String?,text:String?){
        require(text==null || text.length in 1..4000)
        check(readJournal(trip,day)==prior)
        val id=slot(trip,day)
        if(text==null){
            check(journals.edit().remove(id).commit())
            return
        }
        val encrypted=Cipher.getInstance("AES/GCM/NoPadding").run{
            init(Cipher.ENCRYPT_MODE,key())
            updateAAD(id.encodeToByteArray())
            Base64.encodeToString(iv,Base64.NO_WRAP)+":"+Base64.encodeToString(doFinal(text.encodeToByteArray()),Base64.NO_WRAP)
        }
        check(journals.edit().putString(id,encrypted).commit())
    }
    @Synchronized internal fun eraseJournals(trip:String){
        val prefix=journalPrefix(trip)
        val ids=journals.all.keys.filter{it.startsWith(prefix)}
        if(ids.isEmpty())return
        val edit=journals.edit()
        ids.forEach{edit.remove(it)}
        check(edit.commit())
    }

    @Synchronized private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
}

object SafeLog {
    fun event(name: String, metadata: Map<String, Any?> = emptyMap()) {
        safeLine(name, metadata)?.let { android.util.Log.d("TripExecutor", it) }
    }
    internal fun safeLine(name: String, metadata: Map<String, Any?>): String? {
        if (!name.matches(Regex("[a-zA-Z0-9_.-]{1,80}"))) return null
        val safe = metadata.filterKeys { key -> listOf("key", "token", "text", "location", "latitude", "longitude", "address").none { key.contains(it, true) } }
        return "$name ${safe.mapValues { it.value?.javaClass?.simpleName }}"
    }
}
