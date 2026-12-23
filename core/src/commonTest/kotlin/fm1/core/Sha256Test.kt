package fm1.core

import kotlin.test.*

class Sha256Test {
    @Test fun knownAnswers() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", sha256Hex(ByteArray(0)))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha256Hex("abc".encodeToByteArray()))
        assertEquals("cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0", sha256Hex(ByteArray(1_000_000) { 'a'.code.toByte() }))
        // around the block's edges, where padding goes wrong; the answers are the JVM's
        assertEquals("9f4390f8d30c2dd92ec9f095b65e2b9ae9b0a925a5258e241c9f1e910f734318", sha256Hex(ByteArray(55) { 'a'.code.toByte() }))
        assertEquals("b35439a4ac6f0948b6d6f9e3c6af0f5f590ce20f1bde7090ef7970686ec6738a", sha256Hex(ByteArray(56) { 'a'.code.toByte() }))
        assertEquals("ffe054fe7ae0cb6dc65c3af9b61d5209f439851db43d0ba5997337df154668eb", sha256Hex(ByteArray(64) { 'a'.code.toByte() }))
    }
    @Test fun percentEncodesLikeAnUrl() { assertEquals("v1.0%2B2%20%C3%A9~", percent("v1.0+2 é~")) }
}
