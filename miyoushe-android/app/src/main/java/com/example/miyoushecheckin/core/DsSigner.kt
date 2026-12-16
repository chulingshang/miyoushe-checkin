package com.example.miyoushecheckin.core

import java.security.MessageDigest

/**
 * 米游社 DS 签名（DS1）。
 *
 * 算法：
 *   t = 当前秒级时间戳
 *   r = 6 位随机小写字母/数字
 *   ds = md5("salt=<salt>&t=<t>&r=<r>")
 *   最终 = "<t>,<r>,<ds>"
 *
 * ⚠️ salt 与 x-rpc-app_version 必须严格配对。
 * 这里采用 2.109.0 对应的一套（社区实测可签到）：
 *   app_version = 2.109.0
 *   salt        = d9200c846b10886e8c874fc33c8f308b
 * 换版本号时必须同时换 salt，否则签名无效，签到返回 -100。
 */
object DsSigner {

    const val APP_ID = "bll8iq97cem8"
    const val APP_VERSION = "2.109.0"
    const val CLIENT_TYPE = "5"

    /** 与 APP_VERSION 配对的 salt。 */
    private const val SALT = "d9200c846b10886e8c874fc33c8f308b"

    private val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789".toCharArray()

    fun ds1(): String {
        val t = System.currentTimeMillis() / 1000
        val r = buildString(6) {
            for (i in 0 until 6) append(alphabet[(Math.random() * alphabet.size).toInt()])
        }
        val c = md5("salt=$SALT&t=$t&r=$r")
        return "$t,$r,$c"
    }

    fun md5(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * 米游社 DS2（请求体 + URL 参数签名），星铁官方小组件接口用它。
     *   ds = md5("salt=<salt>&t=<t>&r=<r>&b=<body>&q=<query>")
     *   r 为 100001..200000 的整数；body/query 为空时传空串。
     * 小组件（widget）走的是数据签名盐 [WIDGET_SALT]，与网页便笺的盐不同。
     */
    const val WIDGET_SALT = "t0qEgfub6cvueAPgR5m9aQWWVciEer7v"

    fun ds2(data: String = "", query: String = "", salt: String = WIDGET_SALT): String {
        val t = System.currentTimeMillis() / 1000
        val r = kotlin.random.Random.nextInt(100001, 200001)
        val c = md5("salt=$salt&t=$t&r=$r&b=$data&q=$query")
        return "$t,$r,$c"
    }
}
