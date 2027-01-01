package me.egigoka.pomodorough.data.iroh

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class IrohProtocolCompatibilityTest {
    @Test
    fun inviteEncodingPreservesExactBytesAndRoundTrip() {
        val secret = ByteArray(32) { it.toByte() }
        val invite = IrohRoomInvite(
            roomId = IrohProtocolV1.roomId(secret),
            roomName = "Design desk",
            endpointTicket = "endpoint-ticket-placeholder",
            roomSecret = secret,
        )

        val encoded = invite.encode()

        val expectedJson =
            """{"v":3,"roomId":"Z_qLtnvZQsi-d2Giw1lvj7yy1x20hyE4jUgODkFsQBs","keyEpoch":1,"roomName":"Design desk","endpointTicket":"endpoint-ticket-placeholder","roomSecret":"${Base64Url.encode(secret)}"}"""
        assertEquals(
            IrohProtocolV1.InvitePrefix + Base64Url.encode(expectedJson.encodeToByteArray()),
            encoded,
        )
        assertEquals(invite, IrohRoomInvite.decode(encoded))
        assertArrayEquals(secret, IrohRoomInvite.decode(encoded).roomSecret)
    }

    @Test
    fun anInviteFromDesktopIsReadUnchanged() {
        val secret = ByteArray(32) { it.toByte() }
        // The JSON that Desktop's create_invite_v3 encodes: sorted keys and escaped non-ASCII text.
        val fromDesktop =
            """{"endpointTicket":"endpoint-ticket-placeholder","keyEpoch":1,"roomId":"Z_qLtnvZQsi-d2Giw1lvj7yy1x20hyE4jUgODkFsQBs","roomName":"B\u00fcro \ud83c\udfa8","roomSecret":"${Base64Url.encode(secret)}","v":3}"""

        assertEquals(
            IrohRoomInvite(
                roomId = "Z_qLtnvZQsi-d2Giw1lvj7yy1x20hyE4jUgODkFsQBs",
                roomName = "Büro \uD83C\uDFA8",
                endpointTicket = "endpoint-ticket-placeholder",
                roomSecret = secret,
            ),
            IrohRoomInvite.decode("pomodorough3." + Base64Url.encode(fromDesktop.encodeToByteArray())),
        )
    }

    @Test
    fun anInviteOfAnUnknownVersionIsNamedAsUnsupported() {
        val unsupportedInvite =
            """{"v":4,"roomId":"bad","keyEpoch":1,"endpointTicket":"ticket","roomSecret":"bad"}"""
        val inviteError = assertThrows(IllegalArgumentException::class.java) {
            IrohRoomInvite.decode(
                IrohProtocolV1.InvitePrefix + Base64Url.encode(unsupportedInvite.encodeToByteArray()),
            )
        }
        assertEquals("Unsupported invite version", inviteError.message)
    }
}
