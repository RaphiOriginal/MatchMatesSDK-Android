package ch.matchmates.sdk

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Groups

/**
 * Persists the saved groups, including their codes (the only secret of the integration), and which
 * group is active.
 */
public interface GroupStore {
    /** The saved groups, in the order they were added. */
    public fun groups(): List<Group>

    /** Adds the group, or updates the saved group with the same code. */
    public fun save(group: Group)

    public fun delete(groupId: String)

    public fun activeGroupId(): String?

    public fun setActiveGroupId(id: String?)

    /** Deletes everything the store holds, including entries it cannot read. */
    public fun deleteAll()
}

/**
 * Keeps the groups in one file, encrypted with AES-GCM under a key in the Android Keystore.
 *
 * Like `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly` on iOS:
 * - The file lives in `noBackupFilesDir`, so it is never part of a backup or a device transfer.
 * - The key cannot leave the device's Keystore; a copied file cannot be decrypted elsewhere.
 * - The file is in credential-encrypted storage, readable after the first unlock (background uploads work).
 */
public class KeystoreGroupStore(
    context: Context,
    /** File name and key alias. */
    public val name: String = "ch.matchmates.sdk.groups",
) : GroupStore {
    private val file = AtomicFile(File(context.noBackupFilesDir, "$name.bin"))
    private val keyAlias = "$name.key"
    private val lock = Any()

    @Serializable
    private data class Entry(val group: Group, val addedAt: Long)

    @Serializable
    private data class Contents(val entries: List<Entry> = emptyList(), val activeGroupId: String? = null)

    override fun groups(): List<Group> = synchronized(lock) { read().entries.sortedBy { it.addedAt }.map { it.group } }

    override fun save(group: Group): Unit = synchronized(lock) {
        val contents = read()
        val existing = contents.entries.firstOrNull { it.group.id == group.id }
        val entry = Entry(group, existing?.addedAt ?: System.currentTimeMillis())
        write(contents.copy(entries = contents.entries.filter { it.group.id != group.id } + entry))
    }

    override fun delete(groupId: String): Unit = synchronized(lock) {
        val contents = read()
        write(contents.copy(entries = contents.entries.filter { it.group.id != groupId }))
    }

    override fun activeGroupId(): String? = synchronized(lock) { read().activeGroupId }

    override fun setActiveGroupId(id: String?): Unit = synchronized(lock) { write(read().copy(activeGroupId = id)) }

    /** Deletes the file and the key, also when the file can no longer be decrypted. */
    override fun deleteAll(): Unit = synchronized(lock) {
        file.delete()
        keyStore().deleteEntry(keyAlias)
    }

    // Storage

    /** An unreadable file (e.g. the key was removed) counts as empty; the next write replaces it. */
    private fun read(): Contents {
        if (!file.baseFile.exists()) return Contents()
        return try {
            val bytes = file.readFully()
            val ivLength = bytes[0].toInt()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 1, ivLength))
            val plain = cipher.doFinal(bytes, 1 + ivLength, bytes.size - 1 - ivLength)
            json.decodeFromString(Contents.serializer(), plain.decodeToString())
        } catch (_: Exception) {
            Contents()
        }
    }

    private fun write(contents: Contents) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        val sealed = cipher.doFinal(json.encodeToString(Contents.serializer(), contents).encodeToByteArray())
        val stream = file.startWrite()
        try {
            stream.write(iv.size)
            stream.write(iv)
            stream.write(sealed)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    private fun keyStore() = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun key(): SecretKey {
        (keyStore().getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        val json = Json { ignoreUnknownKeys = true }
    }
}

/** In-memory store for tests and previews. */
public class InMemoryGroupStore(groups: List<Group> = emptyList(), activeGroupId: String? = null) : GroupStore {
    private val lock = Any()
    private var saved = groups.toMutableList()
    private var active = activeGroupId ?: groups.firstOrNull()?.id

    override fun groups(): List<Group> = synchronized(lock) { saved.toList() }

    override fun save(group: Group): Unit = synchronized(lock) {
        val index = saved.indexOfFirst { it.id == group.id }
        if (index >= 0) saved[index] = group else saved += group
    }

    override fun delete(groupId: String): Unit = synchronized(lock) { saved.removeAll { it.id == groupId } }

    override fun activeGroupId(): String? = synchronized(lock) { active }

    override fun setActiveGroupId(id: String?): Unit = synchronized(lock) { active = id }

    override fun deleteAll(): Unit = synchronized(lock) {
        saved.clear()
        active = null
    }
}

// Who am I

/**
 * Remembers "who am I" per group as a `known_player_id`. Stays on the device; there is no account and
 * no login. Keys are derived from the group's hashed id, so the code itself is never stored here.
 */
public interface PlayerIdentityStore {
    public fun knownPlayerId(groupId: String): String?

    public fun setKnownPlayerId(playerId: String?, groupId: String)

    /** Removes "who am I" for every group, including groups no longer saved. */
    public fun removeAll()
}

/** Keeps "who am I" in its own `SharedPreferences` file. */
public class SharedPreferencesPlayerIdentityStore(
    context: Context,
    name: String = "ch.matchmates.sdk.identity",
) : PlayerIdentityStore {
    private val preferences: SharedPreferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun knownPlayerId(groupId: String): String? = preferences.getString(KEY_PREFIX + groupId, null)

    override fun setKnownPlayerId(playerId: String?, groupId: String) {
        preferences.edit().apply {
            if (playerId != null) putString(KEY_PREFIX + groupId, playerId) else remove(KEY_PREFIX + groupId)
        }.apply()
    }

    override fun removeAll() {
        preferences.edit().apply {
            preferences.all.keys.filter { it.startsWith(KEY_PREFIX) }.forEach { remove(it) }
        }.commit()
    }

    private companion object {
        const val KEY_PREFIX = "ch.matchmates.sdk.me."
    }
}

/** In-memory "who am I" for tests and previews. */
public class InMemoryPlayerIdentityStore : PlayerIdentityStore {
    private val ids = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** The stored entries, keyed by group id. */
    public val entries: Map<String, String> get() = ids.toMap()

    override fun knownPlayerId(groupId: String): String? = ids[groupId]

    override fun setKnownPlayerId(playerId: String?, groupId: String) {
        if (playerId != null) ids[groupId] = playerId else ids.remove(groupId)
    }

    override fun removeAll(): Unit = ids.clear()
}
