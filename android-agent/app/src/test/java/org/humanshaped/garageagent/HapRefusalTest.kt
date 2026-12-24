package org.humanshaped.garageagent

import org.humanshaped.garageagent.hap.Aead
import org.humanshaped.garageagent.hap.Ed25519
import org.humanshaped.garageagent.hap.GarageBackend
import org.humanshaped.garageagent.hap.HapIdentity
import org.humanshaped.garageagent.hap.HapServer
import org.humanshaped.garageagent.hap.Hkdf
import org.humanshaped.garageagent.hap.Tlv8
import org.humanshaped.garageagent.hap.X25519
import org.humanshaped.garageagent.hap.randomBytes
import org.humanshaped.garageagent.hap.readExactly
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.Socket

/** What a stranger on the Wi-Fi gets: nothing, and never a command to the door. */
class HapRefusalTest {
    private class Door : GarageBackend {
        val commands = mutableListOf<Int>()
        override fun doorSlots() = listOf(0)
        override fun doorName(slot: Int) = "Door"
        override fun doorLabel(slot: Int) = "Door"
        override fun setDoorLabel(slot: Int, label: String) {}
        override fun currentDoorState(slot: Int) = 1
        override fun targetDoorState(slot: Int) = 1
        override fun obstructionDetected(slot: Int) = false
        override fun setTargetDoorState(slot: Int, target: Int): Int { commands.add(target); return 0 }
        override fun identify() {}
    }

    private val door = Door()
    private val identity = HapIdentity.inMemory("314-15-926")
    private val logged = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val server = HapServer(identity, door, "Door", "test", 0, { logged.add(it) }) {}.also { it.start() }
    private val sockets = mutableListOf<Socket>()

    @After fun stop() {
        sockets.forEach { it.close() }
        server.stop()
    }

    private fun socket(port: Int = server.boundPort) = Socket("127.0.0.1", port).also { it.soTimeout = 10_000; sockets.add(it) }

    private inner class Client(port: Int = server.boundPort) {
        private val sock = socket(port)
        private val input = sock.getInputStream().buffered()
        private val out = sock.getOutputStream()
        var readKey: ByteArray? = null
        var writeKey: ByteArray? = null
        private var outN = 0L
        private var inN = 0L
        private var plain = ByteArray(0)
        private var pos = 0

        private fun readByte(): Int {
            val k = readKey ?: return input.read()
            if (pos >= plain.size) {
                val aad = readExactly(input, 2) ?: return -1
                val n = (aad[0].toInt() and 0xFF) or ((aad[1].toInt() and 0xFF) shl 8)
                plain = Aead.open(k, Aead.nonce(inN++), readExactly(input, n + 16)!!, aad)!!
                pos = 0
            }
            return plain[pos++].toInt() and 0xFF
        }

        fun request(head: String, body: ByteArray = ByteArray(0), length: Long = body.size.toLong()): Pair<String, ByteArray> {
            val raw = "$head HTTP/1.1\r\nContent-Length: $length\r\n\r\n".toByteArray() + body
            val k = writeKey
            if (k == null) out.write(raw) else {
                val aad = byteArrayOf((raw.size and 0xFF).toByte(), (raw.size shr 8).toByte())
                out.write(aad + Aead.seal(k, Aead.nonce(outN++), raw, aad))
            }
            out.flush()
            val header = ByteArrayOutputStream()
            var last = 0
            while (last != 0x0D0A0D0A) {
                val b = readByte()
                check(b >= 0) { "connection closed" }
                header.write(b)
                last = (last shl 8) or b
            }
            val text = header.toString("ISO-8859-1")
            val size = Regex("Content-Length: (\\d+)").find(text)?.groupValues?.get(1)?.toInt() ?: 0
            return text.lineSequence().first() to ByteArray(size) { readByte().toByte() }
        }

        fun tlv(path: String, vararg items: Pair<Int, ByteArray>) = Tlv8.decode(request("POST $path", Tlv8.encode(*items)).second)
    }

    private val controllerSeed = randomBytes(32)
    private val controllerId = "11111111-2222-3333-4444-555555555555".toByteArray()
    private val open = """{"characteristics":[{"aid":1,"iid":12,"value":0}]}""".toByteArray()

    private fun startSetup(c: Client, code: String): Pair<Map<Int, ByteArray>, TestSrpClient> {
        val m2 = c.tlv("/pair-setup", Tlv8.STATE to Tlv8.byte(1), Tlv8.METHOD to Tlv8.byte(0))
        val srp = TestSrpClient(code)
        val (a, m1) = srp.respond(m2[Tlv8.SALT]!!, m2[Tlv8.PUBLIC_KEY]!!)
        return c.tlv("/pair-setup", Tlv8.STATE to Tlv8.byte(3), Tlv8.PUBLIC_KEY to a, Tlv8.PROOF to m1) to srp
    }

    private fun finishSetup(c: Client, srp: TestSrpClient): Map<Int, ByteArray> {
        val k = srp.sessionKey
        val encKey = Hkdf.sha512(k, "Pair-Setup-Encrypt-Salt", "Pair-Setup-Encrypt-Info")
        val x = Hkdf.sha512(k, "Pair-Setup-Controller-Sign-Salt", "Pair-Setup-Controller-Sign-Info")
        val pk = Ed25519.publicKey(controllerSeed)
        val sub = Tlv8.encode(Tlv8.IDENTIFIER to controllerId, Tlv8.PUBLIC_KEY to pk,
            Tlv8.SIGNATURE to Ed25519.sign(controllerSeed, x + controllerId + pk))
        return c.tlv("/pair-setup", Tlv8.STATE to Tlv8.byte(5), Tlv8.ENCRYPTED_DATA to Aead.seal(encKey, Aead.nonce("PS-Msg05"), sub))
    }

    private fun verify(c: Client, id: ByteArray = controllerId, seed: ByteArray = controllerSeed): Map<Int, ByteArray> {
        val priv = randomBytes(32)
        val pub = X25519.publicKey(priv)
        val v2 = c.tlv("/pair-verify", Tlv8.STATE to Tlv8.byte(1), Tlv8.PUBLIC_KEY to pub)
        val accPub = v2[Tlv8.PUBLIC_KEY]!!
        val shared = X25519.scalarMult(priv, accPub)
        val sk = Hkdf.sha512(shared, "Pair-Verify-Encrypt-Salt", "Pair-Verify-Encrypt-Info")
        val sub = Tlv8.encode(Tlv8.IDENTIFIER to id, Tlv8.SIGNATURE to Ed25519.sign(seed, pub + id + accPub))
        val v4 = c.tlv("/pair-verify", Tlv8.STATE to Tlv8.byte(3), Tlv8.ENCRYPTED_DATA to Aead.seal(sk, Aead.nonce("PV-Msg03"), sub))
        if (v4[Tlv8.ERROR] == null) {
            c.writeKey = Hkdf.sha512(shared, "Control-Salt", "Control-Write-Encryption-Key")
            c.readKey = Hkdf.sha512(shared, "Control-Salt", "Control-Read-Encryption-Key")
        }
        return v4
    }

    private fun pair() {
        val c = Client()
        val (m4, srp) = startSetup(c, identity.setupCode)
        assertEquals(null, m4[Tlv8.ERROR])
        assertEquals(null, finishSetup(c, srp)[Tlv8.ERROR])
    }

    @Test fun anUnverifiedRequestCannotReadOrMoveTheDoor() {
        val c = Client()
        assertTrue(c.request("GET /accessories").first.contains("470"))
        assertTrue(c.request("PUT /characteristics", open).first.contains("470"))
        assertEquals(emptyList<Int>(), door.commands)
    }

    @Test fun anUnverifiedRequestIsLoggedAsOneShortLine() {
        val text = "text from the request body"
        // The content type rides in on the request line, because this client writes only Content-Length.
        Client().request("POST /x HTTP/1.1\r\nContent-Type: application/hap+json\r\nX-Pad: 1", "\n$text".toByteArray())
        assertTrue("the request was logged", logged.any { it.contains("POST /x") })
        assertTrue("without the body", logged.none { it.contains('\n') || it.contains("request body") })
        Client().request("GET /" + "y".repeat(4000))
        assertTrue("and cut short", logged.none { it.length > 200 })
    }

    @Test fun aHugeBodyIsRefusedBeforeItIsReadAndTheAgentKeepsServing() {
        assertTrue(Client().request("POST /pair-setup", length = 2_000_000_000L).first.contains("413"))
        assertTrue(Client().request("GET /accessories").first.contains("470"))
    }

    @Test fun silentStrangersCannotPileUp() {
        val first = socket()
        repeat(HapServer.MAX_UNVERIFIED) { socket() }
        assertEquals("the oldest was closed", -1, first.getInputStream().read())
        assertTrue(Client().request("GET /accessories").first.contains("470"))
    }

    @Test fun aSilentStrangerIsDroppedButAQuietHomeIsNot() {
        pair()
        val quick = HapServer(identity, door, "Door", "test", 0, {}, unverifiedTimeoutMs = 1_500) {}.also { it.start() }
        try {
            val home = Client(quick.boundPort)
            assertEquals(null, verify(home)[Tlv8.ERROR])
            val stranger = socket(quick.boundPort)
            assertEquals("the stranger was closed", -1, stranger.getInputStream().read())
            Thread.sleep(500)
            assertTrue("Home still has its connection", home.request("GET /characteristics?id=1.11").first.contains("200"))
        } finally {
            quick.stop()
        }
    }

    @Test fun aWrongSetupCodeCannotGoOnToPair() {
        val c = Client()
        val (m4, srp) = startSetup(c, "000-00-001")
        assertNotNull(m4[Tlv8.ERROR])
        assertNotNull(finishSetup(c, srp)[Tlv8.ERROR])
        assertTrue(!identity.isPaired)
    }

    @Test fun aSecondPairSetupIsRefused() {
        pair()
        val m2 = Client().tlv("/pair-setup", Tlv8.STATE to Tlv8.byte(1), Tlv8.METHOD to Tlv8.byte(0))
        assertNotNull(m2[Tlv8.ERROR])
    }

    @Test fun anUnknownControllerOrABadSignatureGetsNoSession() {
        pair()
        val stranger = Client()
        assertNotNull(verify(stranger, "stranger".toByteArray())[Tlv8.ERROR])
        assertTrue(stranger.request("PUT /characteristics", open).first.contains("470"))
        val forger = Client()
        assertNotNull(verify(forger, seed = randomBytes(32))[Tlv8.ERROR])
        assertTrue(forger.request("PUT /characteristics", open).first.contains("470"))
        assertEquals(emptyList<Int>(), door.commands)
    }

    @Test fun aTimedWriteWithTheWrongOrAnExpiredIdMovesNothing() {
        pair()
        val c = Client()
        assertEquals(null, verify(c)[Tlv8.ERROR])
        fun write(pid: Int) = """{"pid":$pid,"characteristics":[{"aid":1,"iid":12,"value":0}]}""".toByteArray()
        c.request("PUT /prepare", """{"pid":1,"ttl":5000}""".toByteArray())
        assertTrue(c.request("PUT /characteristics", write(2)).first.contains("207"))
        c.request("PUT /prepare", """{"pid":3,"ttl":1}""".toByteArray())
        Thread.sleep(50)
        assertTrue(c.request("PUT /characteristics", write(3)).first.contains("207"))
        assertEquals(emptyList<Int>(), door.commands)
        // The same write with a good id gets through, so it was the id that stopped the others.
        c.request("PUT /prepare", """{"pid":4,"ttl":60000}""".toByteArray())
        assertTrue(c.request("PUT /characteristics", write(4)).first.contains("204"))
        assertEquals(listOf(0), door.commands)
    }
}
