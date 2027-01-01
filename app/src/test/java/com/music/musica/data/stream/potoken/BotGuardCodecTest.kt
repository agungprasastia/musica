package com.music.musica.data.stream.potoken

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BotGuardCodecTest {

    @Test
    fun parseChallengeData_parsesPlainUnscrambledChallengeArray() {
        val raw = """
            [
              [
                "msg_123",
                [null, "window.bg={a:function(){}}"],
                ["https://example.invalid/bg.js"],
                "hash_abc",
                "prog_xyz",
                "bg",
                null,
                "exp_blob_1"
              ]
            ]
        """.trimIndent()

        val parsed = Json.parseToJsonElement(BotGuardCodec.parseChallengeData(raw)).jsonObject
        assertEquals("msg_123", parsed["messageId"]?.jsonPrimitive?.content)
        assertEquals("hash_abc", parsed["interpreterHash"]?.jsonPrimitive?.content)
        assertEquals("prog_xyz", parsed["program"]?.jsonPrimitive?.content)
        assertEquals("bg", parsed["globalName"]?.jsonPrimitive?.content)
        assertEquals("exp_blob_1", parsed["clientExperimentsStateBlob"]?.jsonPrimitive?.content)

        val interp = parsed["interpreterJavascript"]!!.jsonObject
        assertEquals(
            "window.bg={a:function(){}}",
            interp["privateDoNotAccessOrElseSafeScriptWrappedValue"]?.jsonPrimitive?.content,
        )
        assertEquals(
            "https://example.invalid/bg.js",
            interp["privateDoNotAccessOrElseTrustedResourceUrlWrappedValue"]?.jsonPrimitive?.content,
        )
    }

    @Test
    fun parseChallengeData_descramblesShift97UrlSafeBase64Payload() {
        val innerJson = """["msg_scr",["var x=1;"],null,"hash_s","prog_s","bgGlobal"]"""
        val scrambledBytes = innerJson.toByteArray(Charsets.UTF_8)
            .map { (it - 97).toByte() }
            .toByteArray()
        val urlSafeB64 = scrambledBytes.toByteString().base64()
            .replace('+', '-')
            .replace('/', '_')
            .replace('=', '.')
        val raw = """[null,"$urlSafeB64"]"""

        val parsed = Json.parseToJsonElement(BotGuardCodec.parseChallengeData(raw)).jsonObject
        assertEquals("msg_scr", parsed["messageId"]?.jsonPrimitive?.content)
        assertEquals("hash_s", parsed["interpreterHash"]?.jsonPrimitive?.content)
        assertEquals("prog_s", parsed["program"]?.jsonPrimitive?.content)
        assertEquals("bgGlobal", parsed["globalName"]?.jsonPrimitive?.content)
        assertEquals("", parsed["clientExperimentsStateBlob"]?.jsonPrimitive?.content)

        val interp = parsed["interpreterJavascript"]!!.jsonObject
        assertEquals("var x=1;", interp["privateDoNotAccessOrElseSafeScriptWrappedValue"]?.jsonPrimitive?.content)
        assertTrue(interp["privateDoNotAccessOrElseTrustedResourceUrlWrappedValue"] is JsonNull)
    }

    @Test
    fun parseIntegrityTokenData_decodesUrlSafeBase64ToJsUint8ArrayAndExpiry() {
        // Bytes [0xFB, 0xEF, 0xFF] produce standard base64 "++//", URL-safe "--__"
        val raw = """["--__", 43200]"""
        val (jsArray, expiresInSec) = BotGuardCodec.parseIntegrityTokenData(raw)

        assertEquals("new Uint8Array([251,239,255])", jsArray)
        assertEquals(43_200L, expiresInSec)
    }

    @Test
    fun stringToJsUint8Array_encodesUtf8BytesAccurately() {
        assertEquals("new Uint8Array([65,66,67])", BotGuardCodec.stringToJsUint8Array("ABC"))
        // U+00E9 ('é') encodes to UTF-8 bytes 0xC3 (195), 0xA9 (169)
        assertEquals("new Uint8Array([195,169])", BotGuardCodec.stringToJsUint8Array("\u00E9"))
    }

    @Test
    fun u8CsvToUrlSafeBase64_convertsUnsignedByteCsvToUrlSafeEncoding() {
        assertEquals("--__", BotGuardCodec.u8CsvToUrlSafeBase64("251, 239, 255"))
        assertEquals("SGVsbG8=", BotGuardCodec.u8CsvToUrlSafeBase64("72,101,108,108,111"))
    }

    @Test(expected = BotGuardException::class)
    fun parseIntegrityTokenData_throwsBotGuardExceptionOnInvalidBase64() {
        BotGuardCodec.parseIntegrityTokenData("""["!!!not_base64!!!", 3600]""")
    }

    @Test(expected = BotGuardException::class)
    fun parseChallengeData_rejectsTruncatedArray() {
        BotGuardCodec.parseChallengeData("""[["only_one_element"]]""")
    }

    @Test(expected = BotGuardException::class)
    fun u8CsvToUrlSafeBase64_rejectsEmptyAndOversizedCsv() {
        BotGuardCodec.u8CsvToUrlSafeBase64("   ")
    }

    @Test(expected = BotGuardException::class)
    fun u8CsvToUrlSafeBase64_rejectsExcessiveLength() {
        BotGuardCodec.u8CsvToUrlSafeBase64("1,".repeat(40_000) + "1")
    }
}
