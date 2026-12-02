package com.neochat.app.data

import android.content.Context
import android.util.Log

/**
 * 密钥库端口：只认 `provider_key.key_ref`，进出的都是明文密钥，密文与条目名由实现自己管。
 * 与 ADR-002 §3 对齐：`provider_key` 表里只放引用和首尾提示，密钥本体不落库。
 */
internal interface KeyVault {

    /** 封装并写盘；失败返回 false，调用方按"没存下密钥"处理。 */
    fun store(ref: String, apiKey: String): Boolean

    /** 条目不存在或解不回来时给 null。 */
    fun open(ref: String): String?

    fun forget(ref: String)
}

/** `SharedPreferences` + Keystore 封装；文件独立于旧版 `provider_settings`，互不影响。 */
internal class PrefsKeyVault(
    context: Context,
    private val sealer: SecretSealer,
) : KeyVault {

    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun store(ref: String, apiKey: String): Boolean {
        val sealed = runCatching { SealedText.encode(sealer.seal(apiKey.toByteArray(Charsets.UTF_8))) }
            .getOrElse { failure ->
                Log.w(TAG, "provider key seal failed (${failure.javaClass.simpleName})")
                return false
            }
        return prefs.edit().putString(keyOf(ref), sealed).commit()
    }

    override fun open(ref: String): String? {
        val sealed = prefs.getString(keyOf(ref), null) ?: return null
        return runCatching { String(sealer.open(SealedText.decode(sealed)), Charsets.UTF_8) }
            .getOrElse { failure ->
                Log.w(TAG, "provider key unreadable (${failure.javaClass.simpleName})")
                null
            }
    }

    override fun forget(ref: String) {
        prefs.edit().remove(keyOf(ref)).commit()
    }

    private fun keyOf(ref: String): String = "key.$ref"

    private companion object {
        const val TAG = "NeoChatKeyVault"
        const val FILE = "provider_keys"
    }
}
