package me.egigoka.pomodorough.data.iroh

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class IrohProtocolTest {
    @Test
    fun roomIdMatchesCanonicalVector() {
        val secret = ByteArray(32) { it.toByte() }

        assertEquals(
            "Z_qLtnvZQsi-d2Giw1lvj7yy1x20hyE4jUgODkFsQBs",
            IrohProtocolV1.roomId(secret),
        )
    }

    @Test
    fun inviteRejectsPrefixBase64AndRoomMismatch() {
        val secret = ByteArray(32) { it.toByte() }
        val invite = IrohRoomInvite(
            roomId = IrohProtocolV1.roomId(secret),
            roomName = "Design desk",
            endpointTicket = "endpoint-ticket-placeholder",
            roomSecret = secret,
        ).encode()

        assertEquals(secret.toList(), IrohRoomInvite.decode(invite).roomSecret.toList())
        assertThrows(IllegalArgumentException::class.java) {
            IrohRoomInvite.decode(invite.removePrefix(IrohProtocolV1.InvitePrefix))
        }
        assertThrows(IllegalArgumentException::class.java) {
            IrohRoomInvite.decode(IrohProtocolV1.InvitePrefix + "not+base64")
        }

        val payload = String(
            Base64.getUrlDecoder().decode(invite.removePrefix(IrohProtocolV1.InvitePrefix)),
        )
        val mismatch = payload.replace(
            IrohProtocolV1.roomId(secret),
            IrohProtocolV1.roomId(ByteArray(32) { (it + 1).toByte() }),
        )
        assertThrows(IllegalArgumentException::class.java) {
            IrohRoomInvite.decode(
                IrohProtocolV1.InvitePrefix + Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mismatch.encodeToByteArray()),
            )
        }
    }

    @Test
    fun strictJsonRejectsDuplicateKeysAndUnpairedEscapedSurrogatesRecursively() {
        val secret = ByteArray(32) { it.toByte() }
        val roomId = IrohProtocolV1.roomId(secret)
        listOf(
            "{\"v\":3,\"v\":3,\"roomId\":\"$roomId\",\"keyEpoch\":1,\"endpointTicket\":\"endpoint-ticket\",\"roomSecret\":\"${Base64Url.encode(secret)}\"}",
            "{\"v\":3,\"\\u0076\":3,\"roomId\":\"$roomId\",\"keyEpoch\":1,\"endpointTicket\":\"endpoint-ticket\",\"roomSecret\":\"${Base64Url.encode(secret)}\"}",
            "{\"v\":3,\"roomId\":\"$roomId\",\"keyEpoch\":1,\"endpointTicket\":\"endpoint-ticket\",\"roomSecret\":\"${Base64Url.encode(secret)}\",\"roomName\":\"\\uD800\"}",
        ).forEach { payload ->
            assertThrows(IllegalArgumentException::class.java) {
                IrohRoomInvite.decode(
                    IrohProtocolV1.InvitePrefix + Base64Url.encode(payload.encodeToByteArray()),
                )
            }
        }

        val validPair = "{\"v\":3,\"roomId\":\"$roomId\",\"keyEpoch\":1,\"endpointTicket\":\"endpoint-ticket\",\"roomSecret\":\"${Base64Url.encode(secret)}\",\"roomName\":\"\\uD83C\\uDFA8\"}"
        assertEquals(
            "\uD83C\uDFA8",
            IrohRoomInvite.decode(
                IrohProtocolV1.InvitePrefix + Base64Url.encode(validPair.encodeToByteArray()),
            ).roomName,
        )
    }

    @Test
    fun displayNameRejectsUnpairedUtf16Surrogates() {
        assertEquals(false, IrohProtocolV1.isDisplayName("bad\uD800name"))
        assertEquals(false, IrohProtocolV1.isDisplayName("bad\uDC00name"))
        assertEquals(true, IrohProtocolV1.isDisplayName("Design \uD83C\uDFA8"))
    }

    @Test
    fun replicationModesAreDistinctDeviceLocalChoices() {
        assertEquals(
            listOf("OFFLINE", "IROH", "CENTRALIZED"),
            ReplicationMode.entries.map(Enum<*>::name),
        )
    }
}
