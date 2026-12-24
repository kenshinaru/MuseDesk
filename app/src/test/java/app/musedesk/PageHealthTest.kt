package app.musedesk

import app.musedesk.web.ConsoleNoise
import app.musedesk.web.PageHealth
import app.musedesk.web.PageHealth.Verdict
import app.musedesk.web.UserAgents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageHealthTest {
    private val phone = PageHealth(viewportWidth = 412, viewportHeight = 780)

    @Test fun zeroHeightViewportIsBlankEvenWithText() {
        val page = phone.copy(viewportHeight = 0, textLength = 900, visibleContent = 5)
        assertEquals(Verdict.BLANK, page.verdict)
    }

    @Test fun verdictFollowsVisibleContent() {
        assertEquals(Verdict.BLANK, phone.copy(textLength = 900).verdict)
        assertEquals(Verdict.STUCK, phone.copy(visibleMedia = 1).verdict)
        assertEquals(Verdict.OK, phone.copy(visibleContent = 3).verdict)
        assertEquals(Verdict.OK, phone.copy(hasComposer = true).verdict)
    }

    @Test fun parsesDoubleEncodedJson() {
        val raw = "\"{\\\"readyState\\\":\\\"complete\\\",\\\"viewportHeight\\\":780}\""
        assertEquals(780, PageHealth.parse(raw)?.viewportHeight)
        assertNull(PageHealth.parse("null"))
        assertNull(PageHealth.parse("{}"))
    }

    @Test fun adNoiseIsDropped() {
        assertTrue(ConsoleNoise.isNoise(
            "Connecting to 'https://www.google.co.id/pagead/1p-user-list' violates CSP"))
        assertFalse(ConsoleNoise.isNoise("Uncaught TypeError: x is not a function"))
        val errors = (1..8).fold(emptyList<String>()) { all, n -> ConsoleNoise.append(all, "e$n") }
        assertEquals(listOf("e4", "e5", "e6", "e7", "e8"), errors)
    }

    @Test fun userAgentsFollowInstalledWebView() {
        val ua = "Mozilla/5.0 (Linux; Android 14; SM-A546E Build/X; wv) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Version/4.0 Chrome/143.0.7499.10 Mobile Safari/537.36"
        assertTrue(UserAgents.desktop(ua).contains("Windows NT 10.0") &&
            UserAgents.desktop(ua).contains("Chrome/143.0.0.0"))
        assertFalse(UserAgents.mobile(ua).contains("wv") || UserAgents.mobile(ua).contains("Version/"))
    }
}
