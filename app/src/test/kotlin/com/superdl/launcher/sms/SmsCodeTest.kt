package com.superdl.launcher.sms

import org.junit.Assert.*
import org.junit.Test

class SmsCodeTest {
    @Test fun codes() {
        assertEquals(listOf("0012", "Ab4-9", "003 045", "TeSt!"),
            SmsCode.find("Kód: 0012. Nyitókód: Ab4-9, jelszó: 003 045. Feloldó jelszó: TeSt!"))
        assertEquals(listOf("000421"), SmsCode.find("Az ellenőrző kódod 000421. 5 percig érvényes."))
        assertEquals(listOf("AZUL"), SmsCode.find("PIN-kód: AZUL"))
        assertEquals(listOf("1234"), SmsCode.find("Your verification code is 1234."))
        assertTrue(SmsCode.find("Hívj: 1234567. A kód lejár 10 perc múlva.").isEmpty())
    }
    @Test fun phone() {
        assertNull(SmsCode.number("BANK123"))
        assertNull(SmsCode.number("*123#"))
        assertEquals("+36301234567", SmsCode.number("+36 (30) 123-4567"))
    }
    @Test fun menus() {
        assertTrue(SmsContextAction.SHOW_CODE in SmsContextAction.forFolder(SmsFolder.INBOX))
        assertFalse(SmsContextAction.CALL_SENDER in SmsContextAction.forFolder(SmsFolder.SENT))
        assertEquals(SmsContextAction.DELETE, SmsContextAction.forFolder(SmsFolder.SENT).last())
    }
}
