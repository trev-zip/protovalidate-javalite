package zip.trev.llc.protovalidatejavalite

import kotlin.test.Test
import kotlin.test.assertEquals

class HelloTest {
    @Test
    fun returnsGreeting() {
        assertEquals("Hello, world!", hello("world"))
    }
}
