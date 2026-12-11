package com.volna.music.data.auth

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountsParserTest {
    private val sample = """
    {"actions":[{"getMultiPageMenuAction":{"menu":{"multiPageMenuRenderer":{"sections":[{"accountSectionListRenderer":{"contents":[{"accountItemSectionRenderer":{"contents":[
      {"accountItem":{"accountName":{"runs":[{"text":"Иван Иванов"}]},"accountByline":{"runs":[{"text":"ivan@gmail.com"}]},
        "accountPhoto":{"thumbnails":[{"url":"https://a/s48"},{"url":"https://a/s88"}]},"isSelected":true,
        "serviceEndpoint":{"selectActiveIdentityEndpoint":{"supportedTokens":[{"datasyncIdToken":{"datasyncIdToken":"1||"}}]}}}},
      {"accountItem":{"accountName":{"runs":[{"text":"Мой канал"}]},"channelHandle":{"runs":[{"text":"@my"}]},
        "accountPhoto":{"thumbnails":[{"url":"https://b/s48"}]},"isSelected":false,
        "serviceEndpoint":{"selectActiveIdentityEndpoint":{"supportedTokens":[{"pageIdToken":{"pageId":"10987654321"}}]}}}}
    ]}}]}}]}}}}]}"""

    @Test fun parsesPrimaryAndBrand() {
        val r = AccountsParser.parse(Json.parseToJsonElement(sample))
        assertEquals(2, r.size)
        assertEquals("Иван Иванов", r[0].account.name)
        assertEquals("ivan@gmail.com", r[0].account.email)
        assertEquals("https://a/s88", r[0].account.avatarUrl)
        assertTrue(r[0].isSelected)
        assertNull(r[0].account.pageId)
        assertEquals("10987654321", r[1].account.pageId)
        assertEquals("@my", r[1].account.handle)
    }

    @Test fun emptyOnGarbage() {
        assertTrue(AccountsParser.parse(Json.parseToJsonElement("""{"a":[1,2,{"b":null}]}""")).isEmpty())
    }
}
