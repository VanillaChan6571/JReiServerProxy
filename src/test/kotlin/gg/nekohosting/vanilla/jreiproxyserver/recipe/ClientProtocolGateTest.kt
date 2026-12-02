package gg.nekohosting.vanilla.jreiproxyserver.recipe

import gg.nekohosting.vanilla.jreiproxyserver.config.ClientProtocolMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClientProtocolGateTest {
    @Test
    fun `older client is denied even though proxy connection reports the server protocol`() {
        val mode = resolveProtocolMode(ClientProtocolMode.AUTO, proxied = true)
        assertEquals(ClientProtocolMode.PROXY, mode)
        val reported = parseProxyDetailsVersion(details(773))
        val client = clientProtocolForSync(mode, reported, directVersion = 777)
        assertFalse(canSyncRecipes(client, serverVersion = 777))
    }

    @Test
    fun `missing or late proxy details cannot make a translated connection look native`() {
        val mode = resolveProtocolMode(ClientProtocolMode.AUTO, proxied = true)
        val beforeDetails = clientProtocolForSync(mode, proxyVersion = null, directVersion = 777)
        assertFalse(canSyncRecipes(beforeDetails, serverVersion = 777))

        val afterDetails = clientProtocolForSync(mode, parseProxyDetailsVersion(details(777)), 777)
        assertTrue(canSyncRecipes(afterDetails, serverVersion = 777))
    }

    @Test
    fun `direct native client is allowed and direct older client is denied`() {
        val mode = resolveProtocolMode(ClientProtocolMode.AUTO, proxied = false)
        assertEquals(ClientProtocolMode.DIRECT, mode)
        assertTrue(canSyncRecipes(clientProtocolForSync(mode, null, 777), 777))
        assertFalse(canSyncRecipes(clientProtocolForSync(mode, null, 773), 777))
    }

    @Test
    fun `malformed proxy details are not accepted as proof of native version`() {
        assertNull(parseProxyDetailsVersion("not json".toByteArray()))
        assertNull(parseProxyDetailsVersion("""{"specVersion":2,"version":777}""".toByteArray()))
        assertNull(parseProxyDetailsVersion("""{"specVersion":1,"version":"777"}""".toByteArray()))
        assertNull(parseProxyDetailsVersion(byteArrayOf(0xff.toByte())))
        assertNull(parseProxyDetailsVersion(ByteArray(4097)))
    }

    private fun details(version: Int): ByteArray =
        """{"specVersion":1,"platformName":"Velocity","version":$version}""".toByteArray()
}
