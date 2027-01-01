package me.egigoka.pomodorough.data.iroh.protocol

import java.nio.charset.CharacterCodingException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class IrohProtocolBoundaryCoverageTest {
    private val secret = ByteArray(32) { it.toByte() }
    @Test
    fun strictJsonAcceptsEveryValueShapeAndEscapeForm() {
        val values = listOf(
            "{}",
            "[]",
            " [ true, false, null, -12, 0, 1.25e+2 ] ",
            """{"text":"quote:\" slash:\/ reverse:\\ controls:\b\f\n\r\t"}""",
            """{"unicode":"\u0061\uD83D\uDE00","nested":{"items":[1]}}""",
        )

        values.forEach { value -> assertEquals(value, strictJson(value.encodeToByteArray())) }
    }

    @Test
    fun strictJsonRejectsAmbiguousOrMalformedDocuments() {
        val malformed = listOf(
            "",
            "true false",
            "tru",
            "[1,]",
            "{\"a\":1,}",
            "{\"a\":1,\"a\":2}",
            "{\"é\":1,\"é\":2}",
            "01",
            "-",
            "1.",
            "1e",
            "1e+",
            "\"unterminated",
            "\"\\x\"",
            "\"\\u12xz\"",
            "\"\\uD800x\"",
            "\"\\uD800\\u0041\"",
            "\"\\uDC00\"",
            "\"${'\u0001'}\"",
        )

        malformed.forEach { value ->
            assertThrows(value, IllegalArgumentException::class.java) {
                strictJson(value.encodeToByteArray())
            }
        }
        assertThrows(CharacterCodingException::class.java) {
            strictJson(byteArrayOf(0xc3.toByte(), 0x28))
        }
    }

    @Test
    fun base64RejectsNonCanonicalInput() {
        listOf("", "a", "AA==", "A+", "A/").forEach { value ->
            assertThrows(IllegalArgumentException::class.java) { Base64Url.decode(value) }
        }
    }
}
