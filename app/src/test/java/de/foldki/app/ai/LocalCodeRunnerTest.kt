package de.foldki.app.ai
import org.junit.Assert.*
import org.junit.Test

class LocalCodeRunnerTest {
    @Test fun extractsOnlyJavaScriptFence() {
        val fence = "\u0060\u0060\u0060"
        assertEquals("console.log(2 ** 3)\n", LocalCodeRunner.extract(fence + "javascript\nconsole.log(2 ** 3)\n" + fence))
        assertNull(LocalCodeRunner.extract(fence + "python\nprint(8)\n" + fence))
    }
    @Test fun checksExecutionIntent() {
        assertTrue(LocalCodeRunner.requested("Korrigiere JavaScript und gib das Ergebnis an"))
        assertFalse(LocalCodeRunner.requested("Erkläre JavaScript"))
    }
}
