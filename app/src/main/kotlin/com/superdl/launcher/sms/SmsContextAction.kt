package com.superdl.launcher.sms

enum class SmsContextAction(val label: String) {
    READ("Üzenet felolvasása"),
    REPLY("Válasz küldése"),
    FORWARD("Üzenet továbbítása"),
    SAVE_SENDER("Feladó felvétele a címjegyzékbe"),
    CALL_SENDER("Feladó hívása"),
    SHOW_CODE("Kód mutatása egy látónak"),
    /**
     * EMLÉKEZTETÉS KÉSŐBBRE. Olyan üzenet, amivel most nem tudsz foglalkozni:
     * a „Függő üzeneteim" listára kerül, és a megadott időpontban szól.
     */
    REMIND_LATER("Emlékeztetés később"),
    DELETE("Üzenet törlése");

    companion object {
        private val sent = entries.filterNot { it == SAVE_SENDER || it == CALL_SENDER || it == SHOW_CODE }
        fun forFolder(folder: SmsFolder) = if (folder == SmsFolder.INBOX) entries else sent
    }
}