package com.gabrielechi.nox.core.chat

import com.gabrielechi.nox.core.NoxException
import com.gabrielechi.nox.core.crypto.AesGcm
import com.gabrielechi.nox.core.crypto.Bytes
import com.gabrielechi.nox.core.crypto.CryptoFailure
import com.gabrielechi.nox.core.crypto.Hkdf
import com.gabrielechi.nox.core.json.InstantSerializer
import com.gabrielechi.nox.core.json.UuidSerializer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/** The archive belongs to another account or password (key check failed). */
class ChatStoreKeyException : NoxException("ChatArchiveWrongKey")

/** Not a NOX chat archive, or a version this client cannot read. */
class ChatStoreFormatException : NoxException("ChatArchiveInvalidFile")

class ChatImportResult(val conversations: Int, val messages: Int, val backupPath: String)

/**
 * Local, encrypted chat history of one account on one device, never uploaded. Same file format as the desktop
 * clients (".noxchat"), so an exported archive opens on every platform with the same account and password.
 *
 * Append-only journal, robust to crashes. Header: "NOXCHAT1", version (1 byte), random StoreId (16 bytes),
 * int32 length ‖ key check AES-GCM(StoreKey, "NOX-CHAT-KEYCHECK", AD = StoreId). Each record: int32 length ‖
 * AES-GCM(StoreKey, JSON, AD = StoreId ‖ int64 sequence). A truncated last record is dropped; when most records are
 * obsolete the file is rewritten (compaction) and replaced atomically.
 * StoreKey = HKDF(Argon2 vault key, "NOX-LOCAL-CHAT-STORE-V1").
 *
 * Thread-safe; [revision] changes after every change of the history.
 */
class ChatStore private constructor(val file: File, storeKey: ByteArray, private val readOnly: Boolean) : AutoCloseable {
    private val lock = Any()
    private val key = storeKey.copyOf()
    private val conversations = LinkedHashMap<String, Conversation>()
    private val messagesById = HashMap<UUID, ChatMessage>()
    private val seenServerIds = HashMap<UUID, Instant>()
    private var raf: RandomAccessFile? = null
    private var storeId = ByteArray(0)
    private var sequence = 0L
    private var recordCount = 0L
    private var batchDepth = 0
    private var batchDirty = false
    private val revisionFlow = MutableStateFlow(0L)

    private class Conversation(var info: ChatConversation) {
        val messages = ArrayList<ChatMessage>()
    }

    /** Incremented after every change (once per batch). */
    val revision: StateFlow<Long> = revisionFlow.asStateFlow()

    // ------------------------------------------------------------------ queries

    fun conversations(): List<ConversationSummary> = synchronized(lock) {
        conversations.values.map { summary(it) }.sortedByDescending { it.lastActivityUtc }
    }

    fun summary(username: String): ConversationSummary? = synchronized(lock) { conversations[keyOf(username)]?.let(::summary) }

    fun find(username: String): ChatConversation? = synchronized(lock) { conversations[keyOf(username)]?.info }

    fun messages(username: String): List<ChatMessage> = synchronized(lock) { conversations[keyOf(username)]?.messages?.toList() ?: emptyList() }

    fun findMessage(localId: UUID): ChatMessage? = synchronized(lock) { messagesById[localId] }

    fun hasMessage(localId: UUID): Boolean = synchronized(lock) { localId in messagesById }

    /** True when a message with this server id was already processed (shown, or recorded as unreadable). */
    fun hasServerMessage(serverId: UUID): Boolean = synchronized(lock) { serverId in seenServerIds }

    val messageCount: Int get() = synchronized(lock) { messagesById.size }

    val fileSize: Long get() = synchronized(lock) { raf?.length() ?: file.length() }

    // ------------------------------------------------------------------ changes

    fun ensureConversation(username: String, verified: Boolean = false): ChatConversation = synchronized(lock) {
        val name = username.trim()
        val existing = conversations[keyOf(name)]
        if (existing != null) {
            if (existing.info.archived || (verified && !existing.info.verified)) {
                append(Record(t = "conv", conversation = existing.info.copy(archived = false, verified = existing.info.verified || verified)))
            }
            return conversations.getValue(keyOf(name)).info
        }
        append(Record(t = "conv", conversation = ChatConversation(username = name, displayName = name, createdAtUtc = Instant.now(), verified = verified)))
        conversations.getValue(keyOf(name)).info
    }

    fun saveConversation(conversation: ChatConversation) = synchronized(lock) {
        append(Record(t = "conv", conversation = conversation))
    }

    /** Applies [change] to the stored conversation of [username] and saves it; returns the new value. */
    fun updateConversation(username: String, change: (ChatConversation) -> ChatConversation): ChatConversation? = synchronized(lock) {
        val current = conversations[keyOf(username)]?.info ?: return null
        val updated = change(current)
        if (updated != current) append(Record(t = "conv", conversation = updated))
        conversations[keyOf(username)]?.info
    }

    fun deleteConversation(username: String) = synchronized(lock) {
        conversations[keyOf(username)]?.let { append(Record(t = "conv", conversation = it.info, deleted = true)) }
    }

    fun clearConversation(username: String) = synchronized(lock) {
        conversations[keyOf(username)]?.let { append(Record(t = "clear", conv = it.info.username)) }
    }

    fun addMessage(message: ChatMessage) = synchronized(lock) {
        if (message.localId !in messagesById) append(Record(t = "msg", message = message))
    }

    /** Stores the current state of a message already in the archive (status, server id, local file…). */
    fun updateMessage(message: ChatMessage) = synchronized(lock) {
        if (message.localId in messagesById) append(Record(t = "status", message = message))
    }

    /** Applies [change] to a stored message and saves it; returns the new value. */
    fun updateMessage(localId: UUID, change: (ChatMessage) -> ChatMessage): ChatMessage? = synchronized(lock) {
        val current = messagesById[localId] ?: return null
        val updated = change(current)
        if (updated != current) append(Record(t = "status", message = updated))
        messagesById[localId]
    }

    fun deleteMessage(localId: UUID) = synchronized(lock) {
        messagesById[localId]?.let { append(Record(t = "del", conv = it.conversation, id = localId)) }
    }

    fun markRead(username: String, lastMessageId: UUID) = synchronized(lock) {
        val conversation = conversations[keyOf(username)] ?: return@synchronized
        if (conversation.info.lastReadMessageId != lastMessageId) append(Record(t = "read", conv = conversation.info.username, id = lastMessageId))
    }

    /** Remembers a server message that produced no visible message: it is not processed twice. */
    fun markServerMessageSeen(serverId: UUID) = synchronized(lock) {
        if (serverId !in seenServerIds) append(Record(t = "seen", id = serverId, at = Instant.now()))
    }

    /** Groups several changes into one write to disk (one flush) and one [revision] change. */
    fun <T> batch(changes: () -> T): T {
        val result: T
        var notify = false
        synchronized(lock) {
            batchDepth++
            try {
                result = changes()
            } finally {
                if (--batchDepth == 0 && batchDirty) {
                    batchDirty = false
                    raf?.fd?.sync()
                    compactIfWasteful(startup = false)
                    notify = true
                }
            }
        }
        if (notify) revisionFlow.value++
        return result
    }

    /** Copies the encrypted archive: it opens only with the same account and password. */
    fun exportTo(output: OutputStream) = synchronized(lock) {
        val file = requireFile()
        file.fd.sync()
        val position = file.filePointer
        try {
            file.seek(0)
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = file.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
            }
            output.flush()
        } finally {
            file.seek(position)
        }
    }

    /**
     * Merges another archive of the same account (exported here or on another device). The current file is first
     * copied to ".bak". Messages already present (same id) are skipped.
     */
    fun import(source: File): ChatImportResult {
        if (source.canonicalPath == file.canonicalPath) throw ChatStoreFormatException()
        val other = ChatStore(source, key, readOnly = true)
        try {
            other.load()
            val backup = File(file.path + ".bak")
            backup.outputStream().use { exportTo(it) }
            var conversationsAdded = 0
            var messagesAdded = 0
            batch {
                for (summary in other.conversations()) {
                    val imported = summary.conversation
                    var local = find(imported.username)
                    if (local == null) {
                        local = ensureConversation(imported.username, imported.verified)
                        conversationsAdded++
                    }
                    if (!local.verified && local.unverifiedIdentity == null && imported.unverifiedIdentity != null)
                        saveConversation(local.copy(unverifiedIdentity = imported.unverifiedIdentity))
                    local = find(imported.username)!!
                    if (!local.verified && !local.needsReverification && imported.needsReverification)
                        saveConversation(local.copy(needsReverification = true))
                    for (message in other.messages(imported.username)) {
                        if (hasMessage(message.localId) || (message.serverId?.let(::hasServerMessage) == true)) continue
                        addMessage(message.copy(conversation = local.username))
                        messagesAdded++
                    }
                }
                synchronized(lock) {
                    for ((id, at) in other.seenServerIds) if (id !in seenServerIds) append(Record(t = "seen", id = id, at = at))
                }
            }
            return ChatImportResult(conversationsAdded, messagesAdded, backup.path)
        } finally {
            other.close()
        }
    }

    fun compact() = synchronized(lock) { compactCore() }

    override fun close() = synchronized(lock) {
        try {
            raf?.fd?.sync()
            raf?.close()
        } catch (_: IOException) {
        }
        raf = null
        Bytes.wipe(key)
    }

    // ------------------------------------------------------------------ file

    private fun load() {
        if (!readOnly) file.parentFile?.mkdirs()
        if (readOnly && !file.exists()) throw ChatStoreFormatException()
        val stream = RandomAccessFile(file, if (readOnly) "r" else "rw")
        raf = stream
        if (stream.length() == 0L) {
            if (readOnly) throw ChatStoreFormatException()
            writeHeader(stream, Bytes.random(STORE_ID_LENGTH))
            storeId = readHeader(stream)
            return
        }
        storeId = readHeader(stream)
        var lastGood = stream.filePointer
        val lengthBuffer = ByteArray(4)
        while (true) {
            if (!readExactly(stream, lengthBuffer)) break
            val length = Bytes.readInt32Le(lengthBuffer)
            if (length <= AesGcm.OVERHEAD || length > MAXIMUM_RECORD_LENGTH) break
            val blob = ByteArray(length)
            if (!readExactly(stream, blob)) break
            val record = try {
                val json = AesGcm.decrypt(blob, key, associatedData(sequence + 1))
                RecordJson.decodeFromString(Record.serializer(), json.decodeToString())
            } catch (_: CryptoFailure) {
                break
            } catch (_: SerializationException) {
                break
            } catch (_: IllegalArgumentException) {
                break
            }
            sequence++
            recordCount++
            apply(record)
            lastGood = stream.filePointer
        }
        if (readOnly) return
        // A record cut by a crash is dropped, so new records follow the last complete one.
        if (lastGood != stream.length()) stream.setLength(lastGood)
        stream.seek(lastGood)
        compactIfWasteful(startup = true)
    }

    private fun writeHeader(out: RandomAccessFile, id: ByteArray) {
        val keyCheck = AesGcm.encrypt(KEY_CHECK, key, id)
        out.write(MAGIC)
        out.write(FORMAT_VERSION)
        out.write(id)
        out.write(Bytes.int32Le(keyCheck.size))
        out.write(keyCheck)
    }

    private fun readHeader(stream: RandomAccessFile): ByteArray {
        stream.seek(0)
        val magic = ByteArray(MAGIC.size)
        if (!readExactly(stream, magic) || !magic.contentEquals(MAGIC)) throw ChatStoreFormatException()
        if (stream.read() != FORMAT_VERSION) throw ChatStoreFormatException()
        val id = ByteArray(STORE_ID_LENGTH)
        val lengthBuffer = ByteArray(4)
        if (!readExactly(stream, id) || !readExactly(stream, lengthBuffer)) throw ChatStoreFormatException()
        val keyCheckLength = Bytes.readInt32Le(lengthBuffer)
        if (keyCheckLength < 29 || keyCheckLength > 1024) throw ChatStoreFormatException()
        val keyCheck = ByteArray(keyCheckLength)
        if (!readExactly(stream, keyCheck)) throw ChatStoreFormatException()
        val plain = try {
            AesGcm.decrypt(keyCheck, key, id)
        } catch (_: CryptoFailure) {
            throw ChatStoreKeyException()
        }
        if (!plain.contentEquals(KEY_CHECK)) throw ChatStoreKeyException()
        return id
    }

    private fun associatedData(sequence: Long): ByteArray = Bytes.concat(storeId, Bytes.int64Le(sequence))

    private fun append(record: Record) {
        check(!readOnly) { "Read-only chat archive." }
        val stream = requireFile()
        writeRecord(stream, record, ++sequence)
        recordCount++
        apply(record)
        if (batchDepth > 0) {
            batchDirty = true
            return
        }
        stream.fd.sync()
        compactIfWasteful(startup = false)
        revisionFlow.value++
    }

    private fun writeRecord(out: RandomAccessFile, record: Record, sequence: Long) {
        val json = RecordJson.encodeToString(Record.serializer(), record).encodeToByteArray()
        val blob = AesGcm.encrypt(json, key, Bytes.concat(storeId, Bytes.int64Le(sequence)))
        Bytes.wipe(json)
        out.write(Bytes.concat(Bytes.int32Le(blob.size), blob))
    }

    private fun requireFile(): RandomAccessFile = raf ?: throw IllegalStateException("The chat archive is closed.")

    private fun liveRecordCount(): Long =
        (conversations.size + messagesById.size + seenServerIds.size + conversations.values.count { it.info.lastReadMessageId != null }).toLong()

    private fun compactIfWasteful(startup: Boolean) {
        val live = liveRecordCount()
        var wasteful = recordCount >= MINIMUM_RECORDS_BEFORE_COMPACTION && recordCount > 2 * live
        if (!wasteful && startup && recordCount > 0) {
            val garbageShare = 1 - live.toDouble() / recordCount
            wasteful = (raf?.length() ?: 0) * garbageShare > STARTUP_GARBAGE_LIMIT
        }
        if (wasteful) compactCore()
    }

    private fun compactCore() {
        if (readOnly) return
        val current = requireFile()
        val temporary = File(file.path + ".tmp")
        val newId = Bytes.random(STORE_ID_LENGTH)
        val previousId = storeId
        var count = 0L
        val seenCutoff = Instant.now() - SEEN_RETENTION
        val messageServerIds = messagesById.values.mapNotNull { it.serverId }.toSet()
        seenServerIds.entries.removeIf { it.value < seenCutoff && it.key !in messageServerIds }
        try {
            RandomAccessFile(temporary, "rw").use { output ->
                output.setLength(0)
                storeId = newId // the records of the new file are bound to its own StoreId
                writeHeader(output, newId)
                for (conversation in conversations.values) {
                    writeRecord(output, Record(t = "conv", conversation = conversation.info), ++count)
                    for (message in conversation.messages) writeRecord(output, Record(t = "msg", message = message), ++count)
                    conversation.info.lastReadMessageId?.let { writeRecord(output, Record(t = "read", conv = conversation.info.username, id = it), ++count) }
                }
                val incomingServerIds = messagesById.values.filter { it.direction == ChatDirection.Incoming }.mapNotNull { it.serverId }.toSet()
                for ((id, at) in seenServerIds) if (id !in incomingServerIds) writeRecord(output, Record(t = "seen", id = id, at = at), ++count)
                output.fd.sync()
            }
            current.close()
            raf = null
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            storeId = previousId
            temporary.delete()
            if (raf == null) raf = RandomAccessFile(file, "rw").also { it.seek(it.length()) }
            throw e
        } finally {
            if (raf == null) raf = RandomAccessFile(file, "rw")
        }
        raf!!.seek(raf!!.length())
        sequence = count
        recordCount = count
    }

    // ------------------------------------------------------------------ state

    private fun apply(record: Record) {
        when (record.t) {
            "conv" -> {
                val data = record.conversation ?: return
                val key = keyOf(data.username)
                if (record.deleted) {
                    conversations.remove(key)?.messages?.forEach { messagesById.remove(it.localId) }
                    return
                }
                val existing = conversations[key]
                if (existing != null) {
                    existing.info = existing.info.copy(
                        displayName = data.displayName, archived = data.archived, verified = data.verified,
                        pendingIdentity = data.pendingIdentity, unverifiedIdentity = data.unverifiedIdentity,
                        needsReverification = data.needsReverification,
                    )
                } else {
                    conversations[key] = Conversation(data)
                }
            }
            "msg" -> {
                val incoming = record.message ?: return
                if (incoming.localId in messagesById) return
                val conversation = conversations.getOrPut(keyOf(incoming.conversation)) {
                    Conversation(ChatConversation(incoming.conversation, incoming.conversation, incoming.sentAtUtc))
                }
                val message = incoming.copy(conversation = conversation.info.username)
                insertOrdered(conversation.messages, message)
                messagesById[message.localId] = message
                // Only incoming ids: the copy of a message sent to oneself must still be processed.
                if (message.direction == ChatDirection.Incoming && message.serverId != null)
                    seenServerIds[message.serverId] = message.receivedAtUtc ?: message.sentAtUtc
            }
            "status" -> {
                val update = record.message ?: return
                val message = messagesById[update.localId] ?: return
                val replaced = message.copy(
                    status = update.status, serverId = update.serverId, text = update.text, attachment = update.attachment,
                    noticeKey = update.noticeKey, noticeArgument = update.noticeArgument, receivedAtUtc = update.receivedAtUtc,
                )
                messagesById[message.localId] = replaced
                conversations[keyOf(message.conversation)]?.messages?.let { list ->
                    val index = list.indexOfFirst { it.localId == message.localId }
                    if (index >= 0) list[index] = replaced
                }
                if (replaced.direction == ChatDirection.Incoming && replaced.serverId != null)
                    seenServerIds[replaced.serverId] = replaced.receivedAtUtc ?: replaced.sentAtUtc
            }
            "read" -> {
                val conv = record.conv ?: return
                val id = record.id ?: return
                conversations[keyOf(conv)]?.let { it.info = it.info.copy(lastReadMessageId = id) }
            }
            "del" -> {
                val id = record.id ?: return
                val deleted = messagesById.remove(id) ?: return
                conversations[keyOf(deleted.conversation)]?.messages?.removeAll { it.localId == id }
            }
            "clear" -> {
                val conversation = conversations[keyOf(record.conv ?: return)] ?: return
                conversation.messages.forEach { messagesById.remove(it.localId) }
                conversation.messages.clear()
                conversation.info = conversation.info.copy(lastReadMessageId = null)
            }
            "seen" -> {
                val id = record.id ?: return
                seenServerIds[id] = record.at ?: Instant.now()
            }
        }
    }

    private fun summary(conversation: Conversation): ConversationSummary {
        val last = conversation.messages.lastOrNull { it.isVisible }
        val read = conversation.info.lastReadMessageId
        val start = if (read != null) conversation.messages.indexOfLast { it.localId == read } + 1 else 0
        var unread = 0
        for (i in start until conversation.messages.size) {
            val message = conversation.messages[i]
            if (message.direction == ChatDirection.Incoming && message.isVisible) unread++
        }
        return ConversationSummary(conversation.info, last, unread, last?.orderUtc ?: conversation.info.createdAtUtc)
    }

    @Serializable
    private class Record(
        /** conv, msg, status, read, del, clear, seen. */
        val t: String = "",
        val conversation: ChatConversation? = null,
        val deleted: Boolean = false,
        val message: ChatMessage? = null,
        val conv: String? = null,
        @Serializable(UuidSerializer::class) val id: UUID? = null,
        @Serializable(InstantSerializer::class) val at: Instant? = null,
    )

    companion object {
        const val STORE_KEY_INFO = "NOX-LOCAL-CHAT-STORE-V1"
        const val FILE_EXTENSION = ".noxchat"
        private val MAGIC = "NOXCHAT1".encodeToByteArray()
        private val KEY_CHECK = "NOX-CHAT-KEYCHECK".encodeToByteArray()
        private const val FORMAT_VERSION = 1
        private const val STORE_ID_LENGTH = 16
        private const val MAXIMUM_RECORD_LENGTH = 16 * 1024 * 1024
        private const val MINIMUM_RECORDS_BEFORE_COMPACTION = 500
        private const val STARTUP_GARBAGE_LIMIT = 5L * 1024 * 1024
        private val SEEN_RETENTION: Duration = Duration.ofDays(60)

        /** Same JSON as the desktop archive: camelCase, enums by name, null fields omitted. */
        private val RecordJson = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = true
            coerceInputValues = true
        }

        fun deriveStoreKey(payloadKey: ByteArray): ByteArray = Hkdf.derive(payloadKey, STORE_KEY_INFO, 32)

        /** Opens (or creates) the archive. Throws [ChatStoreKeyException] with another key. */
        fun open(file: File, storeKey: ByteArray): ChatStore {
            val store = ChatStore(file, storeKey, readOnly = false)
            try {
                store.load()
                return store
            } catch (e: Throwable) {
                store.close()
                throw e
            }
        }

        /** Path of the archive of [username] on [serverUrl] inside [directory]: `<host[_port]>/<username>.noxchat`. */
        fun defaultFile(directory: File, serverUrl: String, username: String): File {
            val host = runCatching { URI(serverUrl).let { if (it.port == -1) it.host else "${it.host}_${it.port}" } }
                .getOrNull() ?: serverUrl
            return File(File(directory, safeName(host)), safeName(username.trim().lowercase(Locale.ROOT)) + FILE_EXTENSION)
        }

        /** Moves an archive that cannot be opened to `<name>.old-<UTC time>.noxchat`; returns its new path. */
        fun setAside(file: File, now: Instant = Instant.now()): File {
            val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC).format(now)
            val name = file.name.removeSuffix(FILE_EXTENSION)
            var target = File(file.parentFile, "$name.old-$stamp$FILE_EXTENSION")
            var copy = 2
            while (target.exists()) target = File(file.parentFile, "$name.old-$stamp-${copy++}$FILE_EXTENSION")
            Files.move(file.toPath(), target.toPath())
            return target
        }

        private fun keyOf(username: String) = username.trim().lowercase(Locale.ROOT)

        private fun insertOrdered(messages: MutableList<ChatMessage>, message: ChatMessage) {
            var index = messages.size
            while (index > 0 && messages[index - 1].orderUtc > message.orderUtc) index--
            messages.add(index, message)
        }

        private fun readExactly(stream: RandomAccessFile, buffer: ByteArray): Boolean {
            var read = 0
            while (read < buffer.size) {
                val n = stream.read(buffer, read, buffer.size - read)
                if (n < 0) return false
                read += n
            }
            return true
        }

        private fun safeName(value: String): String {
            val cleaned = value.map { if (it in "<>:\"/\\|?*" || it.code < 32) '_' else it }.joinToString("").trim('.', ' ')
            return cleaned.ifEmpty { "_" }
        }
    }
}
