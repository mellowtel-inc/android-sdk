package com.mellowtel.sdk.identity

import android.content.Context
import com.mellowtel.sdk.constants.Constants
import com.mellowtel.sdk.storage.StorageHelper
import java.security.SecureRandom

/**
 * Node identity. Ports identity-helpers.ts.
 *
 * The identifier is `mllwtl_<configurationKey>_<10 char random tail>`. When the configuration key
 * changes the random tail is preserved so the node keeps its history on the backend.
 */
object IdentityManager {

    private const val RANDOM_TAIL_LENGTH = 10
    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"

    private val random = SecureRandom()

    @JvmStatic
    fun getOrGenerateIdentifier(context: Context, configurationKey: String): String {
        val storage = StorageHelper(context)
        val existing = storage.getString(Constants.PREF_IDENTIFIER, "")

        return when {
            existing.isEmpty() -> generate(storage, configurationKey)
            existing.startsWith("mllwtl_${configurationKey}_") -> existing
            existing.startsWith("mllwtl_") -> {
                // Same node, different partner key: keep the tail, swap the key.
                val tail = existing.split("_").getOrNull(2)
                if (tail.isNullOrEmpty()) generate(storage, configurationKey)
                else generate(storage, configurationKey, tail)
            }
            else -> generate(storage, configurationKey)
        }
    }

    /** Returns the stored identifier without creating one. Empty string if none exists yet. */
    @JvmStatic
    fun getIdentifier(context: Context): String =
        StorageHelper(context).getString(Constants.PREF_IDENTIFIER, "")

    private fun generate(
        storage: StorageHelper,
        configurationKey: String,
        existingTail: String? = null
    ): String {
        val tail = existingTail ?: randomString(RANDOM_TAIL_LENGTH)
        val identifier = "mllwtl_${configurationKey}_$tail"
        storage.putString(Constants.PREF_IDENTIFIER, identifier)
        return identifier
    }

    private fun randomString(length: Int): String {
        val sb = StringBuilder(length)
        repeat(length) { sb.append(ALPHABET[random.nextInt(ALPHABET.length)]) }
        return sb.toString()
    }
}
