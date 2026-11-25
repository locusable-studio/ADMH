package com.locusable.admh.speaker

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray

internal object SpeakerCipher {
    private class SpeakerKeyUnavailable : IllegalStateException()
    private const val ALIAS = "admh-speaker-embeddings-v1"
    @Synchronized private fun key(create: Boolean): SecretKey? {
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (store.getKey(ALIAS,null) as? SecretKey)?.let{return it}
        if (!create) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun encrypt(id:String, vector:FloatArray):String {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,checkNotNull(key(true)))
        cipher.updateAAD(id.toByteArray(Charsets.UTF_8))
        val data=cipher.doFinal(JSONArray(vector.toList()).toString().toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv+data,Base64.NO_WRAP)
    }
    fun decrypt(id:String, encoded:String):FloatArray = try {
        val data=Base64.decode(encoded,Base64.NO_WRAP)
        require(data.size>28)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,(key(false) ?: throw SpeakerKeyUnavailable()),GCMParameterSpec(128,data.copyOfRange(0,12)))
        cipher.updateAAD(id.toByteArray(Charsets.UTF_8))
        val array=JSONArray(String(cipher.doFinal(data.copyOfRange(12,data.size)),Charsets.UTF_8))
        FloatArray(array.length()){array.getDouble(it).toFloat()}
    } catch(error:Exception) {
        android.util.Log.w("SpeakerProfiles", "Voiceprint could not be read: ${error.javaClass.simpleName}")
        if (error is SpeakerKeyUnavailable || error is javax.crypto.BadPaddingException ||
            error is android.security.keystore.KeyPermanentlyInvalidatedException ||
            error is IllegalArgumentException || error is org.json.JSONException) floatArrayOf()
        else throw error
    }

}
