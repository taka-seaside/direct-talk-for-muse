// Modified 2026-12-19 for Pi Bridge Direct Test.
// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.link

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import gg.neighbor.musedive.core.pairing.*
import gg.neighbor.musedive.core.muse.MuseJson
import gg.neighbor.musedive.core.muse.MusePairingRecord
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The pairing record (Muse tokens), encrypted with an AES-256-GCM key that never leaves the Android Keystore.
 * The file holds ciphertext and non-secret history; backups exclude it (data_extraction_rules.xml).
 */
class PairingStore(context: Context) {
    private val prefs = context.getSharedPreferences("pairing", Context.MODE_PRIVATE)
    val problem = MutableStateFlow<String?>(null)
    private val journal = PairingJournal(PairingStored(prefs.getString(BLOB, null), PairingHistory(
        pairedAtMs = timestamp("pairedAtMs"), lastRefreshSuccessAtMs = timestamp("lastRefreshSuccessAtMs"),
        refreshSuccessCount = prefs.getLong("refreshSuccessCount", 0),
        lastRefreshResult = RefreshCategory.fromStoredName(prefs.getString("lastRefreshResult", null)),
        lastRefreshHttpStatus = prefs.getInt("lastRefreshHttpStatus", 0), lastRefreshAtMs = timestamp("lastRefreshAtMs"))), ::persist)
    val paired = journal.paired
    val metadata = journal.metadata
    private fun timestamp(key: String) = if (prefs.contains(key)) prefs.getLong(key, 0) else null

    /**
     * The stored record, or null. A record that cannot be decrypted or read (its Keystore key was lost) never will
     * be, so it is dropped and [paired] turns false: the link then waits for a new pairing instead of retrying.
     * A transient Keystore error returns null and keeps the record.
     */
    fun load(): MusePairingRecord? = journal.read { storedBlob ->
        val blob = storedBlob ?: return@read null
        val record = try {
            val bytes = Base64.decode(blob, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
            val plain = cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)
            try { MuseJson.parseObject(plain)?.let(MusePairingRecord::fromJson) } finally { plain.fill(0) }
        } catch (e: GeneralSecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        } catch (e: IOException) {
            problem.value = "Keystore読み込みエラー。再試行または忘れる操作が可能です"
            return@read null
        } catch (e: RuntimeException) {
            // A Keystore hiccup (ProviderException and the like): the record may read fine on the next try.
            problem.value = "Keystore一時エラー。再試行または忘れる操作が可能です"
            return@read null
        }
        if (record == null) {
            try { clear(PairingClearReason.DECRYPTION) } catch (e: IOException) {
                problem.value = "保存データを復号/削除できません。忘れる操作を再試行してください"
                return@read null
            }
            problem.value = "保存データを復号できず破棄しました。再ペアリングしてください"
        } else problem.value = null
        record
    }

    fun savePairing(record: MusePairingRecord, rotatedDuringPairing: Boolean, replaceExisting: Boolean = true): Boolean =
        journal.savePairing({ seal(record) }, rotatedDuringPairing, replaceExisting).also {
            if (it) problem.value = null
        }
    fun saveRefreshed(record: MusePairingRecord) {
        if (!journal.saveRefreshed { seal(record) }) throw IOException("pairing_storage_failed")
        problem.value = null
    }
    fun recordRefreshFailure(category: RefreshCategory, httpStatus: Int): Boolean =
        journal.recordRefreshFailure(category, httpStatus)
    private fun seal(record: MusePairingRecord): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val plain = MuseJson.sorted(record.toJson()).encodeToByteArray()
        val sealed = try { cipher.iv + cipher.doFinal(plain) } finally { plain.fill(0) }
        return Base64.encodeToString(sealed, Base64.NO_WRAP)
    }
    private fun persist(value: PairingStored): Boolean {
        val editor = prefs.edit().clear()
        value.blob?.let { editor.putString(BLOB, it) }
        val h = value.history
        h.pairedAtMs?.let { editor.putLong("pairedAtMs", it) }
        h.lastRefreshSuccessAtMs?.let { editor.putLong("lastRefreshSuccessAtMs", it) }
        editor.putLong("refreshSuccessCount", h.refreshSuccessCount)
        h.lastRefreshResult?.let { editor.putString("lastRefreshResult", it.name) }
        editor.putInt("lastRefreshHttpStatus", h.lastRefreshHttpStatus)
        h.lastRefreshAtMs?.let { editor.putLong("lastRefreshAtMs", it) }
        return editor.commit()
    }
    fun clear(reason: PairingClearReason = PairingClearReason.FORGET) {
        if (!journal.clear(reason)) throw IOException("pairing_clear_failed")
        problem.value = null
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "musedive.pairing"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val BLOB = "record"
    }
}
