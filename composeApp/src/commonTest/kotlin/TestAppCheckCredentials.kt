import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.test.runTest
import org.escalaralcoiaicomtat.app.network.AppCheckCredentials

class TestAppCheckCredentials {
    private val time = TestTimeSource()

    @Test
    fun test_token() = runTest {
        val credentials = AppCheckCredentials(time) { "token" }

        assertEquals("X-Firebase-AppCheck" to "token", credentials.header())
    }

    @Test
    fun test_waitsAfterFailing() = runTest {
        var attempts = 0
        val credentials = AppCheckCredentials(time) { attempts++; error("Not available") }

        assertNull(credentials.header())
        time += 30.seconds
        assertNull(credentials.header())
        assertEquals(1, attempts)

        time += 1.minutes
        credentials.header()
        assertEquals(2, attempts)
    }

    @Test
    fun test_timeout() = runTest {
        val credentials = AppCheckCredentials(time) { kotlinx.coroutines.awaitCancellation() }

        assertNull(credentials.header())
    }

    @Test
    fun test_limitsForcedRefreshes() = runTest {
        val forced = mutableListOf<Boolean>()
        val credentials = AppCheckCredentials(time) { forced += it; "token" }

        credentials.header()
        credentials.invalidate()
        credentials.header()
        credentials.invalidate()
        credentials.header()
        time += 6.minutes
        credentials.invalidate()
        credentials.header()

        assertContentEquals(listOf(false, true, false, true), forced)
    }
}
