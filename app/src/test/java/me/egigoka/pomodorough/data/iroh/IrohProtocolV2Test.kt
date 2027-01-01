package me.egigoka.pomodorough.data.iroh

import me.egigoka.pomodorough.data.iroh.protocol.IrohProtocolV2
import me.egigoka.pomodorough.data.iroh.protocol.OutdatedIrohInviteException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class IrohProtocolV2Test {
    @Test
    fun versionTwoConstantsAndUnchangedDigestVectorsMatchSpec() {
        assertEquals("pomodorough3.", IrohProtocolV2.InvitePrefix)
        val secret = ByteArray(32) { it.toByte() }
        assertEquals("Z_qLtnvZQsi-d2Giw1lvj7yy1x20hyE4jUgODkFsQBs", IrohProtocolV2.roomId(secret))
    }

    @Test
    fun invitesOfOlderAppsThrowOutdatedException() {
        val secret = ByteArray(32) { it.toByte() }
        val roomId = IrohProtocolV2.roomId(secret)
        listOf(1, 2).forEach { version ->
            val payload =
                """{"v":$version,"roomId":"$roomId","endpointTicket":"endpoint-ticket","roomSecret":"${Base64Url.encode(secret)}"}"""
            assertThrows(OutdatedIrohInviteException::class.java) {
                IrohRoomInvite.decode("pomodorough1." + Base64Url.encode(payload.encodeToByteArray()))
            }
        }
    }
}
