package com.example.miyoushecheckin.core

import android.util.Base64
import javax.crypto.Cipher
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec

/**
 * MiHoYo passport RSA public key (used to encrypt phone number and area code; public value).
 * PKCS#1 v1.5 padding, matching the official client.
 */
object RsaSigner {

    private const val PEM_HEAD = "-----BEGIN PUBLIC KEY-----"
    private const val PEM_FOOT = "-----END PUBLIC KEY-----"

    private val publicKeyBytes: ByteArray by lazy {
        val pem = """
            -----BEGIN PUBLIC KEY-----
            MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDDvekdPMHN3AYhm/vktJT+YJr7
            cI5DcsNKqdsx5DZX0gDuWFuIjzdwButrIYPNmRJ1G8ybDIF7oDW2eEpm5sMbL9zs
            9ExXCdvqrn51qELbqj0XxtMTIpaCHFSI50PfPpTFV9Xt/hmyVwokoOXFlAEgCn+Q
            CgGs52bFoYMtyi+xEQIDAQAB
            -----END PUBLIC KEY-----
        """.trimIndent()
        val body = pem.removePrefix(PEM_HEAD).removeSuffix(PEM_FOOT).trim()
        Base64.decode(body, Base64.DEFAULT)
    }

    /** RSA public-key encrypt, return Base64 string. */
    fun encrypt(text: String): String {
        val keySpec = X509EncodedKeySpec(publicKeyBytes)
        val key = KeyFactory.getInstance("RSA").generatePublic(keySpec)
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val encrypted = cipher.doFinal(text.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(encrypted, Base64.NO_WRAP)
    }
}
