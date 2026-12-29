package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TelegramJsonTest {
    private val body = """
        {"ok":true,"result":[
          {"update_id":1001,"message":{"message_id":5,"chat":{"id":42,"type":"private"},"text":"/today"}},
          {"update_id":1002,"message":{"message_id":6,"chat":{"id":42},"document":{"file_id":"BQAC","file_name":"kaspi.pdf","mime_type":"application/pdf","file_size":120000}}},
          {"update_id":1003,"callback_query":{"id":"cb1","data":"fb:x:helpful","message":{"chat":{"id":42}}}},
          {"update_id":1004,"edited_message":{"chat":{"id":42},"text":"x"}}
        ]}
    """.trimIndent()

    @Test
    fun readsTheMessageIdOfACallbackAndOfASentMessage() {
        val update = TelegramJson.update(org.json.JSONObject("""{"update_id":1,"callback_query":{"id":"c","data":"ci:2612100:m:4","message":{"message_id":77,"chat":{"id":42}}}}"""))
        assertEquals(TgCallback("c", 42, "ci:2612100:m:4", 77), update.callback)
        assertEquals(77L, TelegramJson.messageId("""{"ok":true,"result":{"message_id":77,"chat":{"id":42}}}"""))
        assertNull(TelegramJson.messageId("""{"ok":true,"result":true}"""))
    }

    @Test
    fun readsMessagesDocumentsAndCallbacks() {
        val updates = TelegramJson.updates(body)
        assertEquals(listOf(1001L, 1002L, 1003L, 1004L), updates.map { it.updateId })
        assertEquals(TgMessage(42, "/today", null), updates[0].message)
        assertEquals(TgDocument("BQAC", "kaspi.pdf", "application/pdf", 120_000), updates[1].message!!.document)
        assertNull(updates[1].message!!.text)
        assertEquals(TgCallback("cb1", 42, "fb:x:helpful"), updates[2].callback)
        // Kinds the bot does not handle still advance the offset.
        assertNull(updates[3].message)
        assertNull(updates[3].callback)
    }

    @Test
    fun offsetIsOnePastTheLastUpdateAndNeverGoesBack() {
        val updates = TelegramJson.updates(body)
        assertEquals(1005L, TelegramJson.nextOffset(0, updates))
        assertEquals(1005L, TelegramJson.nextOffset(1005, emptyList()))
        assertEquals(2000L, TelegramJson.nextOffset(2000, updates))
    }

    @Test
    fun emptyResult() {
        assertEquals(emptyList<TgUpdate>(), TelegramJson.updates("""{"ok":true,"result":[]}"""))
    }

    @Test
    fun keyboardShape() {
        val json = TelegramJson.keyboard(listOf(listOf(TgButton("Да", "a:1:2"))))
        assertEquals("""{"inline_keyboard":[[{"text":"Да","callback_data":"a:1:2"}]]}""", json.toString())
    }
}
