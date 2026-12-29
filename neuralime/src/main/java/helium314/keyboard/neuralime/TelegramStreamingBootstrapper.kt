// SPDX-License-Identifier: Apache-2.0
package helium314.keyboard.neuralime

import android.util.JsonReader
import android.util.JsonToken
import java.io.InputStream
import java.io.InputStreamReader

/**
 * Memory-bounded O(1) streaming parser for Telegram Desktop `result.json` exports (and message-record JSON arrays).
 * Never uploads any personal data over the network — extracts only the user's own outgoing messages locally.
 */
object TelegramStreamingBootstrapper {

    fun bootstrapFromStream(inputStream: InputStream, minWordFreq: Int = 3): String {
        if (!NeuralImeJni.isLibraryLoaded || !NeuralImeJni.nativeIsReady()) {
            return """{"ok":false,"error":"engine_not_ready"}"""
        }

        val regs = ArrayList<String>(8192)
        val msgs = ArrayList<String>(8192)

        JsonReader(InputStreamReader(inputStream, Charsets.UTF_8)).use { reader ->
            reader.isLenient = true
            when (reader.peek()) {
                JsonToken.BEGIN_OBJECT -> parseTelegramExportRoot(reader, regs, msgs)
                JsonToken.BEGIN_ARRAY -> parseStyleRecordsArray(reader, regs, msgs)
                else -> reader.skipValue()
            }
        }

        if (msgs.isEmpty()) {
            return """{"ok":false,"messages":0,"error":"no_outgoing_messages_found"}"""
        }
        return NeuralImeJni.nativeBootstrapMessages(
            regs.toTypedArray(),
            msgs.toTypedArray(),
            minWordFreq
        )
    }

    private fun parseTelegramExportRoot(
        reader: JsonReader,
        outRegs: MutableList<String>,
        outMsgs: MutableList<String>
    ) {
        var selfFromId: String? = null
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "personal_information" -> {
                    selfFromId = readPersonalUserId(reader)
                }
                "chats" -> {
                    readChatsObject(reader, selfFromId, outRegs, outMsgs)
                }
                "messages" -> {
                    // Single-chat Telegram export `result.json`
                    readMessagesArray(reader, selfFromId, "friend", isSavedMessages = false, outRegs, outMsgs)
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
    }

    private fun readPersonalUserId(reader: JsonReader): String? {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            reader.skipValue()
            return null
        }
        var uid: String? = null
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "user_id" -> {
                    uid = when (reader.peek()) {
                        JsonToken.NUMBER, JsonToken.STRING -> "user" + reader.nextString()
                        else -> {
                            reader.skipValue()
                            null
                        }
                    }
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return uid
    }

    private fun readChatsObject(
        reader: JsonReader,
        selfFromId: String?,
        outRegs: MutableList<String>,
        outMsgs: MutableList<String>
    ) {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            reader.skipValue()
            return
        }
        reader.beginObject()
        while (reader.hasNext()) {
            if (reader.nextName() == "list" && reader.peek() == JsonToken.BEGIN_ARRAY) {
                reader.beginArray()
                while (reader.hasNext()) {
                    readSingleChat(reader, selfFromId, outRegs, outMsgs)
                }
                reader.endArray()
            } else {
                reader.skipValue()
            }
        }
        reader.endObject()
    }

    private fun readSingleChat(
        reader: JsonReader,
        selfFromId: String?,
        outRegs: MutableList<String>,
        outMsgs: MutableList<String>
    ) {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            reader.skipValue()
            return
        }
        var chatType = ""
        var chatName = ""
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "type" -> chatType = if (reader.peek() == JsonToken.STRING) reader.nextString() else { reader.skipValue(); "" }
                "name" -> chatName = if (reader.peek() == JsonToken.STRING) reader.nextString() else { reader.skipValue(); "" }
                "messages" -> {
                    val isSaved = chatType == "saved_messages"
                    val lowerName = chatName.lowercase()
                    val reg = if (lowerName.contains("work") || lowerName.contains("работ") || lowerName.contains("проект")) "work" else "friend"
                    readMessagesArray(reader, selfFromId, reg, isSaved, outRegs, outMsgs)
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
    }

    private fun readMessagesArray(
        reader: JsonReader,
        selfFromId: String?,
        reg: String,
        isSavedMessages: Boolean,
        outRegs: MutableList<String>,
        outMsgs: MutableList<String>
    ) {
        if (reader.peek() != JsonToken.BEGIN_ARRAY) {
            reader.skipValue()
            return
        }
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            var msgType = ""
            var fromId = ""
            var text = ""
            var isForwarded = false
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "type" -> msgType = if (reader.peek() == JsonToken.STRING) reader.nextString() else { reader.skipValue(); "" }
                    "from_id" -> fromId = if (reader.peek() == JsonToken.STRING) reader.nextString() else { reader.skipValue(); "" }
                    "forwarded_from" -> {
                        if (reader.peek() != JsonToken.NULL) isForwarded = true
                        reader.skipValue()
                    }
                    "text" -> text = readTelegramTextField(reader)
                    else -> reader.skipValue()
                }
            }
            reader.endObject()

            val isMine = isSavedMessages || (selfFromId != null && fromId == selfFromId) || selfFromId == null
            if (msgType == "message" && !isForwarded && isMine && text.isNotBlank() && outMsgs.size < 60000) {
                outRegs.add(reg)
                outMsgs.add(text.trim())
            }
        }
        reader.endArray()
    }

    private fun readTelegramTextField(reader: JsonReader): String {
        return when (reader.peek()) {
            JsonToken.STRING -> reader.nextString()
            JsonToken.BEGIN_ARRAY -> {
                val sb = StringBuilder()
                reader.beginArray()
                while (reader.hasNext()) {
                    when (reader.peek()) {
                        JsonToken.STRING -> sb.append(reader.nextString())
                        JsonToken.BEGIN_OBJECT -> {
                            reader.beginObject()
                            while (reader.hasNext()) {
                                if (reader.nextName() == "text" && reader.peek() == JsonToken.STRING) {
                                    sb.append(reader.nextString())
                                } else {
                                    reader.skipValue()
                                }
                            }
                            reader.endObject()
                        }
                        else -> reader.skipValue()
                    }
                }
                reader.endArray()
                sb.toString()
            }
            else -> {
                reader.skipValue()
                ""
            }
        }
    }

    private fun parseStyleRecordsArray(
        reader: JsonReader,
        outRegs: MutableList<String>,
        outMsgs: MutableList<String>
    ) {
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            var reg = "friend"
            var hasProfanity = false
            val blockMsgs = ArrayList<String>(4)
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "base_register" -> {
                        val r = if (reader.peek() == JsonToken.STRING) reader.nextString() else { reader.skipValue(); "friend" }
                        reg = when {
                            r.contains("work") -> "work"
                            r.contains("formal") -> "formal"
                            else -> "friend"
                        }
                    }
                    "has_profanity" -> {
                        hasProfanity = if (reader.peek() == JsonToken.BOOLEAN) reader.nextBoolean() else { reader.skipValue(); false }
                    }
                    "msgs" -> {
                        if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                            reader.beginArray()
                            while (reader.hasNext()) {
                                if (reader.peek() == JsonToken.STRING) blockMsgs.add(reader.nextString())
                                else reader.skipValue()
                            }
                            reader.endArray()
                        } else if (reader.peek() == JsonToken.STRING) {
                            blockMsgs.add(reader.nextString())
                        } else {
                            reader.skipValue()
                        }
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            if (!hasProfanity && outMsgs.size < 60000) {
                for (m in blockMsgs) {
                    if (m.isNotBlank()) {
                        outRegs.add(reg)
                        outMsgs.add(m.trim())
                    }
                }
            }
        }
        reader.endArray()
    }
}
