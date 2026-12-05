package app.routecardwidget

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class LicenceTest {
    /** The in-app GPL text is a copy of the repository's LICENSE. */
    @Test
    fun inAppLicenceMatchesRepository() {
        assertEquals(File("../LICENSE").readText(), File("src/main/res/raw/gpl_3_0.txt").readText())
    }
}
