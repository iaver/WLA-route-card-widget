package app.routecardwidget.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenShapeTest {
    @Test
    fun acceptsJwtsAndRejectsJunk() {
        assertTrue(isTokenShaped("eyJhbGciOiJIUzI1NiJ9.eyJpc3MiOiJhYmMifQ.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c"))
        assertFalse(isTokenShaped("short"))
        assertFalse(isTokenShaped("eyJhbGciOiJIUzI1NiJ9.eyJpc3Mi\nOiJhYmMifQ.abc"))
        assertFalse(isTokenShaped("Bearer eyJhbGciOiJIUzI1NiJ9.eyJpc3MiOiJhYmMifQ.abc"))
    }
}
