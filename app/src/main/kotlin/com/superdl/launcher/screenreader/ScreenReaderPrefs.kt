package com.superdl.launcher.screenreader

import android.content.Context

/**
 * A SuperDL képernyőolvasó beállításai és BIZTONSÁGI RETESZE.
 *
 * A képernyőolvasó a telefon egészének érintés-kezelését befolyásolja, ezért
 * kell egy hely, ahonnan EGY MOZDULATTAL leállítható, ha bármi rosszul sülne el.
 *
 * Három szint van:
 *  1. enabled          — a felhasználó ki/be kapcsolója (menüből)
 *  2. emergencyDisable — VÉSZLEÁLLÍTÁS: ha ez be van kapcsolva, a szolgáltatás
 *                        semmit nem csinál, akkor sem, ha a rendszerben
 *                        engedélyezve van.
 *  3. failureCount     — hibaszámláló: több egymást követő hiba után magától
 *                        vészleállítás lép életbe.
 */
object ScreenReaderPrefs {

    const val TAG = "SDL_SCREENREADER"

    private const val PREFS = "superdl_screenreader"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_EMERGENCY = "emergency_disable"
    private const val KEY_FAILURES = "failure_count"
    private const val KEY_RATE = "beszed_sebesseg"
    private const val KEY_GESTURE_PROFILE = "gesture_profile"
    private const val CUSTOM_PREFIX = "custom:"

    internal fun selectedGestureProfileKey(context: Context): String =
        prefs(context).getString(KEY_GESTURE_PROFILE, null) ?: "SUPER_DL"

    internal fun activeCustomId(context: Context): String? {
        val saved = prefs(context).getString(KEY_GESTURE_PROFILE, null) ?: return null
        return saved.removePrefix(CUSTOM_PREFIX).takeIf { saved.startsWith(CUSTOM_PREFIX) }
    }

    /**
     * Az üres profilnak nincs mintája. Az érintést a TalkBack héj veszi át,
     * hogy a kész söprések és koppintások mind megérkezzenek, de a gyári
     * jelentésük nem fut le.
     */
    internal fun shellFor(base: String?): ScreenReaderGestureProfile? = when (base) {
        GestureVocabulary.EMPTY ->
            if (android.os.Build.VERSION.SDK_INT >= 30) ScreenReaderGestureProfile.TALKBACK
            else ScreenReaderGestureProfile.SUPER_DL
        else -> ScreenReaderGestureProfile.entries.firstOrNull { it.name == base }
    }

    internal fun gestureProfile(context: Context): ScreenReaderGestureProfile {
        val customId = activeCustomId(context)
        if (customId != null) {
            val base = CustomGestureProfileStore.get(context, customId)?.base
            val shell = shellFor(base)
            return if (shell != null && shell in supportedGestureProfiles()) shell
            else ScreenReaderGestureProfile.SUPER_DL
        }
        val saved = prefs(context).getString(KEY_GESTURE_PROFILE, null)
        return supportedGestureProfiles().firstOrNull { it.name == saved }
            ?: ScreenReaderGestureProfile.SUPER_DL
    }

    internal fun cycleGestureProfile(context: Context): ScreenReaderGestureProfile {
        val profiles = supportedGestureProfiles()
        val next = profiles[(profiles.indexOf(gestureProfile(context)) + 1) % profiles.size]
        prefs(context).edit().putString(KEY_GESTURE_PROFILE, next.name).apply()
        return next
    }

    internal fun selectGestureProfile(context: Context, profile: ScreenReaderGestureProfile): Boolean {
        if (profile !in supportedGestureProfiles()) return false
        prefs(context).edit().putString(KEY_GESTURE_PROFILE, profile.name).apply()
        CustomGestureProfileStore.clearPending(context)
        CustomGestureProfileStore.clearPractice(context)
        return true
    }

    internal fun selectCustomGestureProfile(context: Context, id: String): Boolean {
        val profile = CustomGestureProfileStore.get(context, id) ?: return false
        val base = shellFor(profile.base) ?: return false
        if (base !in supportedGestureProfiles()) return false
        prefs(context).edit().putString(KEY_GESTURE_PROFILE, CUSTOM_PREFIX + id).apply()
        CustomGestureProfileStore.clearPending(context)
        return true
    }

    private fun supportedGestureProfiles(): List<ScreenReaderGestureProfile> =
        when {
            android.os.Build.VERSION.SDK_INT >= 31 -> ScreenReaderGestureProfile.entries
            android.os.Build.VERSION.SDK_INT >= 30 ->
                listOf(ScreenReaderGestureProfile.SUPER_DL, ScreenReaderGestureProfile.TALKBACK)
            else -> listOf(ScreenReaderGestureProfile.SUPER_DL)
        }

    /** Ennyi egymást követő hiba után magától leáll. */
    private const val MAX_FAILURES = 3

    /**
     * DIRECT BOOT — EZ A FÜGGVÉNY SOHA NEM DOBHAT KIVÉTELT.
     *
     * Az első feloldásig a szokásos beállítás-tároló TITKOSÍTVA van, és a
     * getSharedPreferences() ilyenkor IllegalStateException-t dob:
     * "SharedPreferences in credential encrypted storage are not available
     * until after user is unlocked".
     *
     * Ez élesben végzetes volt. Bekapcsolás után a rendszer elindította a
     * képernyőolvasó szolgáltatást, a TtsManager (beszédmotor híján) hibázott,
     * a hibakezelő reportFailure()-t hívott — az pedig ITT omlott össze.
     * A kivétel megölte az EGÉSZ folyamatot, és vele együtt a MÁSIK kisegítő
     * szolgáltatást, a PIN segédet is. Két összeomlás után az Android fél
     * órára elhalasztotta az újraindítást, tehát a telefon feloldásáig a
     * SuperDL egyetlen része sem élt.
     *
     * Vagyis: a BIZTONSÁGI HÁLÓ ölte meg a programot, pont ott, ahol a
     * felhasználónak a legnagyobb szüksége lett volna rá.
     *
     * Ezért titkosított fázisban az ESZKÖZ-VÉDETT tárolót használjuk — az
     * feloldás előtt is olvasható és írható.
     */
    private fun deviceContext(context: Context): Context = try {
        context.applicationContext.createDeviceProtectedStorageContext()
            ?: context.applicationContext
    } catch (_: Exception) {
        context.applicationContext
    }

    private fun isUnlocked(context: Context): Boolean = try {
        val um = context.getSystemService(Context.USER_SERVICE) as android.os.UserManager
        um.isUserUnlocked
    } catch (_: Exception) {
        true
    }

    /**
     * A KÉPERNYŐOLVASÓ SAJÁT BESZÉDSEBESSÉGE.
     *
     * A HIBA, AMIT EZ JAVÍT (Alph, 2026-09-10): „a képernyőolvasó hangja külön
     * nem állítható. Az valamiért fölvesz egy automatikus sebességet, és az nem
     * gyorsítható, lassítható."
     *
     * Két oka volt, és mind a kettő valódi:
     *
     * 1. A szolgáltatás beszédmotorja a PROGRAM általános tempóját olvasta ki
     *    — de CSAK EGYSZER, indításkor. A képernyőolvasó szolgáltatás a
     *    bekapcsolástól a telefon újraindításáig él, tehát ami tempóval
     *    elindult, azzal is maradt. Aki utána átállította a SuperDL
     *    beszédsebességét, az a menüben hallotta a változást, a
     *    képernyőolvasóban nem. Kívülről ez pontosan úgy néz ki, mintha a
     *    program „fölvett volna egy automatikus sebességet".
     *
     * 2. Nem is volt hova állítani: a képernyőolvasónak nem volt saját tempója.
     *    Márpedig kell neki: a menüt lassabban akarja hallani az ember, mint
     *    egy idegen alkalmazás gyors átfutását — vagy épp fordítva.
     *
     * Ezért mostantól SAJÁT beállítás, és a szolgáltatás minden megszólalás
     * előtt ránéz. Így a változás azonnal hallatszik, nem a következő
     * újraindításkor.
     */
    fun speechRate(context: Context): Float = try {
        prefs(context).getFloat(KEY_RATE, 1.0f).coerceIn(0.5f, 3.0f)
    } catch (_: Exception) {
        1.0f
    }

    fun setSpeechRate(context: Context, rate: Float) {
        val ertek = rate.coerceIn(0.5f, 3.0f)
        writeBoth(context) { it.putFloat(KEY_RATE, ertek) }
    }

    private fun prefs(context: Context): android.content.SharedPreferences {
        val app = context.applicationContext
        if (!isUnlocked(app)) {
            // Titkosított fázis: meg se próbáljuk a szokásos tárolót.
            try {
                return deviceContext(app).getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            } catch (_: Exception) {
            }
        }
        return try {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        } catch (_: Exception) {
            // Öv és nadrágtartó: ha az isUserUnlocked() tévedne, itt még
            // mindig nem omlunk össze.
            deviceContext(app).getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }
    }

    /**
     * A BIZTONSÁGI KAPCSOLÓKAT mindkét tárolóba írjuk, hogy a következő
     * bekapcsoláskor — még a feloldás előtt — is a helyes értéket lássuk.
     * A többi beállítás (tempó, betűzés, alkalmazásonkénti mód) titkosított
     * fázisban úgysem számít, azoknál az alapérték is jó.
     */
    private fun writeBoth(context: Context, block: (android.content.SharedPreferences.Editor) -> Unit) {
        val app = context.applicationContext
        try {
            val e = deviceContext(app).getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            block(e)
            e.apply()
        } catch (_: Exception) {
        }
        try {
            val e = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            block(e)
            e.apply()
        } catch (_: Exception) {
        }
    }

    // ── Fő kapcsoló ─────────────────────────────────────────────────────────

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false) && !isEmergencyDisabled(context)

    fun setEnabled(context: Context, on: Boolean) {
        writeBoth(context) { it.putBoolean(KEY_ENABLED, on) }
        // Kézi bekapcsoláskor a vészleállítást és a hibaszámlálót nullázzuk:
        // a felhasználó tudatosan újra megpróbálja.
        if (on) clearEmergency(context)
    }

    // ── A KÉT KAPCSOLÓ PROBLÉMÁJA ───────────────────────────────────────────
    //
    // A HIBA, AMIT EZ JAVÍT (Kiss István levele, 2026-09):
    // „nem tudom beállítani rendesen a képernyőolvasót".
    //
    // Két kapcsoló van, és EZ SEHOL NEM DERÜLT KI:
    //  1. a rendszer kisegítő szolgáltatás kapcsolója,
    //  2. ez a belső főkapcsoló — ami ALAPBÓL KI volt kapcsolva.
    //
    // A beállítás-varázsló csak az ELSŐT nézte, tehát kimondta, hogy „megvan",
    // miközben az olvasó néma maradt. A felhasználó jól csinált mindent, és a
    // program hazudott neki. Ez a program ötödik visszatérő bűne: tudta, hogy
    // baj van, és nem mondta meg.
    //
    // A JAVÍTÁS: aki bekapcsolja a rendszerben a szolgáltatást, annak a belső
    // kapcsoló MAGÁTÓL bekapcsol — de csak EGYSZER, és csak akkor, ha a
    // felhasználó soha nem állította kézzel. Aki kézzel kikapcsolta,
    // annak a döntését tiszteletben tartjuk: nem kapcsoljuk vissza a háta
    // mögött újraindításkor.
    private const val KEY_TOUCHED = "fokapcsolo_kezzel_allitva"

    /** A menü kapcsolója ezt hívja: ettől lesz a döntés „kézi". */
    fun setEnabledByUser(context: Context, on: Boolean) {
        writeBoth(context) { it.putBoolean(KEY_TOUCHED, true) }
        setEnabled(context, on)
    }

    /**
     * A szolgáltatás indulásakor egyszer bekapcsolja a főkapcsolót.
     * Igazzal tér vissza, ha most tényleg bekapcsolt valamit.
     */
    fun autoEnableOnFirstService(context: Context): Boolean {
        return try {
            val p = prefs(context)
            if (p.getBoolean(KEY_TOUCHED, false)) return false
            // Csak ha a kapcsolóhoz MÉG SOHA senki nem nyúlt. Ha már van
            // értéke (akár ki, akár be), az egy korábbi döntés — lásd lent.
            if (p.contains(KEY_ENABLED)) return false
            if (isEmergencyDisabled(context)) return false
            setEnabled(context, true)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * A FELHASZNÁLÓ KIKAPCSOLTA-E.
     *
     * A HIBA, AMIT EZ JAVÍT (Alph, 2026-09-25): „kikapcsoltam a Beállítások,
     * Haladó és technikai, Képernyőolvasó pontban, de amint külső appba
     * értem, visszakapcsolt." Külső alkalmazás indításakor a program eddig
     * GONDOLKODÁS NÉLKÜL bekapcsolta az olvasót — pedig a saját megjegyzése
     * is azt írta, hogy aki a saját megszokott olvasóját használja, az ki
     * tudja kapcsolni. Nem tudta: a döntését a következő indítás felülírta.
     *
     * A kikapcsolt állapotba a felhasználó keze viszi a kapcsolót — a
     * program maga csak BEkapcsol. (A vészleállítás is kikapcsolja, de az
     * mellé a saját jelzőjét is felteszi, és olyankor amúgy sem kapcsolunk
     * vissza semmit.) Ezért ha a kapcsolónak VAN értéke, és az hamis, az a
     * felhasználó döntése — akkor is, ha még a régi változatban hozta meg.
     */
    fun isTurnedOffByUser(context: Context): Boolean = try {
        val p = prefs(context)
        p.getBoolean(KEY_TOUCHED, false) && !p.getBoolean(KEY_ENABLED, false) ||
            p.contains(KEY_ENABLED) && !p.getBoolean(KEY_ENABLED, false)
    } catch (_: Exception) {
        false
    }

    // ── Vészleállítás (a "biztonsági retesz") ───────────────────────────────

    fun isEmergencyDisabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_EMERGENCY, false)

    /**
     * Azonnali leállítás. Ezt hívja a menü vészkapcsolója, és ezt hívja a
     * szolgáltatás is, ha sorozatos hibába fut.
     */
    fun emergencyStop(context: Context, reason: String) {
        android.util.Log.w(TAG, "VESZLEALLITAS: $reason")
        writeBoth(context) {
            it.putBoolean(KEY_EMERGENCY, true)
            it.putBoolean(KEY_ENABLED, false)
        }
    }

    fun clearEmergency(context: Context) {
        writeBoth(context) {
            it.putBoolean(KEY_EMERGENCY, false)
            it.putInt(KEY_FAILURES, 0)
        }
    }

    // ── Hibaszámláló ────────────────────────────────────────────────────────

    /** Hiba történt. Ha túl sok egymás után, magától vészleállítás jön. */
    fun reportFailure(context: Context, reason: String) {
        // TITKOSÍTOTT FÁZISBAN NEM SZÁMOLUNK. Feloldás előtt a beszédmotor
        // eleve nem érhető el, tehát a hiba VÁRHATÓ, nem meghibásodás. Ha
        // beleszámítanánk, három bekapcsolás után a vészleállítás magától
        // kikapcsolná a képernyőolvasót — pont annál, aki minden reggel
        // újraindítja a telefonját.
        if (!isUnlocked(context)) {
            android.util.Log.w(TAG, "Hiba (titkositott fazis, nem szamit bele): $reason")
            return
        }
        val next = try {
            val n = prefs(context).getInt(KEY_FAILURES, 0) + 1
            prefs(context).edit().putInt(KEY_FAILURES, n).apply()
            n
        } catch (e: Exception) {
            android.util.Log.w(TAG, "hibaszamlalo iras hiba: ${e.message}")
            return
        }
        android.util.Log.w(TAG, "Hiba ($next/$MAX_FAILURES): $reason")
        if (next >= MAX_FAILURES) {
            emergencyStop(context, "tul sok egymast koveto hiba")
        }
    }

    /** Sikeres működés — a hibaszámláló nullázódik. */
    fun reportSuccess(context: Context) {
        if (prefs(context).getInt(KEY_FAILURES, 0) != 0) {
            prefs(context).edit().putInt(KEY_FAILURES, 0).apply()
        }
    }

    fun speakStatus(context: Context): String = when {
        isEmergencyDisabled(context) ->
            "A képernyőolvasó vészleállítás alatt van. A bekapcsolással újraindíthatod."
        prefs(context).getBoolean(KEY_ENABLED, false) ->
            "A képernyőolvasó bekapcsolva. Csak külső alkalmazásokban működik."
        else ->
            "A képernyőolvasó kikapcsolva."
    }

    // ── OLVASÁSI BEÁLLÍTÁSOK ────────────────────────────────────────────────

    private const val KEY_COUNTER = "speak_counter"
    private const val KEY_PHONETIC = "phonetic_alphabet"

    /**
     * Bemondja-e a pozíciót ("3 / 47") minden elemnél.
     * Tanuláskor hasznos, gyakorlott használatnál viszont lassít — ezért
     * kikapcsolható.
     */
    fun isSpeakCounter(context: Context): Boolean =
        prefs(context).getBoolean(KEY_COUNTER, true)

    fun toggleSpeakCounter(context: Context): Boolean {
        val next = !isSpeakCounter(context)
        prefs(context).edit().putBoolean(KEY_COUNTER, next).apply()
        return next
    }

    /**
     * Betűnkénti olvasásnál a betűző ábécét használja ("Aladár, Béla, Cecil").
     * Kódoknál, rendszámoknál életmentő, egyébként lassít — ezért választható.
     */
    fun isPhonetic(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PHONETIC, false)

    fun togglePhonetic(context: Context): Boolean {
        val next = !isPhonetic(context)
        prefs(context).edit().putBoolean(KEY_PHONETIC, next).apply()
        return next
    }

    // ── ALKALMAZÁSONKÉNT MEGJEGYZETT BEÁLLÍTÁS ──────────────────────────────

    /**
     * Minden alkalmazáshoz KÜLÖN megjegyezzük, milyen módban és milyen
     * részletességgel olvastál benne utoljára.
     *
     * MIÉRT HASZNOS: a böngészőben jellemzően "címsorok" módban akarsz
     * tájékozódni, a beállításokban "minden elem", egy üzenetküldőben pedig
     * "szöveg". Enélkül minden belépéskor újra át kellene állítanod.
     */
    fun saveAppMode(context: Context, packageName: String, mode: String, granularity: String) {
        prefs(context).edit()
            .putString("mode_$packageName", mode)
            .putString("gran_$packageName", granularity)
            .apply()
    }

    fun loadAppMode(context: Context, packageName: String): Pair<String?, String?> {
        val p = prefs(context)
        return p.getString("mode_$packageName", null) to p.getString("gran_$packageName", null)
    }

    // ── AUTOMATIKUS FELOLVASÁS ÚJ KÉPERNYŐNÉL ──────────────────────────────

    private const val KEY_AUTO_READ = "auto_read_screen"

    /**
     * Új képernyőre lépve magától elmondja a képernyő címét és az első pár
     * elemet — így nem kell "vakon" tapogatózni, hogy hova kerültél.
     */
    fun isAutoRead(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_READ, true)

    fun toggleAutoRead(context: Context): Boolean {
        val next = !isAutoRead(context)
        prefs(context).edit().putBoolean(KEY_AUTO_READ, next).apply()
        return next
    }

    // ── ÉRTESÍTÉSEK BEMONDÁSA ───────────────────────────────────────────────

    private const val KEY_ANNOUNCE_NOTIF = "announce_notifications"

    /**
     * Bemondja-e az ÉRKEZŐ értesítéseket más alkalmazásban.
     * Alapból BE: enélkül egy üzenet vagy emlékeztető észrevétlen maradna,
     * amit egy látó felhasználó egy pillantással látna.
     */
    fun isAnnounceNotifications(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ANNOUNCE_NOTIF, true)

    fun toggleAnnounceNotifications(context: Context): Boolean {
        val next = !isAnnounceNotifications(context)
        prefs(context).edit().putBoolean(KEY_ANNOUNCE_NOTIF, next).apply()
        return next
    }

    // ── FELDERÍTÉS ÉRINTÉSSEL ───────────────────────────────────────────────

    private const val KEY_TOUCH_EXPLORE = "touch_explore"

    /**
     * Engedélyezett-e a tapintásos felderítés.
     *
     * ALAPBÓL BE. Csak akkor indul, ha három másodpercig egy helyben tartod
     * az ujjad — véletlenül tehát nem kapcsol be. Aki mégsem szeretné (mert
     * zavarja, vagy remeg a keze), kikapcsolhatja.
     */
    fun isTouchExploreEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TOUCH_EXPLORE, true)

    fun toggleTouchExplore(context: Context): Boolean {
        val next = !isTouchExploreEnabled(context)
        prefs(context).edit().putBoolean(KEY_TOUCH_EXPLORE, next).apply()
        return next
    }

    // ── A FELDERÍTÉS INDÍTÁSI IDEJE ─────────────────────────────────────────

    private const val KEY_EXPLORE_HOLD = "touch_explore_hold_ms"

    /**
     * Mennyi ideig kell egy helyben tartani az ujjat, hogy induljon a
     * felderítés.
     *
     * MIÉRT ÁLLÍTHATÓ: nagyon eltérő igények vannak. Aki gyakorlott, annak a
     * három másodperc örökkévalóság — naponta sokszor várna feleslegesen.
     * Akinek viszont remeg a keze vagy lassabban mozog, annál az egy
     * másodperc VÉLETLENÜL is összejön, és állandóan bekapcsolna.
     *
     * ALAPBÓL HÁROM: ez a biztonságos alap, mert véletlenül nem indul el.
     */
    fun getExploreHoldMs(context: Context): Long =
        prefs(context).getLong(KEY_EXPLORE_HOLD, 3_000L)

    /** Léptetés: 3 másodperc, 2, 1, majd újra 3. */
    fun cycleExploreHold(context: Context): Long {
        val next = when (getExploreHoldMs(context)) {
            3_000L -> 2_000L
            2_000L -> 1_000L
            else -> 3_000L
        }
        prefs(context).edit().putLong(KEY_EXPLORE_HOLD, next).apply()
        return next
    }

    // ── HANGTÉRKÉP: MELYIK HANGNYELV ────────────────────────────────────────

    private const val KEY_SCREEN_MAP_STYLE = "screen_map_style"

    /**
     * MIÉRT ÁLLÍTHATÓ, ÉS MIÉRT NÉGY:
     *
     * Ez az egyetlen olyan funkció, aminél előre NEM tudható, hogy jó lesz-e.
     * Nem logika kérdése, hanem HALLÁSÉLMÉNYÉ — papíron nem dől el. Ezért nem
     * egy megoldást építünk, hanem négyet, és a fül dönt.
     *
     * A négy változat két kérdést jár körül:
     *   - Szerkezetet halljunk vagy leltárt? (Csoportos kontra Pásztázó)
     *   - Segít-e a beszéd, vagy csak lassít? (Beszédes kontra a többi)
     *
     * Ha kiderül, melyik a nyertes, a többi kikerülhet — de amíg nincs
     * kipróbálva, egyik sem "az igazi".
     */
    fun getScreenMapStyle(context: Context): Int =
        prefs(context).getInt(KEY_SCREEN_MAP_STYLE, 0).coerceIn(0, 3)

    fun cycleScreenMapStyle(context: Context): Int {
        val next = (getScreenMapStyle(context) + 1) % 4
        prefs(context).edit().putInt(KEY_SCREEN_MAP_STYLE, next).apply()
        return next
    }

    // ── HANGTÉRKÉP: A TEMPÓ ─────────────────────────────────────────────────

    private const val KEY_SCREEN_MAP_TEMPO = "screen_map_tempo"

    /**
     * A hangtérkép tempója: 0 = nyugodt, 1 = normál, 2 = gyors.
     *
     * MIÉRT LETT EBBŐL BEÁLLÍTÁS: az első próba visszajelzése az volt, hogy
     * "nagyon gyorsan ledarálja". Ez nem hangnyelv-kérdés — mind a négy nyelv
     * ugyanattól lesz olvashatatlan. És nem is egyszerűen "lassítani kell":
     * aki már megszokta, annak a lassú fárasztó lesz, mert naponta sokszor
     * használja.
     *
     * ALAPBÓL NYUGODT. Egy új dolgot előbb meg kell tudni hallani; sietni
     * csak azután érdemes, ha már érted, mit hallasz. A gyorsítás egy
     * menüpont, a meg nem értett hangkép viszont elveszett funkció.
     */
    fun getScreenMapTempo(context: Context): Int =
        prefs(context).getInt(KEY_SCREEN_MAP_TEMPO, 0).coerceIn(0, 2)

    fun cycleScreenMapTempo(context: Context): Int {
        val next = (getScreenMapTempo(context) + 1) % 3
        prefs(context).edit().putInt(KEY_SCREEN_MAP_TEMPO, next).apply()
        return next
    }
}
