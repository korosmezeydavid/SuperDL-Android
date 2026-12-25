package com.superdl.launcher.screenreader

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.superdl.launcher.tts.TtsManager

/**
 * SUPERDL KÉPERNYŐOLVASÓ — kezdeti változat.
 *
 * Célja, hogy a megszokott NÉGY GESZTUSSAL a KÜLSŐ alkalmazások is kezelhetők
 * legyenek: fel-le lépkedés az elemeken felolvasással, jobbra aktiválás,
 * balra vissza.
 *
 * KÉT FONTOS ELV:
 *
 * 1. CSAK KÜLSŐ ALKALMAZÁSBAN AKTÍV.
 *    A SuperDL saját felületén kikapcsol, hogy ne ütközzön a launcher saját
 *    beszédével és gesztusaival. Ezt az előtérben lévő csomagnév alapján
 *    döntjük el, és a rendszer érintés-kezelését is ennek megfelelően kérjük
 *    vagy engedjük el.
 *
 * 2. BIZTONSÁGI RETESZ.
 *    Minden művelet a ScreenReaderPrefs kapcsolóitól függ. Hiba esetén a
 *    hibaszámláló nő, és sorozatos hiba után a szolgáltatás MAGÁTÓL leáll
 *    (vészleállítás), hogy semmiképp ne tegye használhatatlanná a telefont.
 */
class ScreenReaderService : AccessibilityService() {

    private var tts: TtsManager? = null
    private var sounds: ScreenReaderSounds? = null
    private var voiceInput: com.superdl.launcher.voice.VoiceInput? = null
    private var imageReader: ScreenReaderImageReader? = null
    private var edgeInput: VoiceOverEdgeInput? = null
    private var voiceOverTouch: VoiceOverTouch? = null
    private var screenCurtain: android.view.View? = null
    private var talkBackPassArmed = false
    private var talkBackPassStarted = false
    private val expireTalkBackPass = Runnable { clearTalkBackPass() }
    private var lastVoiceOverTouchIndex = -1
    private var imageReadRequest = 0
    private data class ReaderWindow(val packageName: String, val id: Int, val title: String)

    private data class ReadingBookmark(
        val window: ReaderWindow,
        val node: AccessibilityNodeInfo,
        val anchor: FocusAnchor,
        val label: String
    )
    private val readingBookmarks = ArrayDeque<ReadingBookmark>()
    private var bookmarkJumpGeneration = 0
    private var rotorScrollGeneration = 0
    private var readerWindow: ReaderWindow? = null
    private val windowPositions = LinkedHashMap<ReaderWindow, FocusAnchor>(32, 0.75f, true)
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var nodes: List<AccessibilityNodeInfo> = emptyList()
    private var index = 0
    private var touchModeActive = false
    private var appliedGestureProfile = ScreenReaderGestureProfile.SUPER_DL
    private var appliedGestureKey: String? = null
    private var currentPackage: String? = null

    /** Frissíteni kell-e az elemlistát a következő gesztusnál. */
    private var nodesStale = false

    /** Szünetel-e az olvasó, mert billentyűzet van a képernyőn. */
    private var keyboardSuspended = false
    private val keyboardPassRegion = android.graphics.Region()
    private var activeKeyboardPackage: String? = null
    private val exploreKeyboard: Boolean
        get() = activeKeyboardPackage == "com.google.android.inputmethod.latin"
    private var lastKeyboardKey: AccessibilityNodeInfo? = null
    private val edgePassRegion = android.graphics.Region()
    private val fallbackTapRegion = android.graphics.Region()
    private val fallbackTapSession = FallbackTapSession()
    private var editorWindowId: Int? = null

    /**
     * IDEIGLENES ÜZEMMÓDOK — amikor a fel-le söprés MÁST jelent.
     *
     * A képernyőolvasó nyelvtana végig ugyanaz: fel-le lépked, jobbra
     * elfogad, balra kilép. Két helyzetben viszont a fel-le nem lépkedés,
     * hanem ÁLLÍTÁS — a beszédsebességnél és a csúszkáknál. Ezért kell egy
     * állapot, ami megmondja, mit jelent épp a mozdulat.
     *
     * Egyetlen változó, nem kettő: két egyszerre aktív mód esetén a fel-le
     * söprésről nem lehetne eldönteni, melyikhez tartozik.
     */
    private enum class AllitasMod { NINCS, SEBESSEG, CSUSZKA }

    private var allitasMod = AllitasMod.NINCS

    /** A csúszka, amit épp állítunk. Csak CSUSZKA módban érvényes. */
    private var csuszkaNode: AccessibilityNodeInfo? = null

    /** A tanuló módból való kilépéshez: az utolsó dupla koppintás ideje. */
    private var lastTrainingDoubleTapAt = 0L

    /**
     * A képernyő változásainak ütemét figyeli.
     * Ebből tudjuk, mikor "nyugtalan" egy felület — és mikor érdemes
     * csendesebb, takarékosabb módra váltani.
     */
    private val changeMonitor = ScreenChangeMonitor()

    /**
     * Szünetel-e az olvasó, mert a telefon ZÁROLVA van.
     *
     * MIÉRT KELL: a zárolási képernyőn ott vannak az értesítések — üzenetek,
     * hívások, levelek. Ha az olvasó ott dolgozna, a telefon HANGOSAN
     * felolvasná ezeket bárkinek, aki melletted áll, még MIELŐTT feloldottad
     * volna. Ez magánszféra-sértés.
     *
     * A PIN-képernyőt NEM mi kezeljük: arra ott a külön PIN segéd szolgáltatás.
     */
    private var lockSuspended = false

    /**
     * A legutóbb felolvasott elem címkéje. A képernyő frissülése után ez alapján
     * keressük meg újra, hol álltunk — enélkül a kurzor a lista elejére ugrana
     * minden apró változásnál (óra, töltésjelző).
     */
    private var lastLabel: String? = null

    // ── TUNING: navigációs mód és olvasási részletesség ─────────────────────

    /** MIT lépkedünk végig (minden / címsor / link / gomb / mező / szöveg). */
    private var mode = NavigationMode.ALL

    /** MEKKORA egységekben olvasunk (elem / mondat / szó / betű). */
    private var granularity = ReadingGranularity.ELEMENT

    /** A módra szűrt elemlista — ezen lépked a fel-le söprés. */
    private var filtered: List<AccessibilityNodeInfo> = emptyList()
    private var includeUnlabelledControls = false

    /** Az aktuális elem szövegének darabjai és a pozíció köztük. */
    private var segments: List<String> = emptyList()
    private var segmentIndex = 0

    /** A legutóbb kimondott szöveg — az ismétléshez. */
    private var lastSpoken: String = ""
    private val speechHistory = ScreenReaderSpeechHistory(30)

    /** Fut-e a folyamatos olvasás. */
    private var continuousReading = false
    private var continuousRun = 0L
    private data class ReadingPosition(
        val node: AccessibilityNodeInfo,
        val text: String,
        val parts: List<String>,
        val part: Int
    )
    private var continuousPosition: ReadingPosition? = null
    private var continuousScrollOwner: AccessibilityNodeInfo? = null
    private val continuousPageHistory = ArrayDeque<List<String>>()
    private var profileReadingPaused = false
    private var profileMenu: List<Pair<String, () -> Unit>> = emptyList()
    private var profileMenuIndex = 0
    private data class VoiceOverGroup(val node: AccessibilityNodeInfo, val entry: AccessibilityNodeInfo)
    private val voiceOverGroups = mutableListOf<VoiceOverGroup>()
    private var talkBackPractice = false
    private var voiceOverPractice = false
    private var searchOrigin: ReaderWindow? = null
    private var searchGeneration = 0
    private data class ScreenSearch(val window: ReaderWindow, val query: ScreenTextQuery)
    private var screenSearch: ScreenSearch? = null
    private enum class ProfileReadingControl(
        val label: String,
        val unit: ReadingGranularity = ReadingGranularity.ELEMENT,
        val filter: NavigationMode? = null,
        val structure: DocumentStructure? = null
    ) {
        DEFAULT("Elemek"),
        CHARACTER("Karakterek", ReadingGranularity.CHARACTER),
        WORD("Szavak", ReadingGranularity.WORD),
        LINE("Sorok", ReadingGranularity.LINE),
        SENTENCES("Mondatok", ReadingGranularity.SENTENCE),
        PARAGRAPHS("Bekezdések", ReadingGranularity.PARAGRAPH),
        HEADINGS("Címsorok", filter = NavigationMode.HEADINGS),
        SEARCH_RESULTS("Keresési találatok"),
        LINKS("Hivatkozások", filter = NavigationMode.LINKS),
        BUTTONS("Gombok", filter = NavigationMode.BUTTONS),
        FIELDS("Űrlapelemek", filter = NavigationMode.FIELDS),
        LANDMARKS(DocumentStructure.LANDMARKS.label, structure = DocumentStructure.LANDMARKS),
        LISTS(DocumentStructure.LISTS.label, structure = DocumentStructure.LISTS),
        TABLES(DocumentStructure.TABLES.label, structure = DocumentStructure.TABLES),
        TABLE_ROWS("Táblázat sorai"),
        TABLE_COLUMNS("Táblázat oszlopai"),
        IMAGES(DocumentStructure.IMAGES.label, structure = DocumentStructure.IMAGES),
        SPEECH_RATE("Beszédsebesség"),
        ACTIONS("Műveletek"),
        EDITING("Szerkesztés")
    }
    private var profileReadingControl = ProfileReadingControl.DEFAULT
    private data class RotorAction(val owner: AccessibilityNodeInfo, val id: Int, val label: String)
    private var rotorAction: RotorAction? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        live = this
        android.util.Log.i(ScreenReaderPrefs.TAG, "Kepernyoolvaso szolgaltatas csatlakozott")

        // ── DIRECT BOOT: AZ ELSŐ FELOLDÁS ELŐTT NEM INDULUNK EL ─────────────
        //
        // MIÉRT: bekapcsolás után a rendszer minket is elindít, DE ilyenkor
        // nincs beszédmotor, és a beállítás-tároló is titkosított. Korábban
        // ilyenkor a TtsManager hibázott, a hibakezelő a titkosított tárolóhoz
        // nyúlt, és az EGÉSZ folyamat összeomlott — a PIN segéddel együtt, ami
        // ugyanabban a folyamatban él. Az Android két összeomlás után fél
        // órára elhalasztotta az újraindítást, tehát a feloldásig a SuperDL
        // egyetlen része sem élt. Így a felhasználó nem tudta feloldani a
        // telefonját.
        //
        // A képernyőolvasónak ebben a fázisban amúgy sincs dolga: a zárolt
        // képernyőt szándékosan nem olvassuk fel (lásd lockSuspended), a PIN
        // képernyőt pedig a külön PIN segéd kezeli.
        //
        // Ezért itt megállunk, és a feloldás pillanatában indulunk el.
        if (!isUserUnlocked()) {
            android.util.Log.i(
                ScreenReaderPrefs.TAG,
                "Direct Boot: a kepernyoolvaso indulasa a feloldasig var."
            )
            registerUnlockWatcher()
            return
        }
        initAfterUnlock()
    }

    /** Feloldva van-e a felhasználó (Direct Boot vizsgálat). */
    private fun isUserUnlocked(): Boolean = try {
        val um = getSystemService(android.content.Context.USER_SERVICE) as android.os.UserManager
        um.isUserUnlocked
    } catch (_: Exception) {
        // Ha nem tudjuk megállapítani, a megszokott működést választjuk.
        true
    }

    private var unlockWatcher: android.content.BroadcastReceiver? = null

    private fun registerUnlockWatcher() {
        if (unlockWatcher != null) return
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context?, i: android.content.Intent?) {
                if (i?.action == android.content.Intent.ACTION_USER_UNLOCKED) {
                    android.util.Log.i(ScreenReaderPrefs.TAG, "Feloldas: a kepernyoolvaso most indul.")
                    unregisterUnlockWatcher()
                    try {
                        initAfterUnlock()
                    } catch (e: Exception) {
                        android.util.Log.w(ScreenReaderPrefs.TAG, "feloldas utani indulas hiba: ${e.message}")
                    }
                }
            }
        }
        unlockWatcher = receiver
        try {
            val filter = android.content.IntentFilter(android.content.Intent.ACTION_USER_UNLOCKED)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(receiver, filter)
            }
        } catch (e: Exception) {
            android.util.Log.w(ScreenReaderPrefs.TAG, "feloldas-figyelo regisztralas hiba: ${e.message}")
            unlockWatcher = null
        }
    }

    private fun unregisterUnlockWatcher() {
        val receiver = unlockWatcher ?: return
        unlockWatcher = null
        try {
            unregisterReceiver(receiver)
        } catch (_: Exception) {
        }
    }

    /** A tárolót és a beszédmotort igénylő indulás — csak feloldás után. */
    private fun initAfterUnlock() {
        // A MÁSODIK KAPCSOLÓ: ha a felhasználó a rendszerben bekapcsolta ezt a
        // szolgáltatást, akkor az olvasót AKARJA. A belső főkapcsoló eddig
        // alapból kikapcsolva maradt, és az olvasó néma volt — miközben a
        // varázsló azt mondta, minden megvan. Itt kapcsoljuk be, egyszer.
        if (ScreenReaderPrefs.autoEnableOnFirstService(this)) {
            android.util.Log.i(
                ScreenReaderPrefs.TAG,
                "A fokapcsolo magatol bekapcsolt, mert a rendszerben engedelyeztek."
            )
        }
        // MIÉRT: feloldás előtt a forgatás csak az üres eszköz-védett tárolóból
        // olvasható; most, a feloldás után, a valódi beállítást töltjük be.
        try {
            com.superdl.launcher.gestures.GestureOrientation.warm(this)
        } catch (_: Exception) {
        }
        tts = try {
            TtsManager(this)
        } catch (e: Exception) {
            ScreenReaderPrefs.reportFailure(this, "TTS indítás: ${e.message}")
            null
        }
        sounds = try {
            ScreenReaderSounds(this)
        } catch (e: Exception) {
            android.util.Log.w(ScreenReaderPrefs.TAG, "Hangok: ${e.message}")
            null
        }
        voiceInput = try {
            com.superdl.launcher.voice.VoiceInput(this)
        } catch (_: Exception) {
            null
        }
        // TANULÓ MÓD: amint a menüből elindítják, AZONNAL átvesszük az
        // érintéseket. Enélkül a SuperDL saját launcher-gesztusai maradnának
        // érvényben, és a menü reagálna a söprésekre a tanulás helyett.
        TrainingState.onModeChanged = {
            handler.post {
                setTouchExploration(shouldRunInCurrentApp() && !keyboardSuspended)
                // MIÉRT: a vizsgából kilépve (bármelyik úton) ne maradjon
                // függőben időzítő, ami később hibát számolna vagy bemondana.
                if (TrainingState.mode != TrainingState.Mode.EXAM) cancelExamTimers()
                if (!TrainingState.isActive) {
                    // Kilépés után friss beolvasás, hogy ne régi adatokon dolgozzunk.
                    nodesStale = true
                }
            }
        }
        imageReader = try {
            ScreenReaderImageReader(this)
        } catch (_: Exception) {
            null
        }
        // A tenyérrel való némításhoz figyeljük a közelség-érzékelőt.
        startProximityWatch()
        // Induláskor NEM kérünk érintés-kezelést: csak akkor, ha külső app jön.
        setTouchExploration(false)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        // ALKALMAZÁS SZERINTI FÓKUSZ: melyik app van elöl.
        //
        // MIÉRT A LEGELEJÉN, minden kilépés ELŐTT: a hívásszűrőnek akkor is
        // tudnia kell, hogy a TikTok van elöl, ha a képernyőolvasó beszéde ki
        // van kapcsolva, vészleállt, vagy épp billentyűzet miatt szünetel. A
        // követő maga olcsó és csak memóriában dolgozik, és a rendszer-
        // rétegeket (értesítési sáv, billentyűzet, saját ablakaink) eldobja.
        try {
            com.superdl.launcher.callfilter.ForegroundAppTracker.onAccessibilityEvent(this, event)
        } catch (_: Exception) {
        }
        // Feloldás előtt semmit nem csinálunk: nincs beszédmotor, és a zárolt
        // képernyőt szándékosan sem olvasnánk fel.
        if (!isUserUnlocked()) return
        if (ScreenReaderPrefs.isEmergencyDisabled(this)) {
            setTouchExploration(false)
            return
        }

        // ZÁROLÁS-ELLENŐRZÉS MINDEN ESEMÉNYNÉL.
        // Amíg a telefon zárolva van, az olvasó NEM dolgozik — így a zárolási
        // képernyőn lévő értesítéseket (üzenetek, hívások) nem olvassa fel
        // hangosan azelőtt, hogy feloldottad volna.
        updateLockSuspension()
        if (lockSuspended) return

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                // A csomagnevet NEM csak az eseményből vesszük: kilépéskor az
                // gyakran hiányzik vagy a rendszeré, ezért maradt bekapcsolva az
                // olvasó. A ténylegesen előtérben lévő ablak a megbízható forrás.
                val pkg = resolveForegroundPackage(event)
                if (pkg != null) updateReaderWindow(pkg)
                if (pkg != null && pkg != currentPackage) {
                    currentPackage = pkg
                    onForegroundAppChanged(pkg)
                }
                // BILLENTYŰZET-ÜTKÖZÉS ELLEN: ha épp beviteli billentyűzet van a
                // képernyőn, ÁTADJUK neki az érintéseket. Enélkül az olvasó
                // elfogná őket, és a mátrix billentyűzet csúsztatásos írása nem
                // működne — az ablak ugyanis NEM vált a billentyűzet
                // megjelenésekor, tehát a csomagnév-figyelés erre vak.
                updateKeyboardSuspension()
                if (touchModeActive) setTouchExploration(true)
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                // A képernyő tartalma változott. Ez NAGYON gyakran érkezik
                // (óra, töltésjelző, animáció), ezért nem ürítünk minden
                // alkalommal — csak megjelöljük, hogy frissíteni kell.
                nodesStale = true
                // És FELJEGYEZZÜK az ütemét: ebből tudjuk, mikor nyugtalan
                // a felület, és mikor kell takarékosabb módra váltani.
                changeMonitor.onContentChanged()
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> announceTypedCharacter(event)
            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED -> announceKeyboardKey(event)
            AccessibilityEvent.TYPE_VIEW_HOVER_ENTER -> {
                if (announceKeyboardKey(event)) return
                // FELDERÍTÉS ÉRINTÉSSEL: az ujj egy elem fölé ért.
                handleHoverEnter(event)
            }
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> {
                if (talkBackPassArmed) talkBackPassStarted = true
                lastVoiceOverTouchIndex = -1
                lastKeyboardKey = null
            }
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_END -> {
                if (talkBackPassStarted) clearTalkBackPass()
                lastVoiceOverTouchIndex = -1
                // Az ujj elhagyta a kijelzőt. Ha felderítés volt, ODA UGRIK
                // a fókusz — de NEM nyomjuk meg. A megnyomás külön mozdulat.
                finishExploration()
            }
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> {
                // ÉRKEZŐ ÉRTESÍTÉS BEMONDÁSA.
                //
                // MIÉRT KELL: eddig csak akkor tudtál az értesítésekről, ha
                // LEHÚZTAD a sávot. Ha közben más alkalmazásban dolgoztál, egy
                // üzenet vagy emlékeztető észrevétlen maradt — pedig látó
                // felhasználó ilyenkor egy pillantással látja.
                announceNotification(event)
            }
            AccessibilityEvent.TYPE_ANNOUNCEMENT -> {
                // AZ ALKALMAZÁS SZÓL NEKÜNK.
                //
                // Az alkalmazások így mondják el azt, ami nem látszik egy
                // elemen: „Üzenet elküldve", „Másolva", „Felvétel indul". A
                // TalkBack ezt mindig felolvassa. Mi eddig fel sem iratkoztunk
                // rá — vagyis ezek a mondatok egyszerűen elvesztek, és a
                // felhasználó nem tudta, sikerült-e, amit csinált.
                announceFromApp(event)
            }
        }
    }

    private var lastAppAnnouncement: String? = null
    private var lastAppAnnouncementAt = 0L

    /** Az alkalmazás saját bejelentésének felolvasása (a mondat végén). */
    private fun announceFromApp(event: AccessibilityEvent) {
        if (!touchModeActive || lockSuspended || TrainingState.isActive) return
        try {
            val text = event.text.joinToString(" ").trim()
            if (text.isBlank()) return
            // Ugyanaz a mondat két másodpercen belül: nem ismételjük.
            val now = System.currentTimeMillis()
            if (text == lastAppAnnouncement && now - lastAppAnnouncementAt < 2_000L) return
            lastAppAnnouncement = text
            lastAppAnnouncementAt = now
            tts?.speakAdd(text)
        } catch (e: Exception) {
            android.util.Log.w(ScreenReaderPrefs.TAG, "bejelentes hiba: ${e.message}")
        }
    }

    /**
     * Felugró rövid üzenet (Toast) felolvasása — az értesítés-kapcsolótól
     * függetlenül, és az alkalmazás neve nélkül: ez válasz, nem értesítés.
     */
    private fun announceToast(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString().orEmpty()
        // A SuperDL a saját üzeneteit amúgy is kimondja.
        if (pkg.startsWith(packageName.removeSuffix(".debug"))) return
        announceFromApp(event)
    }

    /** Az utoljára bemondott értesítés — hogy ne ismételjük magunkat. */
    private var lastNotificationText: String? = null
    private var lastNotificationAt = 0L

    /**
     * Az érkező értesítés rövid bemondása.
     *
     * ÓVATOSAN: csak akkor szólunk, ha az olvasó AKTÍV, nincs hívás, és nem
     * ugyanaz érkezett újra. A saját értesítéseinket kihagyjuk (azokat a
     * SuperDL amúgy is bemondja), és a hosszú szövegeket rövidítjük.
     */
    private fun announceNotification(event: AccessibilityEvent) {
        // A FELUGRÓ RÖVID ÜZENET (Toast) NEM ÉRTESÍTÉS, csak ugyanazon az
        // úton érkezik. „Elmentve", „Nincs internetkapcsolat", „Másolva a
        // vágólapra" — ez az alkalmazás válasza arra, amit épp csináltál.
        // Eddig az értesítés-bemondás kapcsolója ezt is elnémította, és
        // a neve elé odaírtuk az alkalmazásét, mintha értesítés lenne.
        val isToast = event.parcelableData !is android.app.Notification
        if (isToast) {
            announceToast(event)
            return
        }
        if (!ScreenReaderPrefs.isAnnounceNotifications(this)) return
        if (!touchModeActive || lockSuspended || TrainingState.isActive) return
        // HÍVÁS KÖZBEN NEM SZÓLUNK BELE. Telefonálás alatt egy bemondott
        // értesítés zavaró, és a másik fél is hallhatja. Csörgéskor sem:
        // olyankor a hívás a fontos.
        if (ScreenReaderCallControl.isRinging(this) ||
            ScreenReaderCallControl.isInCall(this)
        ) return
        try {
            // A SAJÁT értesítéseinket nem mondjuk be újra.
            val pkg = event.packageName?.toString().orEmpty()
            if (pkg.startsWith(packageName.removeSuffix(".debug"))) return

            val text = event.text.joinToString(" ").trim()
            if (text.isBlank() || text.length < 3) return

            // Ugyanaz a szöveg 10 másodpercen belül: nem ismételjük.
            val now = System.currentTimeMillis()
            if (text == lastNotificationText && now - lastNotificationAt < 10_000L) return
            lastNotificationText = text
            lastNotificationAt = now

            val appName = appLabelOf(pkg)
            val shortText = if (text.length > 140) text.take(140) + "…" else text
            sounds?.play(ScreenReaderSounds.Sound.NOTIFICATIONS)
            // speakAdd: NEM vágjuk félbe, amit épp olvas — a végén hangzik el.
            tts?.speakAdd("$appName: $shortText")
        } catch (e: Exception) {
            android.util.Log.w(ScreenReaderPrefs.TAG, "ertesites bemondas hiba: ${e.message}")
        }
    }

    /**
     * Zárolva van-e a telefon? Ha igen, az olvasó SZÜNETEL.
     *
     * Feloldás után magától folytatja — és mivel a képernyő közben megváltozott,
     * a következő eseménynél újraolvassa az elemeket.
     */
    private fun updateLockSuspension() {
        val locked = try {
            val km = getSystemService(android.content.Context.KEYGUARD_SERVICE)
                as android.app.KeyguardManager
            km.isKeyguardLocked
        } catch (_: Exception) {
            false
        }
        // KIVÉTEL A ZÁROLÁS ALÓL: ha épp a PIN-kód beírása látszik, AKKOR
        // OLVASUNK.
        //
        // MIÉRT: a zárolási képernyőn azért hallgatunk, hogy az értesítéseket
        // ne olvassuk fel bárkinek. A PIN-billentyűzeten viszont NINCS
        // értesítés — ott viszont az van, hogy a felhasználó nem tudja
        // beírni a kódját, ha néma a telefon. Ha a PIN segéd valamiért nem
        // működik, EZ a tartalék: legalább valami beszél.
        // A PIN-KÉPERNYŐN CSAK AKKOR VESSZÜK ÁT, HA A PIN SEGÉD NEM FUT.
        //
        // JAVÍTVA (2026-08-16): eddig az olvasó AKKOR IS dolgozott a
        // PIN-képernyőn, ha a PIN segéd is futott — és ilyenkor MINDKETTŐ
        // elkapkodta a mozdulatokat egymás elől. A felhasználó ezt úgy élte
        // meg, hogy a kettő "összeakad": a PIN segéd reggel még szépen ment,
        // aztán a feloldás kezelhetetlenné vált.
        //
        // A tartalék-elv megmarad: ha a PIN segéd NINCS bekapcsolva, az
        // olvasó továbbra is beszél a PIN-képernyőn — csak akkor lép be,
        // amikor tényleg szükség van rá.
        val pinAssistActive = isPinAssistEnabled()
        val suspend = locked && (pinAssistActive || !isPinEntryVisible())
        if (locked) {
            updateVoiceOverTouch(false)
            if (edgeInput != null) updateVoiceOverEdges(false)
        }
        if (suspend == lockSuspended) {
            if (!locked && touchModeActive && appliedGestureProfile == ScreenReaderGestureProfile.VOICE_OVER) {
                updateVoiceOverEdges(true)
                updateVoiceOverTouch(true)
            }
            return
        }
        lockSuspended = suspend
        android.util.Log.i(
            ScreenReaderPrefs.TAG,
            if (suspend) "zarolt kepernyo -> olvaso szunetel"
            else "olvaso dolgozik (feloldva vagy PIN-beiras)"
        )
        if (suspend) {
            // Zárolásnál AZONNAL abbahagyunk mindent: a folyamatos olvasást is,
            // és visszaadjuk az érintéseket a rendszernek.
            imageReadRequest++
            windowPositions.clear()
            speechHistory.clear()
            readingBookmarks.clear()
            voiceOverPractice = false
            profileMenu = emptyList()
            profileReadingPaused = false
            voiceOverGroups.clear()
            readerWindow = null
            stopContinuousReading()
            try {
                tts?.stop()
            } catch (_: Exception) {
            }
            setTouchExploration(false)
            // MIÉRT: az állítás és a kijelölés a zárolás előtti képernyőhöz
            // tartozott — feloldás után bent ragadva a söprések nem lépkednének.
            allitasBezar(csendben = true)
            selectionMode = false
            clearNodes()
            lastLabel = null
        } else {
            // Feloldás után visszavesszük az irányítást, ha külső appban vagyunk.
            nodesStale = true
            setTouchExploration(shouldRunInCurrentApp() && !keyboardSuspended)
        }
    }

    /**
     * Fut-e a PIN SEGÉD?
     *
     * Ha igen, a zárolási képernyő AZ Ő TERÜLETE — az olvasó nem szól bele.
     * Két kisegítő szolgáltatás ugyanazon a képernyőn elkapkodná egymás elől
     * a mozdulatokat, és a feloldás kezelhetetlenné válna.
     */
    private fun isPinAssistEnabled(): Boolean = try {
        android.provider.Settings.Secure.getString(
            contentResolver,
            android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty().contains("KeyguardPinAccessibilityService")
    } catch (_: Exception) {
        // Ha nem tudjuk eldönteni, INKÁBB HALLGATUNK: a PIN segéd a
        // zárolási képernyő elsődleges gazdája.
        true
    }

    /**
     * Látszik-e ÉPPEN a PIN-kód (vagy jelszó, minta) beírása?
     *
     * A rendszer zárolási felületén a beviteli mező azonosítója árulkodó
     * ("pinEntry", "passwordEntry", "lockPattern"), és a számbillentyűk is
     * felismerhetők. Ha ilyet találunk, a felhasználó ÉPP a kódját írja be —
     * ott beszélnünk kell.
     */
    private fun isPinEntryVisible(): Boolean = try {
        val root = rootInActiveWindow
        if (root == null) false
        else {
            val pkg = root.packageName?.toString().orEmpty()
            // Csak a rendszer zárolási felületén vizsgálódunk.
            if (!pkg.contains("systemui") && !pkg.contains("keyguard")) {
                false
            } else {
                hasPinNode(root, 0)
            }
        }
    } catch (_: Exception) {
        false
    }

    private fun hasPinNode(node: AccessibilityNodeInfo, depth: Int): Boolean {
        if (depth > 8) return false
        try {
            val id = node.viewIdResourceName?.lowercase().orEmpty()
            if (id.contains("pinentry") || id.contains("passwordentry") ||
                id.contains("lockpattern") || id.contains("keyguard_pin") ||
                id.contains("pin_pad") || id.contains("key0") || id.contains("numpad")
            ) return true
            if (node.isEditable && node.isPassword) return true
        } catch (_: Exception) {
        }
        for (i in 0 until node.childCount) {
            val child = try { node.getChild(i) } catch (_: Exception) { null } ?: continue
            if (hasPinNode(child, depth + 1)) return true
        }
        return false
    }

    /**
     * Fut-e éppen beviteli billentyűzet? Ha igen, az olvasó elengedi az
     * érintéseket, hogy a billentyűzet kaphassa meg őket.
     */
    internal fun updateKeyboardSuspension() {
        val inputWindows = runCatching {
            windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        }.getOrDefault(emptyList())
        val brailleTakingTouches = com.superdl.launcher.braille.BrailleInputActive.isActive
        val oldEditor = editorWindowId
        val previousKeyboardPackage = activeKeyboardPackage
        var focusedEditor: AccessibilityNodeInfo? = null
        editorWindowId = null
        val previousRegion = android.graphics.Region(keyboardPassRegion)
        keyboardPassRegion.setEmpty()
        if (inputWindows.isNotEmpty() && !brailleTakingTouches && !lockSuspended &&
            !TrainingState.isActive && android.os.Build.VERSION.SDK_INT >= 33 &&
            effectiveGestureProfile() == ScreenReaderGestureProfile.VOICE_OVER
        ) {
            val appWindow = applicationWindowBehindKeyboard()
            val editorRoot = appWindow?.root
            val editor = editorRoot?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            val bounds = android.graphics.Rect()
            val usableHeight = (56 * resources.displayMetrics.density).toInt()
            for (window in inputWindows) {
                window.getBoundsInScreen(bounds)
                if (!bounds.isEmpty) keyboardPassRegion.union(bounds)
            }
            if (appWindow != null && editor?.isEditable == true && !keyboardPassRegion.isEmpty &&
                keyboardPassRegion.bounds.height() <= screenHeight() - usableHeight
            ) {
                editorWindowId = appWindow.id
                focusedEditor = editor
            } else {
                keyboardPassRegion.setEmpty()
            }
        }
        activeKeyboardPackage = if (editorWindowId == null) null else {
            android.provider.Settings.Secure.getString(contentResolver,
                android.provider.Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')
        }
        if (!exploreKeyboard) lastKeyboardKey = null
        val suspend = brailleTakingTouches || (inputWindows.isNotEmpty() && editorWindowId == null)
        if (suspend != keyboardSuspended) {
            keyboardSuspended = suspend
            setTouchExploration(!suspend && shouldRunInCurrentApp())
        }
        if (oldEditor != editorWindowId || previousRegion != keyboardPassRegion ||
            previousKeyboardPackage != activeKeyboardPackage
        ) {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                edgeInput?.setKeyboardVisible(editorWindowId != null)
            }
            applyVoiceOverPassRegion()
            nodesStale = true
            if (touchModeActive && focusedEditor != null) {
                ensureNodes()
                val position = filtered.indexOf(focusedEditor)
                if (position >= 0) {
                    index = position
                    prepareSegments(filtered[position], fromEnd = false)
                }
                if (oldEditor != editorWindowId) {
                    sayInfo(if (focusedEditor.isPassword) "Jelszómező. Billentyűzet megnyitva."
                        else "Szerkesztőmező. Billentyűzet megnyitva.")
                }
            }
        }
    }

    private fun announceKeyboardKey(event: AccessibilityEvent): Boolean {
        if (!exploreKeyboard || !touchModeActive ||
            event.packageName?.toString() != "com.google.android.inputmethod.latin"
        ) return false
        val key = event.source ?: return true
        if (lastKeyboardKey == key) return true
        val label = key.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            ?: key.text?.toString()?.takeIf { it.isNotBlank() }
            ?: return true
        lastKeyboardKey = key
        say(label)
        return true
    }

    private fun announceTypedCharacter(event: AccessibilityEvent) {
        if (!touchModeActive || event.windowId != editorWindowId || event.isPassword) return
        // Classic owns the key feedback and speech settings on its raw touch area.
        if (activeKeyboardPackage == "com.superdl.classic") return
        val node = event.source ?: return
        if (!node.isEditable || !node.isFocused || node.isPassword) return

        val start = event.fromIndex
        if (start < 0) return
        val deleting = event.addedCount == 0 && event.removedCount in 1..2
        val inserting = event.addedCount in 1..2 && event.removedCount == 0
        if (!deleting && !inserting) return
        val text = if (deleting) event.beforeText else event.text.firstOrNull()
        text ?: return
        val end = start + if (deleting) event.removedCount else event.addedCount
        if (end > text.length) return
        val character = text.subSequence(start, end).toString()
        if (character.codePointCount(0, character.length) != 1) return
        val label = when (character) {
            " " -> "szóköz"
            "\n" -> "új sor"
            "\t" -> "tabulátor"
            else -> character
        }
        say(if (deleting) "Törölve. $label" else label)
    }

    private fun applicationWindowBehindKeyboard(): android.view.accessibility.AccessibilityWindowInfo? =
        runCatching {
            windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
                .maxWithOrNull(compareBy({ it.isFocused }, { it.isActive }, { it.layer }))
        }.getOrNull()

    private fun applyVoiceOverPassRegion(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 30) return false
        if (talkBackPassArmed) return true
        val region = android.graphics.Region()
        if (touchModeActive && appliedGestureProfile == ScreenReaderGestureProfile.VOICE_OVER &&
            !keyboardSuspended && !lockSuspended
        ) {
            region.op(edgePassRegion, android.graphics.Region.Op.UNION)
            if (!exploreKeyboard) region.op(keyboardPassRegion, android.graphics.Region.Op.UNION)
        }
        if (touchModeActive && !keyboardSuspended && !lockSuspended) {
            region.op(fallbackTapRegion, android.graphics.Region.Op.UNION)
        }
        return runCatching { setTouchExplorationPassthroughRegion(android.view.Display.DEFAULT_DISPLAY, region) }
            .onFailure { android.util.Log.w(ScreenReaderPrefs.TAG, "Az érintési terület nem állítható be.", it) }
            .isSuccess
    }

    /** Kell-e most futnia az olvasónak a jelenlegi alkalmazásban? */
    private fun shouldRunInCurrentApp(): Boolean {
        if (lockSuspended) return false
        // TANULÓ MÓDBAN mindig dolgozunk — a gyakorlás a SuperDL-en belül
        // történik, és ott is kell fogadnunk a mozdulatokat.
        if (TrainingState.isActive) return ScreenReaderPrefs.isEnabled(this)
        val pkg = currentPackage ?: return false
        val own = pkg.startsWith(packageName.removeSuffix(".debug"))

        // A SAJÁT felületünkön csak akkor kapcsolunk ki, ha a SuperDL a
        // KEZDŐKÉPERNYŐ — mert olyankor a launcher saját gesztusai dolgoznak.
        //
        // Ha valaki CSAK a képernyőolvasót használja (a saját launcherével),
        // akkor a SuperDL számára is egy sima alkalmazás — olyankor itt is
        // olvasnunk kell, különben a beállításai elérhetetlenek lennének.
        if (own && isDefaultLauncher()) return false

        return pkg !in SYSTEM_PACKAGES && ScreenReaderPrefs.isEnabled(this)
    }

    /** A SuperDL a rendszer alapértelmezett kezdőképernyője? */
    private fun isDefaultLauncher(): Boolean = try {
        val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
            .addCategory(android.content.Intent.CATEGORY_HOME)
        val resolved = packageManager.resolveActivity(
            intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY
        )
        resolved?.activityInfo?.packageName == packageName
    } catch (_: Exception) {
        false
    }

    /**
     * Melyik alkalmazás van TÉNYLEGESEN előtérben?
     *
     * Elsőként az aktív ablakot kérdezzük (ez akkor is helyes, ha az esemény
     * csomagneve hiányzik), és csak tartalékként használjuk az eseményt.
     */
    private fun resolveForegroundPackage(event: AccessibilityEvent): String? {
        val fromWindow = try {
            activeRootOrFallback()?.packageName?.toString()
        } catch (_: Exception) {
            null
        }
        if (!fromWindow.isNullOrBlank()) return fromWindow
        return event.packageName?.toString()?.takeIf { it.isNotBlank() }
    }

    /**
     * Előtérbe került egy másik alkalmazás. Ha SAJÁT (SuperDL), kikapcsolunk;
     * ha külső, és a felhasználó engedélyezte, bekapcsolunk.
     */
    private fun onForegroundAppChanged(pkg: String) {
        // MIÉRT: más alkalmazásban a régi képernyő elemeit olvasná tovább.
        stopContinuousReading()
        val own = pkg.startsWith(packageName.removeSuffix(".debug"))
        // EGYETLEN döntési pont: a shouldRunInCurrentApp().
        //
        // JAVÍTVA: korábban KÉT külön helyen dőlt el ugyanez, és a kettő
        // ELTÉRT egymástól. Ez itt nem tudott a launcher-szabályról (hogy a
        // saját felületünkön csak akkor hallgatunk, ha MI vagyunk a
        // kezdőképernyő), sem a tanuló módról. Így előfordulhatott, hogy az
        // egyik bekapcsolta, a másik meg kikapcsolta az olvasót.
        val shouldRun = shouldRunInCurrentApp()

        android.util.Log.i(
            ScreenReaderPrefs.TAG,
            "elterben: $pkg (sajat=$own) -> olvaso ${if (shouldRun) "BE" else "KI"}"
        )

        val previousGestureKey = appliedGestureKey
        val wasRunning = touchModeActive
        // MIÉRT: ha közben billentyűzet van fent, NEM vesszük vissza az
        // érintéseket — a billentyűzet-figyelő csak VÁLTOZÁSKOR szól, így
        // különben az olvasó elfogná a gépelést, és a gesztusokat is eldobná.
        // A billentyűzet eltűnésekor az updateKeyboardSuspension() veszi vissza.
        setTouchExploration(shouldRun && !keyboardSuspended)
        clearNodes()
        index = 0
        lastLabel = null      // új alkalmazás: a régi pozíció érvénytelen
        // ÚJ KÉPERNYŐ: a változás-figyelő is tiszta lappal indul. Enélkül egy
        // előző, nyugtalan felület "átragadna" a következőre.
        changeMonitor.reset()
        // A KIJELÖLÉS MÓD is megszűnik: a régi szövegmező már nem létezik.
        // Enélkül BERAGADNA — a fel-le söprés nem lépkedne többé elemek között.
        selectionMode = false
        // MIÉRT: az ÁLLÍTÁS (sebesség, csúszka) is az előző apphoz tartozott;
        // bent ragadva az új appban a söprések állítanának lépkedés helyett.
        allitasBezar(csendben = true)
        if (shouldRun) restoreAppSettings(pkg)

        when {
            shouldRun && !wasRunning -> {
                sounds?.play(ScreenReaderSounds.Sound.ON)
                // ALKALMAZÁSONKÉNTI BEÁLLÍTÁS: ott folytatjuk, ahol legutóbb
                // abbahagytuk ebben az alkalmazásban (pl. böngészőben címsorok).
                tts?.speak("${appLabelOf(pkg)}. Képernyőolvasó bekapcsolva. Gesztusprofil: ${effectiveGestureSelection().label}.")
                ScreenReaderPrefs.reportSuccess(this)
                // AUTOMATIKUS FELOLVASÁS: mondja el, mi van a képernyőn, hogy
                // ne kelljen vakon tapogatózni.
                if (ScreenReaderPrefs.isAutoRead(this)) {
                    handler.postDelayed({ autoReadScreen() }, 900L)
                }
                announcePendingCapture()
            }
            shouldRun && wasRunning && previousGestureKey != appliedGestureKey -> {
                tts?.speak("${appLabelOf(pkg)}. Gesztusprofil: ${effectiveGestureSelection().label}.")
            }
            // Kilépéskor is jelezzük — enélkül nem lehet tudni, hogy már nem
            // az olvasó kezeli az érintéseket.
            !shouldRun && wasRunning && own -> {
                sounds?.play(ScreenReaderSounds.Sound.OFF)
                tts?.speak("Képernyőolvasó kikapcsolva.")
            }
        }
    }

    private fun updateReaderWindow(packageName: String) {
        val root = activeRootOrFallback() ?: return
        if (root.packageName?.toString() != packageName) return
        val title = windows.firstOrNull { it.id == root.windowId }?.title?.toString().orEmpty()
        val next = ReaderWindow(packageName, root.windowId, title)
        if (next == readerWindow) return
        includeUnlabelledControls = false

        profileMenu = emptyList()
        profileReadingPaused = false
        stopContinuousReading()
        continuousPosition = null
        continuousScrollOwner = null
        continuousPageHistory.clear()
        talkBackPractice = false
        voiceOverPractice = false
        rotorAction = null
        voiceOverGroups.clear()
        val previous = readerWindow
        val selected = filtered.getOrNull(index)
        if (previous != null && selected != null && !selected.isPassword && !selected.isEditable &&
            selected.windowId == previous.id && selected.packageName?.toString() == previous.packageName
        ) {
            FocusAnchor.of(selected, index)?.let { windowPositions[previous] = it }
            if (windowPositions.size > 32) windowPositions.remove(windowPositions.keys.first())
        }
        readerWindow = next
        bookmarkJumpGeneration++
        selectionMode = false
        cursorNavigation = null
        imageReadRequest++
        clearNodes()
        index = 0
        lastLabel = null
    }

    /** Az alkalmazáshoz mentett mód és részletesség visszaállítása. */
    private fun restoreAppSettings(pkg: String) {
        if (effectiveGestureProfile() != ScreenReaderGestureProfile.SUPER_DL) {
            mode = NavigationMode.ALL
            granularity = profileReadingControl.unit
            return
        }
        val (savedMode, savedGran) = ScreenReaderPrefs.loadAppMode(this, pkg)
        mode = savedMode?.let { name ->
            NavigationMode.entries.firstOrNull { it.name == name }
        } ?: NavigationMode.ALL
        granularity = savedGran?.let { name ->
            ReadingGranularity.entries.firstOrNull { it.name == name }
        } ?: ReadingGranularity.ELEMENT
        if (mode != NavigationMode.ALL || granularity != ReadingGranularity.ELEMENT) {
            android.util.Log.i(
                ScreenReaderPrefs.TAG,
                "$pkg beallitasa visszaallitva: ${mode.name} / ${granularity.name}"
            )
        }
    }

    /** A jelenlegi mód és részletesség megjegyzése ehhez az alkalmazáshoz. */
    private fun rememberAppSettings() {
        val pkg = currentPackage ?: return
        ScreenReaderPrefs.saveAppMode(this, pkg, mode.name, granularity.name)
    }

    /**
     * AUTOMATIKUS FELOLVASÁS: új képernyőre lépve elmondja, mi van rajta —
     * a képernyő címét és az első pár elemet.
     */
    private fun autoReadScreen() {
        // Zárolt telefonon SOHA nem olvasunk fel semmit.
        if (!touchModeActive || keyboardSuspended || lockSuspended) return
        nodesStale = true
        ensureNodes()
        if (filtered.isEmpty()) return

        val title = screenTitle()
        val firstFew = filtered.take(3).mapNotNull { ScreenReaderNavigator.labelOf(it) }
        val parts = mutableListOf<String>()
        if (!title.isNullOrBlank()) parts += title
        parts += "${filtered.size} elem"
        if (firstFew.isNotEmpty()) parts += firstFew.joinToString(", ")
        say(parts.joinToString(". "))
    }

    /** A képernyő címe, ha az alkalmazás megadja. */
    private fun screenTitle(): String? = try {
        windows.firstOrNull { it.isActive }?.title?.toString()?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    /** Az alkalmazás emberi neve a csomagnévből (pl. "WhatsApp"). */
    private fun appLabelOf(pkg: String): String = try {
        val pm = packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) {
        "Külső alkalmazás"
    }

    companion object {

        /**
         * A FUTÓ szolgáltatás — a menü ezen keresztül indít műveletsort.
         *
         * MIÉRT KELL: a műveletsort csak a képernyőolvasó tudja lejátszani,
         * mert csak ő tud más alkalmazásokban gombot nyomni. A menü viszont
         * egy külön ablak. Enélkül a kettő nem érné el egymást.
         */
        @Volatile
        var live: ScreenReaderService? = null
            private set

        /**
         * „ÚJRAGONDOLD, KELL-E MOST AZ ÉRINTÉS-KEZELÉS."
         *
         * A Braille-bevitel hívja, amikor megnyílik vagy bezárul. NEM várunk
         * ablak-eseményre: az késhet vagy elmaradhat, és akkor az olvasó
         * ottmaradna félreállva — vagyis a telefon némán. Ez a fajta hiba
         * vakon nem kellemetlenség, hanem a készülék elvesztése.
         */
        fun refreshTouchOwnership() {
            try {
                live?.updateKeyboardSuspension()
            } catch (_: Throwable) {
            }
        }
        /**
         * Ezeken NEM vesszük át az érintés-kezelést.
         *
         * A LISTA SZÁNDÉKOSAN ÜRES.
         *
         * Korábban itt volt a rendszerfelület és az engedélykérő is. Csakhogy
         * pont az ELSŐ BEÁLLÍTÁS a legnehezebb élethelyzet: valaki most kapja
         * meg a telefont, és éppen engedélyeket kell adnia — ha ott néma a
         * készülék, ott elakad, és lehet, hogy soha nem jut tovább.
         * Ezért az olvasó ezeken is dolgozik.
         *
         * A biztonsági retesz természetesen itt is él: hiba esetén leáll.
         */
        private val SYSTEM_PACKAGES = emptySet<String>()

        /**
         * A képernyőolvasó gesztusai — felolvasható súgó.
         * A menüből is lekérhető, hogy ne kelljen fejből tudni.
         */
        fun speakGestureHelp(): String = listOf(
            "A képernyőolvasó mozdulatai.",
            "Három ujjal egyszeri koppintás: képernyőolvasó menü. " +
                "Ott fel-le választasz, jobbra belépsz, balra bezárod. " +
                "Itt találod a képernyő szöveges áttekintését és másolását is.",
            "EGY UJJAL — mozgás.",
            "Söprés le: következő. Söprés fel: előző.",
            "Söprés jobbra: megnyomás. Söprés balra: vissza.",
            "IGEN VAGY NEM kérdésnél: söprés jobbra IGEN, söprés balra NEM — " +
                "nem kell a gombokhoz navigálni.",
            "CSÖRGŐ HÍVÁSNÁL: söprés jobbra FOGADÁS, söprés balra ELUTASÍTÁS. " +
                "Beszélgetés közben a balra söprés leteszi.",
            "Le majd fel: görgetés lefelé. Fel majd le: görgetés felfelé.",
            "Balra majd jobbra: első elem. Jobbra majd balra: utolsó elem.",
            "Fel majd balra: kezdőképernyő. Fel majd jobbra: legutóbbi alkalmazások.",
            "Le majd balra: értesítések. Le majd jobbra: hosszan nyomás.",
            "Jobbra majd fel: HANGTÉRKÉP — másfél másodperc hang, és tudod, " +
                "milyen ez a képernyő: lista, űrlap, vagy majdnem üres.",
            "Jobbra majd le: a hangtérkép nyelvének váltása, és rögtön hallod is.",
            "Balra majd fel: MŰVELETSOR felvétele. Elindítod, végigcsinálod a " +
                "lépéseket, és ugyanezzel a mozdulattal leállítod. Utána egy " +
                "névvel elindíthatod bármikor.",
            "Balra majd le: BESZÉDSEBESSÉG. Utána a felfelé söprés gyorsít, a " +
                "lefelé lassít, és minden lépést rögtön az új tempóval hallasz. " +
                "Jobbra vagy balra: kész. Ez a képernyőolvasó SAJÁT tempója, " +
                "független a Super DL menüjének beszédétől.",
            "CSÚSZKÁNÁL — hangerő, fényerő, lejátszó-pozíció — a jobbra söprés " +
                "nem megnyom, hanem ÁLLÍTÁSRA nyit: utána a felfelé söprés növel, " +
                "a lefelé csökken, és hallod a százalékot. Jobbra vagy balra: kész.",
            "KÉT UJJAL — mit olvasunk.",
            "Jobbra és balra: váltás a módok között. Minden elem, címsorok, " +
                "hivatkozások, gombok, beviteli mezők, szöveg.",
            "Lefelé: folyamatos olvasás. Felfelé: az utolsó mondat megismétlése.",
            "Két ujjal DUPLA KOPPINTÁS: keresés a képernyőn — kimondod, mit keresel.",
            "HÁROM UJJAL — hogyan olvassuk.",
            "Jobbra: részletesebb. Balra: durvább. Elem, mondat, szó, betű.",
            "Lefelé: hol vagyok. Felfelé: ez a súgó.",
            "Három ujjal DUPLA KOPPINTÁS: a kép felolvasása — mi van rajta írva.",
            "Három ujjal HÁRMAS KOPPINTÁS: a névtelen elem elnevezése — kimondod, " +
                "minek hívjuk, és a program megjegyzi.",
            "FELDERÍTÉS ÉRINTÉSSEL: tartsd az ujjad HÁROM MÁSODPERCIG egy helyben, " +
                "és bekapcsol. Utána pásztázhatsz a képernyőn: ahol elem van, " +
                "bemondom. Fülhallgatóval a hang azt is megmondja, HOL vagy — " +
                "fent magasabb, lent mélyebb, és a bal-jobb fülben csúszik. " +
                "Ahol felemeled az ujjad, oda ugrik a fókusz, de NEM nyomom meg: " +
                "a megnyomás külön jobbra söprés.",
            "TENYÉRREL LETAKARVA azonnal elhallgat — tedd a kezed a telefon " +
                "tetejére. A helyed megmarad, ott folytathatod.",
            "Négy ujjal DUPLA KOPPINTÁS: a szöveg másolása a vágólapra.",
            "Négy ujjal HÁRMAS KOPPINTÁS: beillesztés a vágólapról szövegmezőbe.",
            "DUPLA KOPPINTÁS ÉS NYOMVA TARTÁS: kijelölés indítása szövegmezőben. " +
                "Utána fel-le mozogsz, és a kijelölés nő. Ugyanezzel fejezed be — " +
                "a kijelölt szöveg magától a vágólapra kerül.",
            "A lista végén magától TOVÁBBGÖRGET — nem kell külön görgetni.",
            "Két ujjal HÁRMAS KOPPINTÁS: a színek felolvasása — piros, zöld, szürke.",
            "NÉGY UJJAL — táblázatban: fel-le sorváltás, jobbra-balra oszlopváltás."
        ).joinToString(" ")
    }

    /**
     * Az érintés-kezelés átvétele a rendszertől. Csak akkor kérjük, amikor
     * tényleg dolgozunk — így a SuperDL saját felületén és kikapcsolt állapotban
     * semmit nem változtatunk a telefon megszokott működésén.
     */
    private fun effectiveGestureSelection(): AppGestureProfilePolicy.Selection {
        val own = currentPackage?.startsWith(packageName.removeSuffix(".debug")) == true
        val pkg = if (TrainingState.isActive || own) null else currentPackage
        val temporary = if (TrainingState.isActive) null else {
            CustomGestureProfileStore.pending(this)?.profileId
                ?: CustomGestureProfileStore.practiceId(this)
        }
        return AppGestureProfileStore.resolve(this, pkg, temporary?.let { "custom:$it" })
    }

    private fun effectiveGestureProfile(): ScreenReaderGestureProfile =
        ScreenReaderGestureProfile.valueOf(effectiveGestureSelection().shell)

    private fun effectiveCustomProfile(): CustomGestureProfile? =
        effectiveGestureSelection().customId?.let { CustomGestureProfileStore.get(this, it) }

    fun refreshGestureProfiles() {
        handler.post { setTouchExploration(shouldRunInCurrentApp() && !keyboardSuspended) }
    }

    private fun setTouchExploration(on: Boolean) {
        val selection = if (on) effectiveGestureSelection() else null
        val profile = selection?.let { ScreenReaderGestureProfile.valueOf(it.shell) } ?: appliedGestureProfile
        val key = selection?.key ?: appliedGestureKey
        if (touchModeActive == on && appliedGestureProfile == profile && appliedGestureKey == key) return
        try {
            val info = serviceInfo ?: return
            // FONTOS: a TÖBB UJJAS gesztusokat KÜLÖN kérni kell! Enélkül a
            // rendszer el sem küldi a két- és háromujjas söpréseket, hiába
            // kezeljük őket a kódban — ezért nem működött a mód- és a
            // részletesség-váltás. (Android 11 / API 30 felett érhető el.)
            val multiFinger =
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    AccessibilityServiceInfo.FLAG_REQUEST_MULTI_FINGER_GESTURES
                } else 0

            val doubleTap = if (android.os.Build.VERSION.SDK_INT >= 30) {
                AccessibilityServiceInfo.FLAG_SERVICE_HANDLES_DOUBLE_TAP
            } else 0
            val motionEvents = if (android.os.Build.VERSION.SDK_INT >= 31) {
                AccessibilityServiceInfo.FLAG_SEND_MOTION_EVENTS
            } else 0
            val controlledFlags = AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE or
                multiFinger or doubleTap or motionEvents
            val profileFlags = when (profile) {
                ScreenReaderGestureProfile.SUPER_DL -> 0
                ScreenReaderGestureProfile.TALKBACK -> doubleTap
                ScreenReaderGestureProfile.VOICE_OVER -> doubleTap or motionEvents
            }
            info.flags = (info.flags and controlledFlags.inv()) or
                if (on) AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE or
                    multiFinger or profileFlags else 0
            serviceInfo = info
            touchModeActive = on
            if (!on || profile != ScreenReaderGestureProfile.VOICE_OVER) voiceOverPractice = false
            if (appliedGestureProfile != profile || appliedGestureKey != key) {
                // Azonos iPhone/TalkBack minta két külön saját profilt is hordozhat.
                updateVoiceOverTouch(false)
                appliedGestureProfile = profile
                appliedGestureKey = key
                tts?.outputMuted = false
                profileReadingPaused = false
                stopContinuousReading()
                selectionMode = false
                cursorNavigation = null
                talkBackPractice = false
                handler.removeCallbacks(exploreStartCheck)
                explorer.stop()
                profileReadingControl = ProfileReadingControl.DEFAULT
                rotorAction = null
                voiceOverGroups.clear()
                nodesStale = true
                currentPackage?.let { restoreAppSettings(it) }
            }
            val voiceOverActive = on && profile == ScreenReaderGestureProfile.VOICE_OVER
            if (!on || profile != ScreenReaderGestureProfile.TALKBACK) clearTalkBackPass()
            updateVoiceOverEdges(voiceOverActive)
            updateVoiceOverTouch(voiceOverActive)
            applyVoiceOverPassRegion()
            android.util.Log.i(
                ScreenReaderPrefs.TAG,
                "erintes-kezeles ${if (on) "BE" else "KI"}, tobb ujjas gesztusok=${multiFinger != 0}, profil=${profile.name}, profil_azonosito=$key"
            )
        } catch (e: Exception) {
            ScreenReaderPrefs.reportFailure(this, "érintés-kezelés váltás: ${e.message}")
        }
    }

    private fun updateVoiceOverTouch(enabled: Boolean) {
        if (android.os.Build.VERSION.SDK_INT < 33) return
        if (!enabled) {
            hideScreenCurtain()
            voiceOverTouch?.detach()
            voiceOverTouch = null
            return
        }
        if (voiceOverTouch != null ||
            getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked != false
        ) return
        val controller = VoiceOverTouch(
            controller = getTouchInteractionController(android.view.Display.DEFAULT_DISPLAY),
            handler = handler,
            density = resources.displayMetrics.density,
            onGesture = { gesture ->
                if (touchModeActive && !keyboardSuspended && !lockSuspended) onGesture(gesture)
            },
            onExplore = { x, y ->
                profileMenu.isEmpty() && !TrainingState.isActive &&
                    (voiceOverPractice || focusVoiceOverAt(x, y))
            },
            onRotor = { forward ->
                if (!TrainingState.isActive && profileMenu.isEmpty()) handleVoiceOverRotation(forward)
            },
            onRotorSound = { active ->
                if (!active) sounds?.stopRotorLoop()
                else if (!TrainingState.isActive && profileMenu.isEmpty()) sounds?.startRotorLoop()
            },
            onJump = { y -> handleVoiceOverJump(first = y < screenHeight() / 2f) },
            onLongPress = {
                if (!announcePracticeGesture("Egyujjas tripla koppintás. Hosszú megnyomás.")) longPressCurrent()
            },
            onSplitTap = {
                if (!announcePracticeGesture("Osztott koppintás. Elem aktiválása.")) onGesture(GESTURE_DOUBLE_TAP)
            },
            onPracticePassThrough = {
                announcePracticeGesture("Dupla koppintás megtartva. Érintés átadása az alkalmazásnak.")
            },
            onScrub = { handleVoiceOverScrub() },
            onPassThrough = {
                if (!TrainingState.isActive) {
                    sounds?.playPercent(0f)
                    handler.postDelayed({ if (touchModeActive && !lockSuspended) sounds?.playPercent(0.5f) }, 55)
                    handler.postDelayed({ if (touchModeActive && !lockSuspended) sounds?.playPercent(1f) }, 110)
                }
            },
            canDelegate = { !TrainingState.isActive && profileMenu.isEmpty() && !lockSuspended },
            isKeyboardExploration = { x, y ->
                exploreKeyboard && keyboardPassRegion.contains(x.toInt(), y.toInt())
            },
            onQuickSettings = {
                if (!TrainingState.isActive && touchModeActive && !lockSuspended &&
                    !announcePracticeGesture("Kétujjas négyszeres koppintás. Képernyőolvasó gyorsbeállításai.")
                ) openVoiceOverQuickSettings()
            }
        )
        if (controller.attach()) voiceOverTouch = controller
    }

    private fun focusVoiceOverAt(x: Float, y: Float): Boolean {
        ensureNodes()
        val bounds = android.graphics.Rect()
        val match = filtered.indices.mapNotNull { position ->
            val node = filtered[position]
            node.getBoundsInScreen(bounds)
            if (!bounds.contains(x.toInt(), y.toInt())) null
            else position to (bounds.width().toLong() * bounds.height())
        }.minByOrNull { it.second }?.first ?: return false
        if (lastVoiceOverTouchIndex == match) return true
        lastVoiceOverTouchIndex = match
        rotorScrollGeneration++
        val node = filtered[match]
        index = match
        lastLabel = ScreenReaderNavigator.labelOf(node)
        prepareSegments(node, fromEnd = false)
        sayScreenContent(node, describeWithCustomLabel(node))
        return true
    }

    private fun updateVoiceOverEdges(enabled: Boolean) {
        if (android.os.Build.VERSION.SDK_INT < 30) return
        if (!enabled) {
            edgeInput?.detach()
            edgeInput = null
            edgePassRegion.setEmpty()
            applyVoiceOverPassRegion()
            return
        }
        if (edgeInput != null ||
            getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked != false
        ) return
        edgeInput = VoiceOverEdgeInput(
            service = this,
            gestureHandler = handler,
            onRegionChanged = { region ->
                edgePassRegion.set(region)
                applyVoiceOverPassRegion()
            },
            isAllowed = {
                touchModeActive && !keyboardSuspended && !lockSuspended && !TrainingState.isActive &&
                    ScreenReaderPrefs.isEnabled(this) &&
                    effectiveGestureProfile() == ScreenReaderGestureProfile.VOICE_OVER &&
                    getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == false
            },
            onTone = { stage ->
                if (stage == 1) {
                    stopContinuousReading()
                    tts?.stop()
                }
                sounds?.playPercent((stage - 1) / 2f) == true
            },
            onAction = { bottom, stage ->
                val action = if (bottom) {
                    if (stage == VoiceOverEdgeGesture.Action.NEAR) GLOBAL_ACTION_HOME else GLOBAL_ACTION_RECENTS
                } else {
                    if (stage == VoiceOverEdgeGesture.Action.NEAR) GLOBAL_ACTION_QUICK_SETTINGS
                    else GLOBAL_ACTION_NOTIFICATIONS
                }
                val label = when (action) {
                    GLOBAL_ACTION_HOME -> "Kezdőképernyő"
                    GLOBAL_ACTION_RECENTS -> "Alkalmazásváltó"
                    GLOBAL_ACTION_QUICK_SETTINGS -> "Android gyorsbeállítások"
                    else -> "Értesítések"
                }
                if (!announcePracticeGesture("Élgesztus. $label.")) {
                    if (performGlobalAction(action)) {
                        handler.postDelayed({ say("$label megnyitva.") }, 450L)
                    } else {
                        say("Ez a rendszerművelet most nem érhető el.")
                    }
                }
            }
        ).also {
            it.setKeyboardVisible(editorWindowId != null)
            it.attach()
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (edgeInput != null) {
            updateVoiceOverEdges(false)
            updateVoiceOverEdges(touchModeActive)
        }
        if (voiceOverTouch != null) {
            updateVoiceOverTouch(false)
            updateVoiceOverTouch(touchModeActive)
        }
    }

    // ── GESZTUSOK ───────────────────────────────────────────────────────────

    @androidx.annotation.RequiresApi(30)
    override fun onGesture(event: android.accessibilityservice.AccessibilityGestureEvent): Boolean {
        if (event.displayId != android.view.Display.DEFAULT_DISPLAY) return super.onGesture(event)
        if (voiceOverTouch != null) return true
        if (android.os.Build.VERSION.SDK_INT >= 31 && touchModeActive && !keyboardSuspended &&
            !lockSuspended && !TrainingState.isActive && ScreenReaderPrefs.isEnabled(this) &&
            effectiveGestureProfile() == ScreenReaderGestureProfile.VOICE_OVER
        ) {
            if (event.gestureId == GESTURE_4_FINGER_SINGLE_TAP) {
                val location = event.motionEvents.lastOrNull { it.pointerCount == 4 }
                if (location != null) {
                    val centerY = (0 until 4).sumOf { location.getY(it).toDouble() } / 4
                    handleVoiceOverJump(first = centerY < screenHeight() / 2.0)
                    return true
                }
            }
            val motion = event.motionEvents
            val resolved = VoiceOverMotion.classify(motion, resources.displayMetrics.density)
            if (com.superdl.launcher.BuildConfig.DEBUG && motion.any { it.pointerCount == 2 }) {
                android.util.Log.d(
                    ScreenReaderPrefs.TAG,
                    "VoiceOver mozdulat: android=${event.gestureId}, pontok=${motion.size}, " +
                        "lezárás=${motion.lastOrNull()?.actionMasked}, felismerve=$resolved"
                )
            }
            when (resolved) {
                VoiceOverMotion.Action.ROTOR_FORWARD -> { handleVoiceOverRotation(true); return true }
                VoiceOverMotion.Action.ROTOR_BACKWARD -> { handleVoiceOverRotation(false); return true }
                VoiceOverMotion.Action.BACK -> { handleVoiceOverScrub(); return true }
                null -> Unit
            }
        }
        return onGesture(event.gestureId)
    }

    override fun onGesture(physicalGestureId: Int): Boolean {
        if (touchModeActive && !keyboardSuspended && !lockSuspended) setTouchExploration(true)
        // A FELÜLET ELFORGATÁSA. A beérkező FIZIKAI mozdulatot lefordítjuk arra,
        // amit alap kezelésben ugyanez a jelentés lenne — így az alábbi teljes
        // gesztus-tábla változatlan maradhat, és nem kell két szabályrendszert
        // fejben tartani (a SuperDL felületén és külső appban ugyanaz az ujj).
        val gestureId = com.superdl.launcher.gestures.AccessibilityGestureMap
            .toNormal(physicalGestureId)
        // AZONNALI KIKAPCSOLÁS: ha közben letiltották (vagy vészleállítás jött),
        // engedjük vissza az érintéseket a rendszernek. Enélkül a telefon
        // "halottnak" tűnne: az olvasó elfogná a mozdulatokat, de nem csinálna
        // semmit — egészen a következő alkalmazás-váltásig.
        if (!ScreenReaderPrefs.isEnabled(this)) {
            setTouchExploration(false)
            return false
        }
        if (!touchModeActive || keyboardSuspended || lockSuspended) return false
        bookmarkJumpGeneration++
        rotorScrollGeneration++
        // A saját profil megerősítő listája és a mozdulat-várás minden mintán él,
        // a Super DL négyirányú kezelésén is. A tanuló módot nem írja felül.
        if (!TrainingState.isActive && profileMenu.isNotEmpty()) {
            handleProfileMenuGesture(physicalGestureId)
            return true
        }
        if (!TrainingState.isActive && consumeGestureCapture(physicalGestureId)) return true
        val profile = effectiveGestureProfile()
        if (profile != ScreenReaderGestureProfile.SUPER_DL && !TrainingState.isActive) {
            return handleProfileGesture(profile, physicalGestureId)
        }
        // MIÉRT: bármely mozdulat megállítja a folyamatos olvasást (kivéve azt,
        // ami elindítja) — különben a mozdulat saját bemondását elvágná, és az
        // olvasás mehetne tovább (pl. hívásfogadás után).
        if (gestureId != GESTURE_2_FINGER_SWIPE_DOWN) stopContinuousReading()
        // TANULÓ MÓD: itt SEMMI nem történik élesben — csak tanítunk.
        // Ezért mindent megelőz: a rossz mozdulatnak sincs következménye.
        if (TrainingState.isActive) {
            // A TANULÓ MÓD A FIZIKAI MOZDULATOT KAPJA, nem a lefordítottat:
            // ott azt tanuljuk, amit az ujj csinál. A lecke a "lefelé söprés"
            // nevet mondja, és a hatását — elforgatva a hatás más lesz, de a
            // mozdulat neve maradjon őszinte.
            handleTrainingGesture(physicalGestureId)
            return true
        }
        // MŰVELETSOR LEJÁTSZÁSA KÖZBEN a gesztusok mást jelentenek: jobbra
        // igen, balra megszakítás. Ez mindent megelőz — ha épp fut valami a
        // kezed helyett, a kiszállásnak kell a legkönnyebbnek lennie.
        if (handleRouteGesture(gestureId)) return true
        if (customPracticeActive()) {
            if (physicalGestureId == GESTURE_4_FINGER_SINGLE_TAP) endCustomPractice()
            else speakCustomPractice(physicalGestureId)
            return true
        }
        if (physicalGestureId == GESTURE_4_FINGER_SINGLE_TAP && effectiveCustomProfile() != null) {
            openProfileActions()
            return true
        }
        if (runCustomBinding(physicalGestureId)) return true
        if (blankGestureProfile()) {
            val key = GestureKeys.keyOf(physicalGestureId)
            if (key != null && key != GestureVocabulary.RESERVED_GESTURE) say("Nincs hozzárendelve.")
            return true
        }
        if (physicalGestureId == GESTURE_SWIPE_RIGHT &&
            !ScreenReaderCallControl.isRinging(this) &&
            com.superdl.launcher.voice.VoiceInput.finishActiveDictation()) return true
        // MIÉRT: CSÖRGŐ HÍVÁSNÁL a jobbra/balra söprés a hívásé (fogadás,
        // elutasítás), nem az állításé — ezért előbb kilépünk az állításból,
        // és a lenti szokásos ág kezeli a hívást.
        if (allitasMod != AllitasMod.NINCS &&
            (gestureId == GESTURE_SWIPE_RIGHT || gestureId == GESTURE_SWIPE_LEFT) &&
            ScreenReaderCallControl.isRinging(this)
        ) {
            allitasBezar(csendben = true)
        }
        // ÁLLÍTÁS KÖZBEN a négy alap mozdulat mást jelent: a fel-le nem
        // lépkedés, hanem állítás. Ezért MINDEN más elé kerül — és külön
        // feltételként, nem a `when`-en belül, mert az őrfeltételes ág a
        // Kotlin nyelvben csak újabb változatokban stabil.
        if (allitasMod != AllitasMod.NINCS) {
            when (gestureId) {
                GESTURE_SWIPE_UP, GESTURE_SWIPE_DOWN,
                GESTURE_SWIPE_LEFT, GESTURE_SWIPE_RIGHT -> {
                    kezelAllitas(gestureId)
                    return true
                }
                // Bármi MÁS mozdulat kilép az állításból, és a szokásos
                // módján fut tovább. Enélkül a felhasználó beragadhatna egy
                // olyan állapotba, amiről nem tudja, hogy benne van.
                else -> allitasBezar(csendben = true)
            }
        }
        return try {
            when (gestureId) {
                // ── ALAP NÉGY GESZTUS ──────────────────────────────────────
                GESTURE_SWIPE_DOWN -> { move(+1); true }
                GESTURE_SWIPE_UP -> { move(-1); true }
                GESTURE_SWIPE_RIGHT -> {
                    // CSÖRGŐ HÍVÁS: a jobbra söprés FOGADJA. Ez mindent
                    // megelőz — csörgéskor nincs idő navigálni.
                    if (answerCallIfRinging()) return true
                    activateCurrent(); true
                }
                GESTURE_SWIPE_LEFT -> {
                    // CSÖRGŐ HÍVÁS: a balra söprés ELUTASÍTJA.
                    if (endCallIfActive()) return true
                    // PÁRBESZÉDNÉL a balra söprés az ELUTASÍTÓ gombot nyomja
                    // meg, nem a rendszer vissza-gombját — így a megszokott
                    // szabály él: jobbra igen, balra nem.
                    if (!rejectDialogIfPresent()) {
                        sounds?.play(ScreenReaderSounds.Sound.BACK)
                        recordStep(com.superdl.launcher.macro.TaskStep.Action.BACK, null)
                        performGlobalAction(GLOBAL_ACTION_BACK)
                    }
                    true
                }

                // ── GÖRGETÉS (hosszú listákhoz) ────────────────────────────
                // Le-fel: görgetés előre. Fel-le: görgetés vissza.
                GESTURE_SWIPE_DOWN_AND_UP -> { scrollPage(forward = true); true }
                GESTURE_SWIPE_UP_AND_DOWN -> { scrollPage(forward = false); true }

                // ── UGRÁS A LISTA ELEJÉRE / VÉGÉRE ────────────────────────
                GESTURE_SWIPE_LEFT_AND_RIGHT -> { jumpTo(first = true); true }
                GESTURE_SWIPE_RIGHT_AND_LEFT -> { jumpTo(first = false); true }

                // ── RENDSZERGOMBOK ────────────────────────────────────────
                GESTURE_SWIPE_UP_AND_LEFT -> { goHome(); true }
                GESTURE_SWIPE_UP_AND_RIGHT -> { openRecents(); true }
                GESTURE_SWIPE_DOWN_AND_LEFT -> { openNotifications(); true }

                // ── RÉSZLETEK / HOSSZAN NYOMÁS ────────────────────────────
                GESTURE_SWIPE_DOWN_AND_RIGHT -> { longPressCurrent(); true }

                // ── HANGTÉRKÉP: milyen ez a képernyő? ─────────────────────
                // JOBBRA-MAJD-FEL. Eddig szabadon állt, és a mozdulat
                // "kinyitás" érzetű — felfelé, kifelé a részletekből.
                GESTURE_SWIPE_RIGHT_AND_UP -> { playScreenMap(); true }
                // JOBBRA-MAJD-LE: a hangnyelv váltása. Közvetlenül a térkép
                // mellett, mert a kipróbálás közben kell váltogatni — nem
                // menüben, ahol minden váltás öt lépés.
                GESTURE_SWIPE_RIGHT_AND_DOWN -> { cycleScreenMapStyle(); true }

                // ── MŰVELETSOR FELVÉTELE ─────────────────────────────────
                // BALRA-MAJD-FEL. A felvételt ott kell tudni indítani és
                // leállítani, AHOL a munka történik — egy másik alkalmazás
                // közepén. Menüből ez nem menne: a menübe lépéssel már
                // elhagynád azt a képernyőt, amit fel akarsz venni.
                GESTURE_SWIPE_LEFT_AND_UP -> { toggleRouteRecording(); true }

                // ── BESZÉDSEBESSÉG ────────────────────────────────────────
                // BALRA-MAJD-LE. Ez volt az EGYETLEN szabadon maradt
                // egyujjas kombináció, és a sebességnek pont ilyen kell:
                // bárhonnan elérhető, mert bármelyik alkalmazás közepén
                // kiderülhet, hogy túl gyors vagy túl lassú.
                //
                // Menübe tenni nem lett volna jó: a menüig is el kell jutni,
                // és ha épp azért nem érted a felolvasást, mert hadar, akkor
                // a menü öt lépése is hadarva jön.
                GESTURE_SWIPE_LEFT_AND_DOWN -> { sebessegModInditas(); true }

                // ── KÉT UJJAL: MIT olvasunk ───────────────────────────────
                // (Android 11 felett érkeznek ilyen események; régebbin a
                //  menüből érhetők el ugyanezek a funkciók.)
                GESTURE_2_FINGER_SWIPE_RIGHT -> { switchMode(forward = true); true }
                GESTURE_2_FINGER_SWIPE_LEFT -> { switchMode(forward = false); true }
                GESTURE_2_FINGER_SWIPE_DOWN -> { startContinuousReading(); true }
                GESTURE_2_FINGER_SWIPE_UP -> { repeatLast(); true }

                // ── HÁROM UJJAL: HOGYAN olvassuk ──────────────────────────
                GESTURE_3_FINGER_SWIPE_RIGHT -> { switchGranularity(finer = true); true }
                GESTURE_3_FINGER_SWIPE_LEFT -> { switchGranularity(finer = false); true }
                GESTURE_3_FINGER_SWIPE_DOWN -> { whereAmI(); true }
                GESTURE_3_FINGER_SINGLE_TAP -> { openProfileActions(); true }
                GESTURE_3_FINGER_SWIPE_UP -> { say(speakGestureHelp()); true }

                // ── KERESÉS a képernyőn (kimondod, mit keresel) ───────────
                GESTURE_2_FINGER_DOUBLE_TAP -> { searchByVoice(); true }

                // ── KÉP FELOLVASÁSA és SAJÁT ELNEVEZÉS ────────────────────
                GESTURE_3_FINGER_DOUBLE_TAP -> { readImageAtCursor(); true }
                GESTURE_3_FINGER_TRIPLE_TAP -> { labelCurrentElement(); true }

                // ── SZÍNFELISMERÉS ────────────────────────────────────────
                GESTURE_2_FINGER_TRIPLE_TAP -> { readColorsAtCursor(); true }

                // ── MÁSOLÁS, BEILLESZTÉS, KIJELÖLÉS ──────────────────────
                GESTURE_4_FINGER_DOUBLE_TAP -> { copyCurrentToClipboard(); true }
                GESTURE_4_FINGER_TRIPLE_TAP -> { pasteFromClipboard(); true }
                GESTURE_DOUBLE_TAP_AND_HOLD -> { toggleSelectionMode(); true }
                // Az EGYUJJAS dupla koppintás SZÁNDÉKOSAN szabadon marad:
                // a TalkBackben az az "aktiválás", és aki onnan jön, annak a
                // kezében van. Ha elvennénk, megszokásból csendet kapna
                // megnyomás helyett. A némítás a KÖZELSÉG-ÉRZÉKELŐN van.

                // ── TÁBLÁZAT: sor- és oszlop-navigáció ────────────────────
                GESTURE_4_FINGER_SWIPE_DOWN -> { moveInGrid(byRow = true, forward = true); true }
                GESTURE_4_FINGER_SWIPE_UP -> { moveInGrid(byRow = true, forward = false); true }
                GESTURE_4_FINGER_SWIPE_RIGHT -> { moveInGrid(byRow = false, forward = true); true }
                GESTURE_4_FINGER_SWIPE_LEFT -> { moveInGrid(byRow = false, forward = false); true }

                else -> false
            }
        } catch (e: Exception) {
            ScreenReaderPrefs.reportFailure(this, "gesztus: ${e.message}")
            false
        }
    }

    // ── MŰVELETEK ───────────────────────────────────────────────────────────

    /** Görgetés egy "képernyőnyit", majd az új tartalom első elemére állás. */
    private fun scrollPage(forward: Boolean) {
        // MIÉRT: az index a SZŰRT listába mutat, nem a teljesbe.
        val node = filtered.getOrNull(index)
        var ok = ScreenReaderNavigator.scroll(node, forward, preferTallContainer = true)
        if (!ok) {
            // Az aktuális elem szülői közt nincs görgethető: keressünk a fában.
            val root = try { rootInActiveWindow } catch (_: Exception) { null }
            val scrollable = ScreenReaderNavigator.findScrollable(root)
            ok = scrollable != null && ScreenReaderNavigator.scroll(scrollable, forward)
        }
        if (!ok) {
            sounds?.play(ScreenReaderSounds.Sound.EDGE)
            tts?.speak(if (forward) "A lista végén vagy." else "A lista elején vagy.")
            return
        }
        recordStep(
            if (forward) com.superdl.launcher.macro.TaskStep.Action.SCROLL_FORWARD
            else com.superdl.launcher.macro.TaskStep.Action.SCROLL_BACK,
            null
        )
        // A tartalom változott: friss beolvasás, és az első elemre állunk.
        clearNodes()
        index = 0
        nodesStale = true
        ensureNodes()
        // HELYZETJELZŐ: a hang magassága mutatja, hol tartunk, és a százalék is
        // elhangzik — így görgetés közben végig tudod, mennyi van még hátra.
        val percent = positionPercent()
        sounds?.play(
            if (forward) ScreenReaderSounds.Sound.SCROLL_DOWN
            else ScreenReaderSounds.Sound.SCROLL_UP
        )
        sounds?.playPercent(positionRatio())
        tts?.speak(
            if (forward) "Görgetés lefelé, $percent százalék."
            else "Görgetés felfelé, $percent százalék."
        )
        handler.postDelayed({
            ensureNodes()
            filtered.getOrNull(index)?.let {
                tts?.speakAdd(ScreenReaderNavigator.describe(it))
            }
        }, 350L)
    }

    /** Ugrás a lista első vagy utolsó elemére. */
    private fun handleProfileGesture(profile: ScreenReaderGestureProfile, gesture: Int): Boolean {
        return try {
            if (gesture != GESTURE_2_FINGER_SINGLE_TAP) {
                stopContinuousReading()
                profileReadingPaused = false
            }
            if (profile == ScreenReaderGestureProfile.VOICE_OVER && voiceOverPractice) {
                if (gesture == GESTURE_4_FINGER_SINGLE_TAP) finishVoiceOverPractice()
                else say(ScreenReaderTraining.nameOf(gesture))
                return true
            }
            if (profile == ScreenReaderGestureProfile.TALKBACK && talkBackPractice) {
                if (gesture == GESTURE_4_FINGER_SINGLE_TAP) {
                    talkBackPractice = false
                    say("Gyakorlás bezárva.")
                } else say(ScreenReaderTraining.nameOf(gesture))
                return true
            }
            if (customPracticeActive()) {
                if (gesture == GESTURE_4_FINGER_SINGLE_TAP) endCustomPractice()
                else speakCustomPractice(gesture)
                return true
            }
            if (handleRouteGesture(gesture)) return true
            if (handleProfileMenuGesture(gesture)) return true
            if (gesture == GESTURE_4_FINGER_SINGLE_TAP && effectiveCustomProfile() != null) {
                openProfileActions()
                return true
            }
            if (runCustomBinding(gesture)) return true
            if (blankGestureProfile()) {
                val key = GestureKeys.keyOf(gesture)
                if (key != null && key != GestureVocabulary.RESERVED_GESTURE) say("Nincs hozzárendelve.")
                return true
            }
            if (profile == ScreenReaderGestureProfile.VOICE_OVER) {
                when (gesture) {
                    GESTURE_3_FINGER_DOUBLE_TAP -> { toggleVoiceOverSpeech(); return true }
                    GESTURE_3_FINGER_TRIPLE_TAP -> { toggleScreenCurtain(); return true }
                }
            }
            when (gesture) {
                GESTURE_SWIPE_RIGHT -> { move(+1, elementOnly = true); return true }
                GESTURE_SWIPE_LEFT -> { move(-1, elementOnly = true); return true }
                GESTURE_SWIPE_UP -> { moveProfileVertically(back = true); return true }
                GESTURE_SWIPE_DOWN -> { moveProfileVertically(back = false); return true }
                GESTURE_DOUBLE_TAP -> {
                    if (!com.superdl.launcher.voice.VoiceInput.finishActiveDictation() &&
                        !(profile == ScreenReaderGestureProfile.VOICE_OVER &&
                            (openEditingFromRotor() || announceGridFromRotor() || performRotorAction()))
                    ) activateCurrent()
                    return true
                }
                GESTURE_2_FINGER_SINGLE_TAP -> {
                    when {
                        continuousReading -> {
                            profileReadingPaused = true
                            stopContinuousReading()
                            tts?.stop()
                        }
                        profileReadingPaused -> {
                            profileReadingPaused = false
                            beginContinuousReading(resume = true)
                        }
                        tts?.isSpeaking() == true -> tts?.stop()
                        else -> repeatLast()
                    }
                    return true
                }
                GESTURE_2_FINGER_DOUBLE_TAP -> {
                    if (!answerCallIfRinging() && !endCallIfActive()) {
                        val audio = getSystemService(android.media.AudioManager::class.java)
                        val key = android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                        audio?.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, key))
                        audio?.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, key))
                    }
                    return true
                }
            }
            if (profile == ScreenReaderGestureProfile.TALKBACK) {
                when (gesture) {
                    GESTURE_DOUBLE_TAP_AND_HOLD -> longPressCurrent()
                    GESTURE_SWIPE_UP_AND_DOWN, GESTURE_3_FINGER_SWIPE_DOWN -> cycleReadingControl(true)
                    GESTURE_SWIPE_DOWN_AND_UP, GESTURE_3_FINGER_SWIPE_UP -> cycleReadingControl(false)
                    GESTURE_SWIPE_UP_AND_LEFT -> goHome()
                    GESTURE_SWIPE_DOWN_AND_LEFT -> performGlobalAction(GLOBAL_ACTION_BACK)
                    GESTURE_SWIPE_LEFT_AND_UP -> openRecents()
                    GESTURE_SWIPE_RIGHT_AND_DOWN -> openNotifications()
                    GESTURE_SWIPE_LEFT_AND_DOWN -> openTypedScreenSearch()
                    GESTURE_4_FINGER_SINGLE_TAP -> {
                        talkBackPractice = true
                        say("Gesztusgyakorlás. A mozdulatokat csak bemondom. Négyujjas koppintás a kilépéshez.")
                    }
                    GESTURE_3_FINGER_SINGLE_TAP, GESTURE_SWIPE_DOWN_AND_RIGHT -> openProfileActions()
                    GESTURE_SWIPE_RIGHT_AND_LEFT -> adjustProfileSlider(increase = true)
                    GESTURE_SWIPE_LEFT_AND_RIGHT -> adjustProfileSlider(increase = false)
                    GESTURE_2_FINGER_SWIPE_UP -> scrollPage(forward = true)
                    GESTURE_2_FINGER_SWIPE_DOWN -> scrollPage(forward = false)
                    GESTURE_2_FINGER_SWIPE_LEFT -> scrollProfileHorizontally(left = true)
                    GESTURE_2_FINGER_SWIPE_RIGHT -> scrollProfileHorizontally(left = false)
                    GESTURE_2_FINGER_TRIPLE_TAP -> {
                        ensureNodes()
                        if (index < filtered.lastIndex) {
                            index++
                            startContinuousReading()
                        } else say("Nincs következő elem.")
                    }
                    GESTURE_2_FINGER_DOUBLE_TAP_AND_HOLD -> toggleSelectionMode()
                    GESTURE_3_FINGER_DOUBLE_TAP -> editProfileSelection(cut = false)
                    GESTURE_3_FINGER_DOUBLE_TAP_AND_HOLD -> editProfileSelection(cut = true)
                    GESTURE_3_FINGER_TRIPLE_TAP -> pasteFromClipboard()
                    GESTURE_4_FINGER_DOUBLE_TAP -> say(profile.help.orEmpty())
                    GESTURE_4_FINGER_DOUBLE_TAP_AND_HOLD -> armTalkBackPass()
                    GESTURE_SWIPE_RIGHT_AND_UP -> playScreenMap()
                    GESTURE_SWIPE_UP_AND_RIGHT -> cycleScreenMapStyle()
                    GESTURE_3_FINGER_SWIPE_RIGHT -> toggleRouteRecording()
                    GESTURE_3_FINGER_SWIPE_LEFT -> readColorsAtCursor()
                    GESTURE_4_FINGER_SWIPE_UP -> whereAmI()
                    GESTURE_4_FINGER_SWIPE_DOWN -> readImageAtCursor()
                    GESTURE_4_FINGER_SWIPE_LEFT -> labelCurrentElement()
                    GESTURE_4_FINGER_SWIPE_RIGHT -> rejectOrEndCall()
                    GESTURE_4_FINGER_TRIPLE_TAP -> copyCurrentToClipboard()
                    else -> return false
                }
            } else {
                when (gesture) {
                    GESTURE_2_FINGER_SWIPE_UP -> { jumpTo(first = true); startContinuousReading() }
                    GESTURE_2_FINGER_SWIPE_DOWN -> startContinuousReading()
                    GESTURE_2_FINGER_SWIPE_RIGHT -> enterVoiceOverGroup()
                    GESTURE_2_FINGER_SWIPE_LEFT -> leaveVoiceOverGroup()
                    GESTURE_2_FINGER_DOUBLE_TAP_AND_HOLD -> labelCurrentElement()
                    GESTURE_2_FINGER_TRIPLE_TAP -> openDocumentElementChooser()
                    GESTURE_3_FINGER_SINGLE_TAP -> whereAmI()
                    GESTURE_3_FINGER_SWIPE_UP -> scrollPage(forward = true)
                    GESTURE_3_FINGER_SWIPE_DOWN -> scrollPage(forward = false)
                    GESTURE_3_FINGER_SWIPE_RIGHT -> scrollProfileHorizontally(left = true)
                    GESTURE_3_FINGER_SWIPE_LEFT -> scrollProfileHorizontally(left = false)
                    GESTURE_SWIPE_RIGHT_AND_UP -> playScreenMap()
                    GESTURE_SWIPE_UP_AND_RIGHT -> cycleScreenMapStyle()
                    GESTURE_SWIPE_LEFT_AND_UP -> toggleRouteRecording()
                    GESTURE_SWIPE_LEFT_AND_DOWN -> readColorsAtCursor()
                    GESTURE_SWIPE_DOWN_AND_LEFT -> rejectOrEndCall()
                    GESTURE_4_FINGER_SWIPE_DOWN -> readImageAtCursor()
                    GESTURE_4_FINGER_SWIPE_RIGHT -> searchByVoice()
                    GESTURE_4_FINGER_DOUBLE_TAP -> copyCurrentToClipboard()
                    GESTURE_4_FINGER_TRIPLE_TAP -> pasteFromClipboard()
                    else -> return false
                }
            }
            true
        } catch (error: Exception) {
            ScreenReaderPrefs.reportFailure(this, "gesztusprofil: ${error.message}")
            false
        }
    }

    private fun armTalkBackPass() {
        if (android.os.Build.VERSION.SDK_INT < 30) return
        val manager = getSystemService(android.view.WindowManager::class.java) ?: return
        clearTalkBackPass()
        setTouchExplorationPassthroughRegion(
            android.view.Display.DEFAULT_DISPLAY,
            android.graphics.Region(manager.maximumWindowMetrics.bounds)
        )
        talkBackPassArmed = true
        handler.postDelayed(expireTalkBackPass, 8_000)
        say("A következő érintést az alkalmazás kapja.")
    }

    private fun clearTalkBackPass() {
        if (!talkBackPassArmed || android.os.Build.VERSION.SDK_INT < 30) return
        talkBackPassArmed = false
        talkBackPassStarted = false
        handler.removeCallbacks(expireTalkBackPass)
        runCatching {
            setTouchExplorationPassthroughRegion(android.view.Display.DEFAULT_DISPLAY, android.graphics.Region())
        }
    }

    private fun adjustProfileSlider(increase: Boolean): Boolean {
        ensureNodes()
        val node = filtered.getOrNull(index) ?: return false
        if (!csuszkaE(node)) return false
        if (csuszkatAllit(node, novel = increase)) {
            nodesStale = true
            say(if (increase) "Érték növelve." else "Érték csökkentve.")
        } else sounds?.play(ScreenReaderSounds.Sound.EDGE)
        return true
    }

    private fun moveProfileVertically(back: Boolean) {
        val control = profileReadingControl
        if (selectionMode && appliedGestureProfile == ScreenReaderGestureProfile.TALKBACK) {
            val unit = if (granularity == ReadingGranularity.ELEMENT) ReadingGranularity.CHARACTER else granularity
            if (!moveWithSelection(forward = !back, unit = unit)) say("A kijelölés ebbe az irányba nem bővíthető.")
            return
        }
        if (control == ProfileReadingControl.SEARCH_RESULTS) {
            moveToScreenSearchResult(back)
            return
        }
        if (control == ProfileReadingControl.EDITING) {
            val cursor = cursorNavigation
            if (selectionMode) {
                if (!moveWithSelection(forward = !back, unit = editingSelectionUnit)) {
                    say("A kijelölés ebbe az irányba nem bővíthető.")
                }
            } else if (cursor != null) {
                stepEditingCursor(cursor, forward = !back)
            } else {
                openEditingMenu()
            }
            return
        }
        if (control == ProfileReadingControl.TABLE_ROWS || control == ProfileReadingControl.TABLE_COLUMNS) {
            val table = focusedTable()
            val current = filtered.getOrNull(index)
            if (table == null || current == null) {
                say("Állj egy táblázatra vagy egy cellára.")
            } else if (ScreenReaderTable.positionOf(current) == null || current == table) {
                focusBoundaryCell(table, first = !back)
            } else {
                moveInGrid(byRow = control == ProfileReadingControl.TABLE_ROWS, forward = !back)
            }
            return
        }
        if (control == ProfileReadingControl.ACTIONS) {
            selectRotorAction(back)
            return
        }
        if (adjustProfileSlider(increase = back)) return
        if (control == ProfileReadingControl.SPEECH_RATE) {
            val previous = ScreenReaderPrefs.speechRate(this)
            ScreenReaderPrefs.setSpeechRate(this, previous + if (back) 0.1f else -0.1f)
            val percent = (ScreenReaderPrefs.speechRate(this) * 100).toInt()
            say("Beszédsebesség: $percent százalék.")
            return
        }
        if (control.filter == null && control.structure == null) {
            move(if (back) -1 else 1)
            return
        }
        ensureNodes()
        val candidates = if (back) (index - 1 downTo 0) else (index + 1 until filtered.size)
        val next = candidates.firstOrNull { matchesProfileControl(filtered[it], control) }
        fun focus(position: Int) {
            val target = focusRotorResult(position)
            sayScreenContent(target, documentElementLabel(target, control.structure))
        }
        if (next != null) {
            focus(next)
        } else {
            val message = if (back) "Nincs előző ilyen elem." else "Nincs következő ilyen elem."
            if (!searchScrolledRotorPages(back, { matchesProfileControl(it, control) }, ::focus, message)) {
                say(message)
            }
        }
    }

    private fun editProfileSelection(cut: Boolean) {
        ensureNodes()
        val node = filtered.getOrNull(index)
        if (node?.isPassword == true) {
            say("Jelszó nem másolható.")
            return
        }
        if (!cut && node?.isEditable != true) {
            copyCurrentToClipboard()
            return
        }
        val action = if (cut) AccessibilityNodeInfo.ACTION_CUT else AccessibilityNodeInfo.ACTION_COPY
        val success = node?.isEditable == true && node.performAction(action)
        if (success && cut) {
            selectionMode = false
            nodesStale = true
        }
        say(if (success) {
            if (cut) "Kivágva." else "Másolva."
        } else "Nincs kijelölt szöveg.")
    }

    private fun toggleVoiceOverSpeech() {
        val motor = tts ?: return
        val mute = !motor.outputMuted
        motor.outputMuted = mute
        if (mute) {
            stopContinuousReading()
            motor.stop()
            sounds?.play(ScreenReaderSounds.Sound.OFF)
        } else {
            sounds?.play(ScreenReaderSounds.Sound.ON)
            say("Beszéd bekapcsolva.")
        }
    }

    private fun toggleScreenCurtain() {
        if (android.os.Build.VERSION.SDK_INT < 30 || lockSuspended ||
            getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked != false
        ) return
        if (screenCurtain != null) {
            hideScreenCurtain()
            sounds?.play(ScreenReaderSounds.Sound.ON)
            say("Képernyőfüggöny kikapcsolva.")
            return
        }
        val manager = getSystemService(android.view.WindowManager::class.java) ?: return
        val curtain = android.view.View(this).apply {
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setBackgroundColor(android.graphics.Color.BLACK)
        }
        val params = android.view.WindowManager.LayoutParams(
            android.view.WindowManager.LayoutParams.MATCH_PARENT,
            android.view.WindowManager.LayoutParams.MATCH_PARENT,
            android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.OPAQUE
        ).apply {
            setFitInsetsTypes(0)
            layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setTitle("Super DL screen curtain")
        }
        try {
            manager.addView(curtain, params)
            screenCurtain = curtain
            sounds?.play(ScreenReaderSounds.Sound.OFF)
            say("Képernyőfüggöny bekapcsolva.")
        } catch (_: RuntimeException) {
            say("A képernyőfüggöny nem kapcsolható be.")
        }
    }

    private fun hideScreenCurtain() {
        val curtain = screenCurtain ?: return
        screenCurtain = null
        try {
            getSystemService(android.view.WindowManager::class.java)?.removeViewImmediate(curtain)
        } catch (_: IllegalArgumentException) {
            // Android már leválasztotta az ablakot.
        }
    }

    private fun announcePracticeGesture(text: String): Boolean {
        if (!voiceOverPractice && !customPracticeActive()) return false
        say(text)
        return true
    }

    private fun handleVoiceOverRotation(forward: Boolean) {
        val direction = if (forward) "jobbra" else "balra"
        if (!announcePracticeGesture("Rotorforgatás $direction.")) cycleReadingControl(forward)
    }

    private fun handleVoiceOverJump(first: Boolean) {
        if (consumeGestureKey(GestureVocabulary.RESERVED_GESTURE)) return
        if (customPracticeActive()) { endCustomPractice(); return }
        if (effectiveCustomProfile() != null) {
            openProfileActions()
            return
        }
        if (voiceOverPractice) finishVoiceOverPractice()
        else jumpTo(first)
    }

    private fun handleVoiceOverScrub() {
        if (consumeGestureKey("z")) return
        if (customPracticeActive()) {
            speakCustomPracticeKey("z")
            return
        }
        if (announcePracticeGesture("Kétujjas Z gesztus. Vissza.")) return
        if (profileMenu.isNotEmpty()) closeProfileMenu()
        else if (!runCustomCommandForKey("z")) performGlobalAction(GLOBAL_ACTION_BACK)
    }

    private fun blankGestureProfile(): Boolean =
        effectiveCustomProfile()?.base == GestureVocabulary.EMPTY

    private fun customPracticeActive(): Boolean {
        val id = CustomGestureProfileStore.practiceId(this) ?: return false
        return id == effectiveGestureSelection().customId
    }

    private fun endCustomPractice() {
        CustomGestureProfileStore.clearPractice(this)
        refreshGestureProfiles()
        say("Gyakorlás bezárva.")
    }

    private fun announcePendingCapture() {
        val pending = CustomGestureProfileStore.pending(this) ?: return
        tts?.speakAdd(
            "Hozzárendelés vár. Tedd meg a mozdulatot ehhez: ${GestureVocabulary.commandLabel(pending.command)}. " +
                "Négy ujjal egyszer koppintva megszakíthatod."
        )
    }

    private fun consumeGestureCapture(gestureId: Int): Boolean {
        if (CustomGestureProfileStore.pending(this) == null) return false
        val key = GestureKeys.keyOf(gestureId)
        if (key == null) {
            say("Ezt a mozdulatot nem tudom hozzárendelni. Próbálj egy másikat. Négy ujjal koppintva megszakíthatod.")
            return true
        }
        return consumeGestureKey(key)
    }

    private fun consumeGestureKey(key: String): Boolean {
        val pending = CustomGestureProfileStore.pending(this) ?: return false
        if (key == GestureVocabulary.RESERVED_GESTURE) {
            CustomGestureProfileStore.clearPending(this)
            refreshGestureProfiles()
            say("Hozzárendelés megszakítva.")
            return true
        }
        val profile = CustomGestureProfileStore.get(this, pending.profileId) ?: run {
            CustomGestureProfileStore.clearPending(this)
            refreshGestureProfiles()
            say("A profil már nincs meg.")
            return true
        }
        when (val result = GestureProfiles.assign(profile, key, pending.command, replace = false)) {
            is AssignResult.Saved -> {
                CustomGestureProfileStore.save(this, result.profile)
                CustomGestureProfileStore.clearPending(this)
                refreshGestureProfiles()
                say(
                    "Mentve. ${GestureVocabulary.gestureLabel(key)} mostantól " +
                        "${GestureVocabulary.commandLabel(pending.command)}."
                )
            }
            is AssignResult.Occupied -> {
                CustomGestureProfileStore.clearPending(this)
                refreshGestureProfiles()
                val motion = GestureVocabulary.gestureLabel(key)
                val other = GestureVocabulary.commandLabel(result.command)
                val wanted = GestureVocabulary.commandLabel(pending.command)
                showProfileMenu("$motion már a $other parancsé.", listOf(
                    "Lecserélem" to {
                        val current = CustomGestureProfileStore.get(this, profile.id)
                        if (current == null) {
                            say("A profil már nincs meg.")
                        } else {
                            when (val replaced = GestureProfiles.assign(current, key, pending.command, replace = true)) {
                                is AssignResult.Saved -> {
                                    CustomGestureProfileStore.save(this, replaced.profile)
                                    say("Mentve. $motion mostantól $wanted.")
                                }
                                else -> say("A hozzárendelés nem sikerült.")
                            }
                        }
                    },
                    "Mégsem" to { say("Hozzárendelés megszakítva.") }
                ))
            }
            AssignResult.Reserved -> {
                CustomGestureProfileStore.clearPending(this)
                refreshGestureProfiles()
                say("A négyujjas koppintás a kilépésé. Ez a mozdulat nem adható más parancshoz.")
            }
            else -> say("Ezt a mozdulatot nem tudom hozzárendelni. Próbálj egy másikat.")
        }
        return true
    }

    private fun speakCustomPractice(gestureId: Int) {
        val key = GestureKeys.keyOf(gestureId)
        if (key == null) say(ScreenReaderTraining.nameOf(gestureId))
        else speakCustomPracticeKey(key)
    }

    private fun speakCustomPracticeKey(key: String) {
        val custom = effectiveCustomProfile()
        val motion = GestureVocabulary.gestureLabel(key)
        val command = custom?.let { GestureProfiles.commandFor(it, key) }
        when {
            command != null -> say("$motion. ${GestureVocabulary.commandLabel(command)}.")
            custom?.base == GestureVocabulary.EMPTY -> say("$motion. Nincs parancsa.")
            else -> say("$motion. A minta szerint megy.")
        }
    }

    private fun activeGestureHelp(): String {
        val custom = effectiveCustomProfile()
        if (custom != null) return GestureProfiles.summary(custom)
        return effectiveGestureProfile().help ?: speakGestureHelp()
    }

    private fun runCustomBinding(gestureId: Int): Boolean {
        val key = GestureKeys.keyOf(gestureId) ?: return false
        if (key == GestureVocabulary.RESERVED_GESTURE) return false
        return runCustomCommandForKey(key)
    }

    private fun runCustomCommandForKey(key: String): Boolean {
        val custom = effectiveCustomProfile() ?: return false
        val command = GestureProfiles.commandFor(custom, key) ?: return false
        if (command != "pause_or_repeat") {
            stopContinuousReading()
            profileReadingPaused = false
        }
        return runGestureCommand(command)
    }

    private fun runGestureCommand(command: String): Boolean {
        val elementOnly = effectiveGestureProfile() != ScreenReaderGestureProfile.SUPER_DL
        when (command) {
            "next" -> move(1, elementOnly = elementOnly)
            "previous" -> move(-1, elementOnly = elementOnly)
            "forward" -> moveProfileVertically(back = false)
            "back_setting" -> moveProfileVertically(back = true)
            "activate" -> if (!answerCallIfRinging()) activateCurrent()
            "back" -> {
                if (!endCallIfActive() && !rejectDialogIfPresent()) {
                    sounds?.play(ScreenReaderSounds.Sound.BACK)
                    recordStep(com.superdl.launcher.macro.TaskStep.Action.BACK, null)
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }
            }
            "home" -> goHome()
            "recents" -> openRecents()
            "notifications" -> openNotifications()
            "long_press" -> longPressCurrent()
            "read_from_start" -> {
                jumpTo(first = true)
                startContinuousReading()
            }
            "read_from_here" -> startContinuousReading()
            "pause_or_repeat" -> when {
                continuousReading -> {
                    profileReadingPaused = true
                    stopContinuousReading()
                    tts?.stop()
                }
                profileReadingPaused -> {
                    profileReadingPaused = false
                    beginContinuousReading(resume = true)
                }
                tts?.isSpeaking() == true -> tts?.stop()
                else -> repeatLast()
            }
            "media" -> if (!answerCallIfRinging() && !endCallIfActive()) {
                val audio = getSystemService(android.media.AudioManager::class.java)
                val key = android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                audio?.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, key))
                audio?.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, key))
            }
            "scroll_forward" -> scrollPage(forward = true)
            "scroll_back" -> scrollPage(forward = false)
            "scroll_left" -> scrollProfileHorizontally(left = true)
            "scroll_right" -> scrollProfileHorizontally(left = false)
            "first_item" -> jumpTo(first = true)
            "last_item" -> jumpTo(first = false)
            "reading_finer" -> cycleReadingControl(true)
            "reading_coarser" -> cycleReadingControl(false)
            "where_am_i" -> whereAmI()
            "screen_map" -> playScreenMap()
            "screen_map_style" -> cycleScreenMapStyle()
            "colors" -> readColorsAtCursor()
            "route" -> toggleRouteRecording()
            "label" -> labelCurrentElement()
            "copy" -> copyCurrentToClipboard()
            "app_gestures" -> openAppGestureProfileMenu()
            "reader_menu" -> openProfileActions()
            "screen_text" -> openScreenTextOverview()
            "copy_screen" -> copyVisibleScreenText()
            "detailed_nodes" -> toggleUnlabelledControls()
            "cut" -> editProfileSelection(cut = true)
            "paste" -> pasteFromClipboard()
            "reject_call" -> rejectOrEndCall()
            "read_image" -> readImageAtCursor()
            "search_voice" -> searchByVoice()
            "search_screen" -> openTypedScreenSearch()
            "help" -> say(activeGestureHelp())
            "enter_group" -> enterVoiceOverGroup()
            "leave_group" -> leaveVoiceOverGroup()
            "selection" -> toggleSelectionMode()
            else -> {
                say("Ezt a parancsot ez a változat nem ismeri.")
                return false
            }
        }
        return true
    }

    private fun openAppGestureProfileMenu() {
        val pkg = currentPackage
        if (pkg == null || pkg.startsWith(packageName.removeSuffix(".debug"))) {
            say("Ehhez a művelethez nyiss meg egy külső alkalmazást.")
            return
        }
        val selected = effectiveGestureSelection()
        val mappings = AppGestureProfileStore.mappings(this)
        val assigned = mappings?.get(pkg)
        val status = when {
            mappings == null -> "A mentett hozzárendelések nem olvashatók. Alapértelmezett: ${selected.label}."
            selected.unavailableAssignment -> "A mentett profil nem érhető el. Alapértelmezett: ${selected.label}."
            assigned == null -> "Alapértelmezettet követ: ${selected.label}."
            else -> "Külön profil: ${selected.label}."
        }
        val items = mutableListOf<Pair<String, () -> Unit>>(
            "Alapértelmezett profil követése" to { saveAppGestureProfile(pkg, null) }
        )
        AppGestureProfileStore.available(this).forEach { profile ->
            val mark = if (profile.key == assigned) "Kiválasztva. " else ""
            items += "$mark${profile.label}" to { saveAppGestureProfile(pkg, profile.key) }
        }
        showProfileMenu("${appLabelOf(pkg)} gesztussémája. $status", items)
    }

    private fun saveAppGestureProfile(pkg: String, key: String?) {
        if (currentPackage != pkg) { say("Az alkalmazás közben megváltozott; nem mentettem."); return }
        if (!AppGestureProfileStore.assign(this, pkg, key)) {
            say("A gesztusséma mentése nem sikerült. A korábbi beállítás maradt érvényben.")
            return
        }
        setTouchExploration(shouldRunInCurrentApp() && !keyboardSuspended)
        val profile = effectiveGestureSelection()
        val scope = if (key == null) "az alapértelmezettet követi" else "külön gesztussémát használ"
        val help = if (profile.customId != null) "Négyujjas egyszeri koppintással megnyithatod a képernyőolvasó menüt."
            else if (profile.shell == "SUPER_DL") "Fel és le elemet vált, jobbra aktivál, balra visszalép."
            else "Jobbra és balra elemet vált, dupla koppintással aktivál."
        say("${appLabelOf(pkg)} $scope. Profil: ${profile.label}. $help")
    }

    private fun openCustomGestureMenu() {
        val items = mutableListOf<Pair<String, () -> Unit>>()
        val activeId = effectiveGestureSelection().customId
        for (profile in CustomGestureProfileStore.list(this)) {
            val mark = if (profile.id == activeId) "Bekapcsolva. " else ""
            items.add(
                "$mark${profile.name}. Minta: ${GestureVocabulary.baseLabel(profile.base)}." to {
                    openOneCustomProfile(profile.id)
                }
            )
        }
        items.add("Új üres profil" to { createCustomProfile(GestureVocabulary.EMPTY) })
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            items.add("Új profil iPhone mintára" to { createCustomProfile("VOICE_OVER") })
        }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            items.add("Új profil TalkBack mintára" to { createCustomProfile("TALKBACK") })
        }
        items.add("Új profil Super DL mintára" to { createCustomProfile("SUPER_DL") })
        showProfileMenu("Saját gesztusprofilok", items)
    }

    private fun createCustomProfile(base: String) {
        val profile = CustomGestureProfile(
            id = java.util.UUID.randomUUID().toString(),
            name = CustomGestureProfileStore.nextName(this),
            description = "",
            author = "",
            base = base,
            bindings = emptyList()
        )
        CustomGestureProfileStore.save(this, profile)
        if (ScreenReaderPrefs.selectCustomGestureProfile(this, profile.id)) setTouchExploration(true)
        say(
            "${profile.name} elkészült. Minta: ${GestureVocabulary.baseLabel(base)}. " +
                "A mozdulatokat a Super DL menüjében állítod össze: Saját gesztusprofilok, Mozdulatok. " +
                "Fel és le a kész mozdulatok, jobbra megmondod, mit csináljanak."
        )
    }

    private fun openOneCustomProfile(id: String) {
        val profile = CustomGestureProfileStore.get(this, id) ?: run {
            say("Ez a profil már nincs meg.")
            return
        }
        showProfileMenu(profile.name, listOf(
            "Beállítás alapértelmezettként" to {
                if (ScreenReaderPrefs.selectCustomGestureProfile(this, id)) {
                    setTouchExploration(true)
                    say("Alapértelmezett gesztusprofil: ${profile.name}. Az alkalmazáshoz mentett külön séma megmarad.")
                } else {
                    say("Ez a profil ezen az Android-verzión nem kapcsolható be.")
                }
            },
            "Használat csak ebben az alkalmazásban" to {
                val pkg = currentPackage
                if (pkg == null) say("Nincs kiválasztott külső alkalmazás.")
                else saveAppGestureProfile(pkg, "custom:$id")
            },
            "Mozdulatok szerkesztése" to {
                say(
                    "A mozdulatokat a Super DL menüjében állítod: Haladó, Képernyőolvasó, " +
                        "Gesztusprofilok, Saját gesztusprofilok, Mozdulatok. " +
                        "Fel és le lépsz a kész mozdulatok között, jobbra megmondod, mit csináljanak."
                )
            },
            "Gyakorlás" to {
                if (AppGestureProfileStore.available(this).any { it.key == "custom:$id" }) {
                    CustomGestureProfileStore.setPractice(this, id)
                    setTouchExploration(true)
                    say(
                        "Gyakorlás. A mozdulatot és a parancsát mondom, nem hajtom végre. " +
                            "Négy ujjal egyszer koppintva befejezheted."
                    )
                } else {
                    say("A gyakorláshoz előbb be kell tudni kapcsolni a profilt.")
                }
            },
            "Súgó" to { say(GestureProfiles.summary(CustomGestureProfileStore.get(this, id) ?: profile)) },
            "Hozzárendelés törlése" to { openClearBindingList(id) },
            "Profil törlése" to {
                showProfileMenu("${profile.name} törlése.", listOf(
                    "Törlöm" to {
                        val wasActive = ScreenReaderPrefs.activeCustomId(this) == id
                        CustomGestureProfileStore.delete(this, id)
                        if (wasActive) {
                            val base = ScreenReaderGestureProfile.entries.firstOrNull { it.name == profile.base }
                                ?: ScreenReaderGestureProfile.SUPER_DL
                            ScreenReaderPrefs.selectGestureProfile(this, base)
                            setTouchExploration(true)
                        }
                        setTouchExploration(shouldRunInCurrentApp() && !keyboardSuspended)
                        say("${profile.name} törölve. Az érintett alkalmazások az alapértelmezett profilt követik.")
                    },
                    "Mégsem" to { say("A profil megmaradt.") }
                ))
            }
        ))
    }

    private fun openClearBindingList(profileId: String) {
        val profile = CustomGestureProfileStore.get(this, profileId) ?: return
        if (profile.bindings.isEmpty()) {
            say("Ebben a profilban nincs saját hozzárendelés. A minta szerint megy minden mozdulat.")
            return
        }
        val items = profile.bindings.map { binding ->
            "${GestureVocabulary.commandLabel(binding.command)}. ${GestureVocabulary.gestureLabel(binding.gesture)}." to {
                val current = CustomGestureProfileStore.get(this, profileId) ?: return@to
                CustomGestureProfileStore.save(this, GestureProfiles.clearCommand(current, binding.command))
                say("${GestureVocabulary.commandLabel(binding.command)} újra a minta szerint megy.")
            }
        }
        showProfileMenu("Melyik hozzárendelést töröljem?", items)
    }

    private fun startVoiceOverPractice() {
        if (editorWindowId != null || keyboardSuspended) {
            say("A gesztusgyakorláshoz zárd be a billentyűzetet.")
            return
        }
        stopContinuousReading()
        voiceOverPractice = true
        say("iPhone-stílusú gesztusgyakorlás. A felismert gesztusokat bemondom. Négyujjas egyszeri koppintással léphetsz ki.")
    }

    private fun finishVoiceOverPractice() {
        voiceOverPractice = false
        say("Gesztusgyakorlás bezárva.")
    }

    private fun openVoiceOverQuickSettings() {
        // A menüpontokat felolvassuk, ezért némításkor a beszédgesztus oldja fel előbb a némítást.
        if (tts?.outputMuted == true) {
            sounds?.play(ScreenReaderSounds.Sound.EDGE)
            return
        }
        showProfileMenu("Képernyőolvasó gyorsbeállításai", listOf(
            "Beszéd némítása" to { toggleVoiceOverSpeech() },
            "Szerkesztés" to { openEditingMenu() },
            "Bemondások előzményei" to { openSpeechHistory() },
            "Olvasási könyvjelzők" to { openReadingBookmarks() },
            "Gesztusgyakorlás" to { startVoiceOverPractice() },
            (if (screenCurtain == null) "Képernyőfüggöny bekapcsolása" else "Képernyőfüggöny kikapcsolása")
                to { toggleScreenCurtain() },
            "Beszédsebesség" to {
                profileReadingControl = ProfileReadingControl.SPEECH_RATE
                granularity = ReadingGranularity.ELEMENT
                say("Beszédsebesség. Fel gyorsít, le lassít.")
            },
            "Saját gesztusprofil" to { openCustomGestureMenu() },
            "Gesztussúgó" to { say(activeGestureHelp()) }
        ) + sharedReaderCommands() + listOf(
            "Kép felolvasása" to { readImageAtCursor() },
            "Keresés hanggal" to { searchByVoice() },
            "Keresés a képernyőn" to { openTypedScreenSearch() }
        ))
    }

    /**
     * A Super DL profil saját parancsai. A másik két profil a megszokott
     * mozdulatait megtartja, ezeket pedig szabad gesztusok és a menü is indítja.
     */
    private fun sharedReaderCommands(): List<Pair<String, () -> Unit>> = listOf(
        "Gesztusséma ehhez az alkalmazáshoz" to { openAppGestureProfileMenu() },
        "Műveletsor felvétele" to { toggleRouteRecording() },
        "Hangtérkép" to { playScreenMap() },
        "Hangtérkép nyelve" to { cycleScreenMapStyle() },
        "Színfelismerés" to { readColorsAtCursor() },
        "Hol vagyok" to { whereAmI() },
        "Elem elnevezése" to { labelCurrentElement() },
        "Szöveg másolása" to { copyCurrentToClipboard() },
        "Képernyő szöveges áttekintése" to { openScreenTextOverview() },
        "Látható képernyőszöveg másolása" to { copyVisibleScreenText() },
        (if (includeUnlabelledControls) "Névtelen vezérlők elrejtése" else "Névtelen vezérlők megjelenítése")
            to { toggleUnlabelledControls() },
        "Beillesztés" to { pasteFromClipboard() },
        "Hívás elutasítása vagy letétele" to { rejectOrEndCall() }
    )

    private fun openProfileActions() {
        showProfileMenu("Képernyőolvasó menü", listOf(
            "Felolvasás az elejétől" to { jumpTo(first = true); startContinuousReading() },
            "Felolvasás innen" to { startContinuousReading() },
            "Keresés a képernyőn" to { openTypedScreenSearch() },
            "Keresés hanggal" to { searchByVoice() },
            "Szerkesztés" to { openEditingMenu() },
            "Bemondások előzményei" to { openSpeechHistory() },
            "Olvasási könyvjelzők" to { openReadingBookmarks() },
            "Kijelölt elem feliratának felismerése" to { readImageAtCursor() },
            "Saját gesztusprofil" to { openCustomGestureMenu() },
            "Gesztussúgó" to { say(activeGestureHelp()) }
        ) + sharedReaderCommands())
    }

    /** Egyszeri pillanatkép; a jelszómezők a fölöttük aggregált szövegből is kimaradnak. */
    private fun visibleScreenText(): ScreenTextSnapshot.Result? {
        if (lockSuspended) { say("Zárolt képernyőről nem készül szöveges áttekintés."); return null }
        val root = activeRootOrFallback()
        if (root == null) { say("Az ablak szövege most nem érhető el."); return null }
        val display = ScreenReaderDisplay.size(this)
        val result = ScreenTextSnapshotReader.read(root, display.x, display.y)
        if (result.lines.isEmpty()) { say("Nincs másolható látható szöveg ebben az ablakban."); return null }
        return result
    }

    private fun openScreenTextOverview(saved: ScreenTextSnapshot.Result? = null) {
        stopContinuousReading()
        val snapshot = saved ?: visibleScreenText() ?: return
        val items = mutableListOf<Pair<String, () -> Unit>>(
            "Összes sor másolása" to { copyScreenSnapshot(snapshot) },
            "Áttekintés frissítése" to { openScreenTextOverview() }
        )
        snapshot.lines.forEachIndexed { position, text ->
            items += "${position + 1}. ${text.take(100)}" to {
                showProfileMenu("${position + 1}. sor", listOf(
                    "Teljes sor felolvasása" to { say(text) },
                    "Sor másolása" to { copyScreenSnapshot(ScreenTextSnapshot.Result(listOf(text), false)) },
                    "Vissza az áttekintéshez" to { openScreenTextOverview(snapshot) }
                ))
            }
        }
        val limit = if (snapshot.truncated) " Részleges áttekintés: elértem az olvasási korlátot." else ""
        showProfileMenu("Képernyő látható szövege. ${snapshot.lines.size} sor.$limit", items)
    }

    private fun copyVisibleScreenText() {
        stopContinuousReading()
        visibleScreenText()?.let { copyScreenSnapshot(it) }
    }

    private fun copyScreenSnapshot(snapshot: ScreenTextSnapshot.Result) {
        try {
            val clipboard = getSystemService(android.content.ClipboardManager::class.java)
                ?: error("Nincs vágólap")
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Super DL képernyőszöveg", snapshot.text))
            val limit = if (snapshot.truncated) " Az áttekintés részleges." else ""
            sounds?.play(ScreenReaderSounds.Sound.ACTIVATE)
            say("${snapshot.lines.size} sor másolva.$limit")
        } catch (_: Exception) {
            sounds?.play(ScreenReaderSounds.Sound.ERROR)
            say("A képernyőszöveg másolása nem sikerült.")
        }
    }

    private fun toggleUnlabelledControls() {
        val anchor = FocusAnchor.of(filtered.getOrNull(index), index)
        includeUnlabelledControls = !includeUnlabelledControls
        clearNodes()
        nodesStale = true
        ensureNodes()
        val found = FocusAnchor.findIn(anchor, filtered)
        if (found >= 0) index = found
        val state = if (includeUnlabelledControls) "megjelennek" else "rejtve maradnak"
        say("A névtelen vezérlők ebben az ablakban $state. ${filtered.size} bejárható elem.")
    }

    private fun openReadingBookmarks() {
        val window = readerWindow
        if (window == null) {
            say("Ehhez az ablakhoz nincs elérhető könyvjelző.")
            return
        }
        val items = mutableListOf<Pair<String, () -> Unit>>("Jelenlegi hely megjelölése" to { saveReadingBookmark(window) })
        val saved = readingBookmarks.asReversed().filter { it.window == window }
        saved.forEachIndexed { position, bookmark ->
            items.add("${position + 1}. ${bookmark.label.take(100)}" to { openReadingBookmark(bookmark) })
        }
        if (saved.isNotEmpty()) {
            items.add("Az ablak könyvjelzőinek törlése" to {
                readingBookmarks.removeAll { it.window == window }
                say("Az ablak könyvjelzői törölve.")
            })
        }
        showProfileMenu("Olvasási könyvjelzők. ${saved.size} mentett hely.", items)
    }

    @Suppress("DEPRECATION")
    private fun saveReadingBookmark(window: ReaderWindow) {
        ensureNodes()
        val node = filtered.getOrNull(index)
        if (readerWindow != window || node == null || node.windowId != window.id ||
            !ScreenReaderNavigator.refresh(node) || node.isEditable || node.isPassword
        ) {
            say("Ez az elem nem jelölhető meg.")
            return
        }
        val anchor = FocusAnchor.of(node, index)
        if (anchor == null || anchor.label.isBlank()) {
            say("Ezen az elemen nincs megjelölhető szöveg.")
            return
        }
        readingBookmarks.removeAll { it.window == window && it.node == node && it.anchor.label == anchor.label }
        if (readingBookmarks.size == 20) readingBookmarks.removeFirst()
        readingBookmarks.addLast(ReadingBookmark(window, AccessibilityNodeInfo.obtain(node), anchor, anchor.label))
        say("Olvasási könyvjelző mentve. ${anchor.label.take(100)}")
    }

    private fun openReadingBookmark(bookmark: ReadingBookmark) {
        showProfileMenu("Olvasási könyvjelző", listOf(
            "Ugrás a megjelölt helyre" to { jumpToReadingBookmark(bookmark) },
            "Könyvjelző törlése" to {
                readingBookmarks.remove(bookmark)
                say("Könyvjelző törölve.")
            },
            "Vissza a könyvjelzőkhöz" to { openReadingBookmarks() }
        ))
    }

    private fun matchesReadingBookmark(node: AccessibilityNodeInfo, bookmark: ReadingBookmark): Boolean =
        node.windowId == bookmark.window.id && !node.isPassword && !node.isEditable &&
            node.className?.toString().orEmpty() == bookmark.anchor.className &&
            (bookmark.anchor.viewId.isBlank() || node.viewIdResourceName == bookmark.anchor.viewId) &&
            ScreenReaderNavigator.labelOf(node).orEmpty() == bookmark.anchor.label

    private fun jumpToReadingBookmark(bookmark: ReadingBookmark) {
        if (readerWindow != bookmark.window || lockSuspended) {
            say("A könyvjelző ablaka már nem érhető el.")
            return
        }
        val generation = ++bookmarkJumpGeneration
        fun focusVisibleBookmark(): Boolean {
            clearNodes()
            ensureNodes()
            val target = nodes.firstOrNull { it == bookmark.node && matchesReadingBookmark(it, bookmark) }
                ?: nodes.singleOrNull { matchesReadingBookmark(it, bookmark) }
                ?: return false
            if (!ScreenReaderNavigator.refresh(target) || !matchesReadingBookmark(target, bookmark)) return false
            if (target !in filtered) {
                voiceOverGroups.clear()
                mode = NavigationMode.ALL
                applyFilter()
            }
            val position = filtered.indexOf(target)
            if (position < 0) return false
            cursorNavigation = null
            selectionMode = false
            index = position
            lastLabel = ScreenReaderNavigator.labelOf(target)
            markSystemFocus(target)
            prepareSegments(target, fromEnd = false)
            sayScreenContent(target, describeWithCustomLabel(target))
            return true
        }
        if (focusVisibleBookmark()) return
        val saved = bookmark.node
        if (ScreenReaderNavigator.refresh(saved) && matchesReadingBookmark(saved, bookmark) &&
            saved.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
        ) {
            fun retry(attempt: Int) {
                if (bookmarkJumpGeneration != generation || lockSuspended || readerWindow != bookmark.window) return
                if (focusVisibleBookmark()) return
                if (attempt < 3) handler.postDelayed({ retry(attempt + 1) }, 250L)
                else say("A megjelölt elem most nem érhető el.")
            }
            handler.postDelayed({ retry(1) }, 300L)
        } else {
            say("A megjelölt elem most nem érhető el.")
        }
    }

    private fun openSpeechHistory() {
        val recent = speechHistory.newestFirst()
        if (recent.isEmpty()) {
            say("Nincs visszahallgatható bemondás.")
            return
        }
        val items = recent.mapIndexed { index, entry ->
            val singleLine = entry.lineSequence().joinToString(" ")
            val preview = if (singleLine.length > 100) singleLine.take(100) + "…" else singleLine
            "${index + 1}. $preview" to { openSpeechHistoryEntry(entry) }
        }
        showProfileMenu("Bemondások előzményei", items + ("Előzmények törlése" to {
            speechHistory.clear()
            say("A bemondások előzményei törölve.")
        }))
    }

    private fun openSpeechHistoryEntry(entry: String) {
        showProfileMenu("Bemondás", listOf(
            "Teljes bemondás visszahallgatása" to { say(entry) },
            "Másolás a vágólapra" to {
                val clipboard = getSystemService(android.content.ClipboardManager::class.java)
                val copied = clipboard != null && runCatching {
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Super DL", entry))
                }.isSuccess
                say(if (copied) "A bemondás másolva." else "A bemondás másolása nem sikerült.")
            },
            "Vissza az előzményekhez" to { openSpeechHistory() }
        ))
    }

    private fun openTypedScreenSearch() {
        val window = readerWindow ?: return
        searchGeneration++
        searchOrigin = window
        try {
            startActivity(android.content.Intent(this, LabelInputActivity::class.java)
                .putExtra(LabelInputActivity.EXTRA_SCREEN_SEARCH, true)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: RuntimeException) {
            searchOrigin = null
            say("A keresőmező nem nyitható meg.")
        }
    }

    internal fun submitScreenSearch(query: String) {
        val origin = searchOrigin ?: return
        searchOrigin = null
        val generation = searchGeneration
        fun showWhenReturned(attempt: Int) {
            if (searchGeneration != generation || lockSuspended || !ScreenReaderPrefs.isEnabled(this)) return
            val root = activeRootOrFallback()
            if (touchModeActive && !keyboardSuspended && readerWindow == origin &&
                root?.windowId == origin.id
            ) {
                nodesStale = true
                val matcher = ScreenTextQuery.parse(query)
                if (matcher == null) {
                    say("Adj meg keresendő szöveget.")
                } else {
                    screenSearch = ScreenSearch(origin, matcher)
                    openProfileItemChooser(matcher)
                }
            } else if (attempt < 20) {
                handler.postDelayed({ showWhenReturned(attempt + 1) }, 150L)
            }
        }
        handler.postDelayed({ showWhenReturned(0) }, 150L)
    }

    private fun currentScreenSearch(): ScreenTextQuery? =
        screenSearch?.takeIf { it.window == readerWindow }?.query

    private fun screenSearchMatches(node: AccessibilityNodeInfo, query: ScreenTextQuery): Boolean =
        !node.isPassword && query.matches(documentElementLabel(node))

    private fun moveToScreenSearchResult(back: Boolean) {
        val query = currentScreenSearch()
        if (query == null) {
            say("Ehhez az ablakhoz nincs aktív keresés.")
            return
        }
        ensureNodes()
        val matches = filtered.indices.filter { screenSearchMatches(filtered[it], query) }
        val target = if (back) matches.lastOrNull { it < index } else matches.firstOrNull { it > index }
        fun focus(position: Int) {
            val node = focusRotorResult(position)
            val visible = filtered.indices.filter { screenSearchMatches(filtered[it], query) }
            say("${visible.indexOf(position) + 1}. találat a látható ${visible.size} közül. ${documentElementLabel(node)}")
        }
        if (target != null) {
            focus(target)
        } else {
            val message = if (back) "Nincs előző találat." else "Nincs következő találat."
            if (!searchScrolledRotorPages(back, { screenSearchMatches(it, query) }, ::focus, message)) {
                say(if (matches.isEmpty()) "Nincs találat." else message)
            }
        }
    }

    private fun focusRotorResult(position: Int): AccessibilityNodeInfo {
        index = position
        val node = filtered[position]
        lastLabel = ScreenReaderNavigator.labelOf(node)
        prepareSegments(node, fromEnd = false)
        return node
    }

    private fun searchScrolledRotorPages(
        back: Boolean,
        matches: (AccessibilityNodeInfo) -> Boolean,
        onMatch: (Int) -> Unit,
        noMatch: String
    ): Boolean {
        if (appliedGestureProfile != ScreenReaderGestureProfile.VOICE_OVER ||
            keyboardSuspended || !keyboardPassRegion.isEmpty || lockSuspended
        ) return false
        val origin = readerWindow ?: return false
        val start = filtered.getOrNull(index) ?: return false
        val group = voiceOverGroups.lastOrNull()?.node
        val verticalAction = if (back) AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
            else AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
        val genericAction = if (back) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        val owner = generateSequence(start) { it.parent }.take(16)
            .takeWhile { group == null || it == group || isInsideGroup(it, group) }
            .firstOrNull { node ->
                node.isScrollable && node.actionList.any { it.id == verticalAction || it.id == genericAction }
            } ?: return false
        val actions = owner.actionList
        val action = when {
            actions.any { it.id == verticalAction } -> verticalAction
            actions.any {
                it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id ||
                    it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id
            } -> return false
            else -> genericAction
        }
        val generation = ++rotorScrollGeneration
        val originalControl = profileReadingControl
        val visited = mutableSetOf<List<String>>()

        fun orderedPage(): List<IndexedValue<AccessibilityNodeInfo>> {
            val page = scrollableElements(owner)
            return if (back) page.asReversed() else page
        }

        fun scroll(pageNumber: Int): Boolean {
            val oldKeys = orderedPage().map { pageElementKey(it.value) }
            if (oldKeys.isEmpty() || !visited.add(oldKeys) ||
                !runCatching { owner.performAction(action) }.getOrDefault(false)
            ) return false

            fun waitForScroll(attempt: Int) {
                if (rotorScrollGeneration != generation || readerWindow != origin || lockSuspended ||
                    profileReadingControl != originalControl || keyboardSuspended || !keyboardPassRegion.isEmpty
                ) return
                clearNodes()
                ensureNodes()
                val page = orderedPage()
                val keys = page.map { pageElementKey(it.value) }
                val firstNew = ContinuousPageOverlap.firstUnread(oldKeys, keys)
                if (firstNew == null || keys in visited) {
                    if (attempt < 3) handler.postDelayed({ waitForScroll(attempt + 1) }, 250L)
                    else say(noMatch)
                    return
                }
                val result = page.subList(firstNew, page.size).firstOrNull { matches(it.value) }
                if (result != null) {
                    sounds?.play(if (back) ScreenReaderSounds.Sound.SCROLL_UP else ScreenReaderSounds.Sound.SCROLL_DOWN)
                    onMatch(result.index)
                    return
                }
                focusRotorResult(page.last().index)
                if (pageNumber < 3) {
                    if (!scroll(pageNumber + 1)) say(noMatch)
                } else {
                    say("A következő három képernyőn ebben az irányban nincs találat. Söpréssel tovább kereshetsz.")
                }
            }

            handler.postDelayed({ waitForScroll(1) }, 350L)
            return true
        }

        return scroll(1)
    }

    private fun matchesProfileControl(node: AccessibilityNodeInfo, control: ProfileReadingControl): Boolean =
        control.structure?.matches(node) ?: control.filter?.let { ScreenReaderFilter.matches(node, it) } ?: true

    private fun documentElementLabel(node: AccessibilityNodeInfo, structure: DocumentStructure? = null): String {
        val type = structure ?: DocumentStructure.entries.firstOrNull { it.matches(node) }
        return if (type != null && ScreenReaderNavigator.labelOf(node).isNullOrBlank()) type.fallback
            else describeWithCustomLabel(node)
    }

    private fun openDocumentElementChooser() {
        ensureNodes()
        val items = mutableListOf<Pair<String, () -> Unit>>("Minden elem" to { openProfileItemChooser() })
        for (control in ProfileReadingControl.entries) {
            if (control.filter == null && control.structure == null) continue
            val count = filtered.count { !it.isPassword && matchesProfileControl(it, control) }
            if (count > 0) items.add("${control.label}. $count elem." to { openProfileItemChooser(control = control) })
        }
        currentScreenSearch()?.let { query ->
            val count = filtered.count { screenSearchMatches(it, query) }
            if (count > 0) items.add("Keresési találatok. $count elem." to { openProfileItemChooser(query) })
            items.add("Keresés törlése" to {
                screenSearch = null
                if (profileReadingControl == ProfileReadingControl.SEARCH_RESULTS) {
                    profileReadingControl = ProfileReadingControl.DEFAULT
                }
                say("Keresés törölve.")
            })
        }
        items.add("Keresés a képernyőn" to { openTypedScreenSearch() })
        showProfileMenu("Elemválasztó", items)
    }

    @Suppress("DEPRECATION")
    private fun openProfileItemChooser(query: ScreenTextQuery? = null, control: ProfileReadingControl? = null) {
        val origin = readerWindow
        ensureNodes()
        val items = filtered.mapIndexedNotNull { position, node ->
            if (node.isPassword) return@mapIndexedNotNull null
            if (control != null && !matchesProfileControl(node, control)) return@mapIndexedNotNull null
            val name = documentElementLabel(node, control?.structure).takeIf { it.isNotBlank() }
                ?: return@mapIndexedNotNull null
            if (query != null && !query.matches(name)) return@mapIndexedNotNull null
            val anchor = FocusAnchor.of(node, position)
            val selected = AccessibilityNodeInfo.obtain(node)
            name to {
                ensureNodes()
                val candidates = if (readerWindow == origin) filtered.withIndex().filter { (_, candidate) ->
                    !candidate.isPassword && (control == null || matchesProfileControl(candidate, control)) &&
                        (query == null || screenSearchMatches(candidate, query))
                } else emptyList()
                val target = candidates.firstOrNull { it.value == selected && ScreenReaderNavigator.refresh(it.value) }
                    ?: anchor?.let { saved ->
                        candidates.singleOrNull { (_, candidate) ->
                            candidate.className?.toString().orEmpty() == saved.className &&
                                (saved.viewId.isBlank() || candidate.viewIdResourceName == saved.viewId) &&
                                ScreenReaderNavigator.labelOf(candidate).orEmpty() == saved.label
                        }
                    }
                if (target != null) {
                    index = target.index
                    if (query != null && appliedGestureProfile == ScreenReaderGestureProfile.VOICE_OVER) {
                        profileReadingControl = ProfileReadingControl.SEARCH_RESULTS
                        granularity = ReadingGranularity.ELEMENT
                        selectionMode = false
                        cursorNavigation = null
                        rotorAction = null
                    }
                    val current = target.value
                    lastLabel = ScreenReaderNavigator.labelOf(current)
                    prepareSegments(current, fromEnd = false)
                    sayScreenContent(current, documentElementLabel(current, control?.structure))
                } else say("Ez az elem már nem érhető el.")
            }
        }
        if (items.isEmpty()) say(if (query == null) "Nincs választható elem." else "Nincs találat.")
        else showProfileMenu(control?.label ?: if (query == null) "Elemválasztó" else "${items.size} találat", items)
    }

    private fun showProfileMenu(title: String, items: List<Pair<String, () -> Unit>>) {
        if (items.isEmpty()) { say("Nincs választható menüpont."); return }
        profileMenu = items
        profileMenuIndex = 0
        val help = if (effectiveGestureProfile() == ScreenReaderGestureProfile.SUPER_DL) {
            "Fel vagy le választás. Jobbra megnyitás, balra vissza."
        } else "Jobbra vagy balra lépés. Dupla koppintás a választáshoz."
        say("$title. ${items.first().first}. $help")
    }

    private fun closeProfileMenu() {
        profileMenu = emptyList()
        say("Menü bezárva.")
    }

    private fun handleProfileMenuGesture(gesture: Int): Boolean {
        if (profileMenu.isEmpty()) return false
        val native = effectiveGestureProfile() == ScreenReaderGestureProfile.SUPER_DL
        val menuGesture = if (native) com.superdl.launcher.gestures.AccessibilityGestureMap.toNormal(gesture)
            else gesture
        val action = ReaderMenuNavigation.action(native, GestureKeys.keyOf(menuGesture))
        when (action) {
            ReaderMenuNavigation.Action.NEXT, ReaderMenuNavigation.Action.PREVIOUS -> {
                val step = if (action == ReaderMenuNavigation.Action.NEXT) 1 else -1
                profileMenuIndex = (profileMenuIndex + step + profileMenu.size) % profileMenu.size
                say(profileMenu[profileMenuIndex].first)
            }
            ReaderMenuNavigation.Action.ACTIVATE -> {
                val selected = profileMenu[profileMenuIndex].second
                profileMenu = emptyList()
                selected()
            }
            ReaderMenuNavigation.Action.CLOSE -> closeProfileMenu()
            null -> Unit
        }
        return true
    }

    private fun openEditingFromRotor(): Boolean {
        if (profileReadingControl != ProfileReadingControl.EDITING) return false
        cursorNavigation = null
        openEditingMenu()
        return true
    }

    private fun hasEditingOptions(node: AccessibilityNodeInfo): Boolean =
        node.isEditable || (!node.isPassword && !ScreenReaderNavigator.labelOf(node).isNullOrBlank())

    @Suppress("DEPRECATION")
    private fun openEditingMenu() {
        ensureNodes()
        val node = filtered.getOrNull(index)
        if (node == null || !ScreenReaderNavigator.refresh(node) || !hasEditingOptions(node)) {
            say("Ezen az elemen nincs szerkeszthető vagy másolható szöveg.")
            return
        }
        val owner = AccessibilityNodeInfo.obtain(node)
        val items = mutableListOf<Pair<String, () -> Unit>>()
        fun add(label: String, command: (AccessibilityNodeInfo) -> Unit) {
            items.add(label to {
                ensureNodes()
                val current = filtered.getOrNull(index)
                if (current == null || current != owner || !ScreenReaderNavigator.refresh(current)) {
                    say("A kijelölt elem már nem érhető el.")
                } else command(current)
            })
        }
        if (!node.isPassword) {
            if (selectedEditorRange(node) != null) {
                add("Kijelölt szöveg felolvasása") { current ->
                    val selection = selectedEditorRange(current)
                    if (selection == null) say("Nincs kijelölt szöveg.")
                    else say(current.text.subSequence(selection.first, selection.last + 1).toString())
                }
                if (node.isEditable && node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_SELECTION }) {
                    add("Kijelölés megszüntetése") { current ->
                        val end = current.textSelectionEnd
                        if (selectedEditorRange(current) != null && setEditorSelection(current, end)) {
                            selectionMode = false
                            say("A kijelölés megszűnt.")
                        } else say("A kijelölés megszüntetése nem sikerült.")
                    }
                }
            }
            if (!ScreenReaderNavigator.labelOf(node).isNullOrBlank()) {
                add("Másolás") { current ->
                    if (current.textSelectionStart >= 0 && current.textSelectionEnd >= 0 &&
                        current.textSelectionStart != current.textSelectionEnd
                    ) {
                        if (copySelection(current) != null) say("A kijelölt szöveg másolva.")
                        else say("A kijelölt szöveg másolása nem sikerült.")
                    } else copyCurrentToClipboard()
                }
            }
            if (node.isEditable && node.textSelectionStart >= 0 && node.textSelectionEnd >= 0 &&
                node.textSelectionStart != node.textSelectionEnd &&
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CUT }
            ) {
                add("Kivágás") { editProfileSelection(cut = true) }
            }
            if (!node.text.isNullOrEmpty() && (node.isEditable ||
                    node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_SELECTION })) {
                add("Összes kijelölése") { current ->
                    val length = current.text?.length ?: 0
                    val args = android.os.Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, length)
                    }
                    if (length > 0 && current.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)) {
                        selectionMode = false
                        say("Az összes szöveg kijelölve.")
                    } else say("Itt nem sikerült kijelölni a teljes szöveget.")
                }
                if (node.isEditable && selectionMode) {
                    add("Kijelölés lezárása") {
                        selectionMode = false
                        say("Kijelölés lezárva.")
                    }
                } else if (node.isEditable) {
                    add("Részleges kijelölés karakterenként") {
                        startEditingSelection(ReadingGranularity.CHARACTER, "karakterenként")
                    }
                    if ((node.movementGranularities and AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD) != 0) {
                        add("Részleges kijelölés szavanként") {
                            startEditingSelection(ReadingGranularity.WORD, "szavanként")
                        }
                    }
                }
            }
        }
        if (node.isEditable) {
            add("Beillesztés") { pasteFromClipboard() }
            if (!node.isPassword && !node.text.isNullOrEmpty() &&
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_SELECTION }
            ) {
                add("Kurzor a szöveg elejére") { moveEditingCursor(it, toEnd = false) }
                add("Kurzor a szöveg végére") { moveEditingCursor(it, toEnd = true) }
                for ((unit, label) in listOf(
                    ReadingGranularity.CHARACTER to "karakterenként",
                    ReadingGranularity.WORD to "szavanként",
                    ReadingGranularity.LINE to "soronként"
                )) {
                    if ((node.movementGranularities and editorMovementGranularity(unit)) != 0) {
                        add("Kurzor mozgatása $label") { current ->
                            selectionMode = false
                            cursorNavigation = CursorNavigation(AccessibilityNodeInfo.obtain(current), unit)
                            say("Fel vagy le söpréssel $label mozgathatod a kurzort. Dupla koppintással visszatérhetsz a Szerkesztés menübe.")
                        }
                    }
                }
            }
        }
        if (items.isEmpty()) say("Itt nincs elérhető szerkesztési művelet.")
        else showProfileMenu("Szerkesztés", items)
    }

    private fun moveEditingCursor(node: AccessibilityNodeInfo, toEnd: Boolean) {
        if (!node.isEditable || node.isPassword || node.text.isNullOrEmpty()) {
            say("Itt nem mozgatható a kurzor.")
            return
        }
        val position = if (toEnd) node.text.length else 0
        if (setEditorSelection(node, position)) {
            selectionMode = false
            nodesStale = true
            say(if (toEnd) "A kurzor a szöveg végén van." else "A kurzor a szöveg elején van.")
        } else {
            say("A kurzor mozgatása nem sikerült.")
        }
    }

    private fun selectedEditorRange(node: AccessibilityNodeInfo): IntRange? {
        if (node.isPassword) return null
        val length = node.text?.length ?: return null
        val from = minOf(node.textSelectionStart, node.textSelectionEnd)
        val to = maxOf(node.textSelectionStart, node.textSelectionEnd)
        return if (from >= 0 && to <= length && from < to) from until to else null
    }

    private fun setEditorSelection(node: AccessibilityNodeInfo, position: Int): Boolean {
        val args = android.os.Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, position)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, position)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
    }

    private fun stepEditingCursor(navigation: CursorNavigation, forward: Boolean) {
        ensureNodes()
        val node = filtered.getOrNull(index)
        if (node == null || node != navigation.owner || !ScreenReaderNavigator.refresh(node) ||
            !node.isEditable || node.isPassword
        ) {
            cursorNavigation = null
            say("A szerkesztőmező már nem érhető el.")
            return
        }
        val previous = node.textSelectionEnd
        if (!performEditorMovement(node, forward, navigation.unit, extend = false)) {
            say("A kurzor ebbe az irányba nem mozgatható.")
            return
        }
        val current = if (ScreenReaderNavigator.refresh(node)) node.textSelectionEnd else -1
        val text = node.text
        val moved = if (text != null && previous in 0..text.length && current in 0..text.length) {
            text.subSequence(minOf(previous, current), maxOf(previous, current)).toString()
        } else ""
        say(when {
            moved == " " -> "szóköz"
            moved == "\n" -> "új sor"
            moved.isNotBlank() -> moved
            else -> "Kurzor elmozdítva."
        })
    }

    private fun startEditingSelection(unit: ReadingGranularity, spokenUnit: String) {
        editingSelectionUnit = unit
        selectionMode = true
        say("Fel vagy le söpréssel $spokenUnit jelölhetsz ki. Dupla koppintással újra megnyithatod a Szerkesztés menüt.")
    }

    private fun namedRotorActions(node: AccessibilityNodeInfo): List<AccessibilityNodeInfo.AccessibilityAction> =
        if (node.isPassword) emptyList()
        else node.actionList.filter { !it.label.isNullOrBlank() }.distinctBy { it.id }

    @Suppress("DEPRECATION")
    private fun selectRotorAction(back: Boolean) {
        ensureNodes()
        val node = filtered.getOrNull(index)
        val actions = node?.let(::namedRotorActions).orEmpty()
        if (node == null || actions.isEmpty()) {
            rotorAction = null
            say("Ezen az elemen nincs külön művelet.")
            return
        }
        val previous = rotorAction?.takeIf { it.owner == node }
        val position = actions.indexOfFirst {
            previous != null && it.id == previous.id && it.label.toString() == previous.label
        }
        val next = if (position < 0) {
            if (back) actions.lastIndex else 0
        } else (position + (if (back) -1 else 1) + actions.size) % actions.size
        val action = actions[next]
        val label = action.label.toString()
        rotorAction = RotorAction(AccessibilityNodeInfo.obtain(node), action.id, label)
        say("$label. ${next + 1} / ${actions.size}. Dupla koppintás a végrehajtáshoz.")
    }

    private fun performRotorAction(): Boolean {
        if (profileReadingControl != ProfileReadingControl.ACTIONS) return false
        val selected = rotorAction ?: return false
        rotorAction = null
        ensureNodes()
        val node = filtered.getOrNull(index)
        val available = node != null && node == selected.owner && ScreenReaderNavigator.refresh(node) &&
            namedRotorActions(node).any { it.id == selected.id && it.label.toString() == selected.label }
        if (!available || node?.performAction(selected.id) != true) {
            say("A kiválasztott művelet már nem érhető el.")
        } else {
            nodesStale = true
            sounds?.play(ScreenReaderSounds.Sound.ACTIVATE)
        }
        return true
    }

    private fun cycleReadingControl(forward: Boolean) {
        rotorScrollGeneration++
        stopContinuousReading()
        ensureNodes()
        val controls = ProfileReadingControl.entries.filter { control ->
            when {
                control == ProfileReadingControl.SENTENCES || control == ProfileReadingControl.PARAGRAPHS ->
                    appliedGestureProfile == ScreenReaderGestureProfile.VOICE_OVER
                control == ProfileReadingControl.SEARCH_RESULTS ->
                    appliedGestureProfile == ScreenReaderGestureProfile.VOICE_OVER &&
                        currentScreenSearch()?.let { query -> filtered.any { screenSearchMatches(it, query) } } == true
                control == ProfileReadingControl.ACTIONS ->
                    appliedGestureProfile == ScreenReaderGestureProfile.VOICE_OVER &&
                        filtered.getOrNull(index)?.let { namedRotorActions(it).isNotEmpty() } == true
                control == ProfileReadingControl.EDITING ->
                    appliedGestureProfile == ScreenReaderGestureProfile.VOICE_OVER &&
                        filtered.getOrNull(index)?.let(::hasEditingOptions) == true
                control == ProfileReadingControl.TABLE_ROWS || control == ProfileReadingControl.TABLE_COLUMNS ->
                    filtered.getOrNull(index)?.let(ScreenReaderTable::tableOf) != null
                control.structure != null -> appliedGestureProfile == ScreenReaderGestureProfile.VOICE_OVER &&
                    filtered.any { matchesProfileControl(it, control) }
                control.filter != null -> filtered.any { matchesProfileControl(it, control) }
                else -> true
            }
        }
        val current = controls.indexOf(profileReadingControl).coerceAtLeast(0)
        val step = if (forward) 1 else -1
        profileReadingControl = controls[(current + step + controls.size) % controls.size]
        cursorNavigation = null
        rotorAction = null
        granularity = profileReadingControl.unit
        filtered.getOrNull(index)?.let { prepareSegments(it, fromEnd = false) }
        say(profileReadingControl.label)
    }

    private fun scrollProfileHorizontally(left: Boolean) {
        ensureNodes()
        val id = if (left) AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id
            else AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id
        val node = filtered.getOrNull(index)
        val scrollable = generateSequence(node) { it.parent }.firstOrNull { it.isScrollable }
            ?: ScreenReaderNavigator.findScrollable(activeRootOrFallback())
        if (scrollable?.performAction(id) == true) {
            nodesStale = true
        } else {
            sounds?.play(ScreenReaderSounds.Sound.EDGE)
        }
    }

    private fun jumpTo(first: Boolean) {
        stopContinuousReading()
        ensureNodes()
        if (filtered.isEmpty()) {
            sounds?.play(ScreenReaderSounds.Sound.EDGE)
            sayWarning("Nincs felolvasható elem.")
            return
        }
        index = if (first) 0 else filtered.lastIndex
        sounds?.play(
            if (first) ScreenReaderSounds.Sound.FIRST else ScreenReaderSounds.Sound.LAST
        )
        val node = filtered[index]
        lastLabel = ScreenReaderNavigator.labelOf(node)
        prepareSegments(node, fromEnd = false)
        say(
            (if (first) "Első elem. " else "Utolsó elem. ") +
                "${ScreenReaderNavigator.describe(node)}. ${index + 1} / ${filtered.size}"
        )
    }

    private fun goHome() {
        sounds?.play(ScreenReaderSounds.Sound.HOME)
        tts?.speak("Kezdőképernyő.")
        performGlobalAction(GLOBAL_ACTION_HOME)
        clearNodes()
        index = 0
    }

    private fun openRecents() {
        sounds?.play(ScreenReaderSounds.Sound.RECENTS)
        tts?.speak("Legutóbbi alkalmazások.")
        performGlobalAction(GLOBAL_ACTION_RECENTS)
        clearNodes()
        index = 0
    }

    private fun openNotifications() {
        sounds?.play(ScreenReaderSounds.Sound.NOTIFICATIONS)
        tts?.speak("Értesítések.")
        performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        clearNodes()
        index = 0
        lastLabel = null
        // A sáv lehúzása után ELOLVASSUK az első értesítést — enélkül csak
        // annyit hallanál, hogy "Értesítések", és magadnak kellene keresgélni.
        handler.postDelayed({
            nodesStale = true
            ensureNodes()
            if (filtered.isEmpty()) {
                say("Nincs értesítés.")
            } else {
                say("${filtered.size} elem. ${ScreenReaderNavigator.describe(filtered[0])}")
            }
        }, 700L)
    }

    /** Hosszan nyomás: a rejtett lehetőségek (törlés, megosztás) előhívása. */
    private fun longPressCurrent() {
        ensureNodes()
        val node = filtered.getOrNull(index)
        if (node == null) {
            tts?.speak("Nincs kiválasztott elem.")
            return
        }
        val ok = longPressNode(node)
        if (ok) {
            recordStep(com.superdl.launcher.macro.TaskStep.Action.LONG_CLICK, node)
            sounds?.play(ScreenReaderSounds.Sound.LONG_PRESS)
            tts?.speak("Hosszan megnyomva.")
            clearNodes()
        } else {
            sounds?.play(ScreenReaderSounds.Sound.ERROR)
            tts?.speak("Ezen az elemen nincs hosszan nyomás.")
        }
    }

    // ── TUNING MŰVELETEK ────────────────────────────────────────────────────

    /**
     * Navigációs mód váltása. Bemondja a módot ÉS azt, hány elem van benne —
     * így rögtön tudod, van-e értelme ott lépkedni.
     */
    fun switchMode(forward: Boolean) {
        stopContinuousReading()
        mode = if (forward) NavigationMode.next(mode) else NavigationMode.previous(mode)
        rememberAppSettings()   // ehhez az alkalmazáshoz megjegyezzük
        nodesStale = true
        ensureNodes()
        // MIÉRT: az ensureNodes() torlódás-gátlás miatt korán kiléphet — ilyenkor
        // a szűrt lista még a RÉGI módé maradna.
        applyFilter()
        index = 0
        segments = emptyList()
        segmentIndex = 0
        sounds?.play(ScreenReaderSounds.Sound.RECENTS)
        if (filtered.isEmpty()) {
            // ÜRES MÓD: ezt meg KELL mondani, különben a felhasználó azt hinné,
            // elromlott valami. Natív alkalmazásokban a "címsor" és a
            // "hivatkozás" fogalom gyakran nem is létezik.
            say("${mode.label}: nincs ilyen elem ezen a képernyőn.")
        } else {
            say("${mode.label}. ${filtered.size} darab.")
            filtered.firstOrNull()?.let {
                lastLabel = ScreenReaderNavigator.labelOf(it)
                prepareSegments(it, fromEnd = false)
                tts?.speakAdd(ScreenReaderNavigator.describe(it))
            }
        }
    }

    /** Olvasási részletesség váltása (elem > mondat > szó > betű). */
    fun switchGranularity(finer: Boolean) {
        stopContinuousReading()
        val previous = granularity
        granularity = if (finer) {
            ReadingGranularity.finer(granularity)
        } else {
            ReadingGranularity.coarser(granularity)
        }
        sounds?.play(ScreenReaderSounds.Sound.FIELD)
        if (granularity == previous) {
            say(
                if (finer) "Ez a legrészletesebb: betűnként."
                else "Ez a legdurvább: elemenként."
            )
            return
        }
        say("Olvasás: ${granularity.label}.")
        rememberAppSettings()   // ehhez az alkalmazáshoz megjegyezzük
        // Az aktuális elem szövegét újra felbontjuk az új részletességre.
        filtered.getOrNull(index)?.let { prepareSegments(it, fromEnd = false) }
    }

    /**
     * FOLYAMATOS OLVASÁS: az aktuális elemtől végigolvassa a képernyőt.
     * Bármely gesztus megállítja.
     */
    fun startContinuousReading() = beginContinuousReading(resume = false)

    private fun beginContinuousReading(resume: Boolean) {
        val motor = tts ?: return
        if (motor.outputMuted) return
        if (!resume || continuousPosition == null) {
            continuousPosition = null
            continuousScrollOwner = null
            continuousPageHistory.clear()
        }
        ensureNodes()
        if (filtered.isEmpty()) {
            sayWarning("Nincs mit felolvasni.")
            return
        }
        if (resume) {
            val saved = continuousPosition
            val position = saved?.let { filtered.indexOf(it.node) } ?: -1
            if (position >= 0) index = position
            else continuousPosition = null
        }
        applySpeechRate()
        continuousReading = true
        val run = ++continuousRun
        sounds?.play(ScreenReaderSounds.Sound.SCROLL_DOWN)
        readNextContinuous(run)
    }

    private fun readNextContinuous(run: Long) {
        if (!continuousReading || continuousRun != run) return
        val node = filtered.getOrNull(index)
        if (node == null) {
            finishContinuousReading()
            return
        }
        val text = if (node.isPassword) "Jelszómező." else documentElementLabel(node)
        val checkpoint = continuousPosition?.takeIf { it.node == node && it.text == text }
            ?: ReadingPosition(node, text, ScreenReaderFilter.segments(text, ReadingGranularity.SENTENCE), 0)
        continuousPosition = checkpoint
        val part = checkpoint.parts.getOrNull(checkpoint.part)
        if (part == null) {
            advanceContinuousReading(run, checkpoint)
            return
        }
        lastSpoken = part
        rememberScreenContent(node, part)
        tts?.speakThen(part) { advanceContinuousReading(run, checkpoint) }
    }

    private fun advanceContinuousReading(run: Long, checkpoint: ReadingPosition) {
        if (!continuousReading || continuousRun != run) return
        if (checkpoint.part < checkpoint.parts.lastIndex) {
            continuousPosition = checkpoint.copy(part = checkpoint.part + 1)
        } else {
            continuousPosition = null
            val owner = continuousScrollOwner
            val next = (index + 1 until filtered.size).firstOrNull {
                owner == null || isInsideGroup(filtered[it], owner)
            }
            if (next == null) {
                if (!scrollContinuousReading(run, checkpoint.node)) finishContinuousReading()
                return
            }
            index = next
        }
        handler.post { readNextContinuous(run) }
    }

    private fun scrollContinuousReading(run: Long, lastNode: AccessibilityNodeInfo): Boolean {
        if (appliedGestureProfile != ScreenReaderGestureProfile.VOICE_OVER || keyboardSuspended ||
            !keyboardPassRegion.isEmpty || lockSuspended
        ) return false
        val origin = readerWindow ?: return false
        val group = voiceOverGroups.lastOrNull()?.node
        val owner = continuousScrollOwner ?: generateSequence(lastNode) { it.parent }.take(16)
            .takeWhile { group == null || it == group || isInsideGroup(it, group) }
            .firstOrNull { candidate ->
                candidate.isScrollable && candidate.actionList.any { action ->
                    action.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id ||
                        action.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                }
            } ?: return false
        val previousPage = scrollableElements(owner).map { pageElementKey(it.value) }
        if (previousPage.isEmpty()) return false
        val down = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
        val action = when {
            owner.actionList.any { it.id == down } -> down
            owner.actionList.any {
                it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id ||
                    it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id
            } -> return false
            else -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        }
        if (!runCatching { owner.performAction(action) }.getOrDefault(false)) return false
        continuousScrollOwner = owner
        if (continuousPageHistory.size >= 8) continuousPageHistory.removeFirst()
        continuousPageHistory.addLast(previousPage)

        fun waitForPage(attempt: Int) {
            if (!continuousReading || continuousRun != run) return
            if (readerWindow != origin || lockSuspended || !keyboardPassRegion.isEmpty) {
                stopContinuousReading()
                return
            }
            clearNodes()
            ensureNodes()
            val page = scrollableElements(owner)
            val keys = page.map { pageElementKey(it.value) }
            val start = ContinuousPageOverlap.firstUnread(previousPage, keys)
            if (start != null && keys !in continuousPageHistory) {
                index = page[start].index
                sounds?.play(ScreenReaderSounds.Sound.SCROLL_DOWN)
                readNextContinuous(run)
            } else if (attempt < 4) {
                handler.postDelayed({ waitForPage(attempt + 1) }, 250L)
            } else {
                finishContinuousReading()
            }
        }
        handler.postDelayed({ waitForPage(1) }, 350L)
        return true
    }

    private fun scrollableElements(owner: AccessibilityNodeInfo): List<IndexedValue<AccessibilityNodeInfo>> =
        filtered.withIndex().filter { isInsideGroup(it.value, owner) }

    private fun pageElementKey(node: AccessibilityNodeInfo): String {
        val item = node.collectionItemInfo
        val label = if (node.isPassword) "" else ScreenReaderNavigator.labelOf(node).orEmpty()
        return listOf(node.className, node.viewIdResourceName, item?.rowIndex, item?.columnIndex, label)
            .joinToString("\u0000")
    }

    private fun finishContinuousReading() {
        stopContinuousReading()
        sayInfo("A képernyő végére értem.")
    }

    private fun stopContinuousReading() {
        if (!continuousReading) return
        continuousReading = false
        continuousRun++
        if (!profileReadingPaused) {
            continuousPosition = null
            continuousScrollOwner = null
            continuousPageHistory.clear()
        }
        android.util.Log.i(ScreenReaderPrefs.TAG, "folyamatos olvasas megallitva")
    }

    /** "Hol vagyok?" — alkalmazás, mód, pozíció egy mozdulattal. */
    fun whereAmI() {
        stopContinuousReading()
        ensureNodes()
        val app = currentPackage?.let { appLabelOf(it) } ?: "ismeretlen alkalmazás"
        val position = if (filtered.isEmpty()) {
            "nincs felolvasható elem"
        } else {
            "${index + 1}. elem a ${filtered.size}-ből, ${positionPercent()} százaléknál"
        }
        sounds?.play(ScreenReaderSounds.Sound.HOME)
        say("$app. Mód: ${mode.label}. Olvasás: ${granularity.label}. $position.")
    }

    /** Az utolsó kimondott szöveg megismétlése — ha nem értetted. */
    fun repeatLast() {
        stopContinuousReading()
        if (lastSpoken.isBlank()) {
            say("Nincs mit megismételni.")
        } else {
            sounds?.play(ScreenReaderSounds.Sound.PREV)
            tts?.speak(lastSpoken)
        }
    }

    /**
     * KERESÉS A KÉPERNYŐN — kimondod, mit keresel, és odaugrik.
     *
     * Hosszú listákban (névjegyek, beállítások, weboldal) sokkal gyorsabb, mint
     * végiglépkedni. A SuperDL saját hangbevitelét használja.
     */
    fun searchByVoice() {
        stopContinuousReading()
        val vi = voiceInput ?: run {
            say("A keresés most nem érhető el.")
            return
        }
        if (!vi.isAvailable()) {
            say("A hangfelismerés nem érhető el ezen a készüléken.")
            return
        }
        sounds?.play(ScreenReaderSounds.Sound.FIELD)
        vi.listenPrompt(
            prompt = "Mit keresel a képernyőn?",
            onResult = { text -> jumpToText(text) },
            onError = {
                sounds?.play(ScreenReaderSounds.Sound.ERROR)
                say("Nem értettem.")
            }
        )
    }

    /** Az első olyan elemre ugrik, ami tartalmazza a keresett szöveget. */
    private fun jumpToText(query: String) {
        val needle = query.trim().lowercase()
        if (needle.isBlank()) {
            say("Nem értettem, mit keresel.")
            return
        }
        // A kereséshez a TELJES listát nézzük, ne csak a szűrt módot — különben
        // a találat "eltűnne", ha épp gomb-módban vagy.
        nodesStale = true
        ensureNodes()
        val target = nodes.indexOfFirst {
            ScreenReaderNavigator.labelOf(it)?.lowercase()?.contains(needle) == true
        }
        if (target < 0) {
            sounds?.play(ScreenReaderSounds.Sound.ERROR)
            say("Nincs találat erre: $query.")
            return
        }
        // Ha a találat nem szerepel az aktuális módban, visszaváltunk MINDEN
        // elemre — így a felhasználó biztosan eljut hozzá.
        val node = nodes[target]
        if (!ScreenReaderFilter.matches(node, mode)) {
            mode = NavigationMode.ALL
            applyFilter()
            tts?.speak("Váltás minden elemre.")
        }
        index = filtered.indexOf(node).coerceAtLeast(0)
        lastLabel = ScreenReaderNavigator.labelOf(node)
        prepareSegments(node, fromEnd = false)
        sounds?.play(ScreenReaderSounds.Sound.FIRST)
        say("Találat: ${ScreenReaderNavigator.describe(node)}")
    }

    /**
     * KÉPFELOLVASÁS: mi van a kiválasztott képen?
     * A telefon lefényképezi a képernyőt, kivágja az elemet, és HELYBEN
     * elolvassa a rajta lévő szöveget — a kép nem megy sehova.
     */
    fun readImageAtCursor() {
        stopContinuousReading()
        val reader = imageReader
        if (reader == null || !reader.isAvailable()) {
            say("A képfelolvasás ezen a rendszeren nem érhető el.")
            return
        }
        ensureNodes()
        val node = filtered.getOrNull(index)
        if (node == null || node.isPassword || getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked != false) {
            say("Nincs felolvasható kijelölt elem.")
            return
        }
        val windowId = node.windowId
        val request = ++imageReadRequest
        sounds?.play(ScreenReaderSounds.Sound.FIELD)
        say("Kép olvasása.")
        reader.readImage(node) { result ->
            handler.post {
                if (request != imageReadRequest || !touchModeActive ||
                    getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked != false ||
                    activeRootOrFallback()?.windowId != windowId ||
                    filtered.getOrNull(index) != node
                ) return@post
                imageReadRequest++
                val text = result.getOrNull()
                if (text == null) {
                    say("A kijelölt elem képét nem sikerült feldolgozni.")
                } else if (text.isBlank()) {
                    sounds?.play(ScreenReaderSounds.Sound.EDGE)
                    say("Ezen a képen nincs olvasható szöveg.")
                } else {
                    sounds?.play(ScreenReaderSounds.Sound.ACTIVATE)
                    say("A képen ez olvasható: $text")
                }
            }
        }
    }

    /**
     * SAJÁT ELNEVEZÉS: a névtelen gomb elnevezése, hogy legközelebb tudd, mi az.
     * Kimondod a nevet, és a program megjegyzi — alkalmazásonként külön.
     */
    fun labelCurrentElement() {
        stopContinuousReading()
        ensureNodes()
        val node = filtered.getOrNull(index)
        if (node == null) {
            say("Nincs kiválasztott elem.")
            return
        }
        val pkg = currentPackage ?: return
        val vi = voiceInput
        if (vi == null || !vi.isAvailable()) {
            // NINCS HANGFELISMERÉS — de ettől még el lehet nevezni.
            // Korábban itt elakadt a funkció; most a billentyűzetes ablak jön.
            openLabelKeyboard(node, pkg)
            return
        }
        // MIÉRT: a kulcsot és az ujjlenyomatot MOST számoljuk ki, amíg az elem
        // még a képernyőn van — a hangfelismerés végére a node elavulhat (mint
        // az openLabelKeyboard-nál).
        val key = ScreenReaderLabels.keyOf(node, pkg)
        if (key == null) {
            sounds?.play(ScreenReaderSounds.Sound.ERROR)
            say("Ezt az elemet nem tudom megjegyezni.")
            return
        }
        val print = try {
            ElementFingerprint.of(node, screenWidth(), screenHeight())
        } catch (_: Exception) {
            null
        }
        val what = ScreenReaderNavigator.describe(node)
        val existing = ScreenReaderLabels.labelForKey(this, key)
        sounds?.play(ScreenReaderSounds.Sound.FIELD)
        vi.listenPrompt(
            prompt = if (existing != null) {
                "Jelenlegi neve: $existing. Mondd az új nevet."
            } else {
                "Mondd, minek nevezzem ezt az elemet."
            },
            onResult = { spoken ->
                handler.post {
                    val name = spoken.trim()
                    if (name.isBlank()) {
                        say("Nem értettem.")
                    } else {
                        ScreenReaderLabels.setLabelByKey(this, key, name)
                        print?.let { ScreenReaderLabels.saveFingerprint(this, key, it) }
                        sounds?.play(ScreenReaderSounds.Sound.ACTIVATE)
                        say("Elmentve: $name. Mostantól így fogom nevezni.")
                        nodesStale = true
                    }
                }
            },
            onError = {
                handler.post {
                    // NEM adjuk fel: ha a hang nem ment, jöjjön a billentyűzet.
                    // Egy zajos helyen ez a különbség aközött, hogy a gomb
                    // örökre névtelen marad, vagy nem.
                    sounds?.play(ScreenReaderSounds.Sound.ERROR)
                    say("A hangos elnevezés nem sikerült. Írd be.")
                    openLabelKeyboardForKey(key, what, print)
                }
            }
        )
    }

    /**
     * ELNEVEZÉS BILLENTYŰZETTEL — a hangos út tartaléka.
     *
     * MIÉRT ÍGY: mire az ablak megnyílik, az elem már nincs a képernyőn (a
     * saját ablakunk van elöl). Ezért a kulcsot MOST számoljuk ki, amíg az elem
     * még megvan, és azt adjuk át. Az ablak már csak a kulccsal dolgozik.
     */
    private fun openLabelKeyboard(node: AccessibilityNodeInfo, pkg: String) {
        val key = ScreenReaderLabels.keyOf(node, pkg)
        if (key == null) {
            sounds?.play(ScreenReaderSounds.Sound.ERROR)
            say("Ezt az elemet nem tudom megjegyezni.")
            return
        }
        val print = try {
            ElementFingerprint.of(node, screenWidth(), screenHeight())
        } catch (_: Exception) {
            null
        }
        openLabelKeyboardForKey(key, ScreenReaderNavigator.describe(node), print)
    }

    /** Az elnevező ablak KÉSZ kulccsal — a node-ra már nincs szükség. */
    private fun openLabelKeyboardForKey(
        key: String,
        what: String,
        print: ElementFingerprint.Print?
    ) {
        sounds?.play(ScreenReaderSounds.Sound.FIELD)
        try {
            val intent = android.content.Intent(this, LabelInputActivity::class.java).apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(LabelInputActivity.EXTRA_KEY, key)
                putExtra(LabelInputActivity.EXTRA_WHAT, what)
            }
            print?.let { ScreenReaderLabels.saveFingerprint(this, key, it) }
            startActivity(intent)
            nodesStale = true
        } catch (e: Exception) {
            sounds?.play(ScreenReaderSounds.Sound.ERROR)
            say("Az elnevező ablak nem nyílt meg.")
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    //  MŰVELETSOR — felvétel és lejátszás
    // ══════════════════════════════════════════════════════════════════════

    private var playingRoute: com.superdl.launcher.macro.TaskRoute? = null
    private var playIndex = 0

    /** Igaz, amíg egy kérdésre várunk: jobbra igen, balra nem. */
    private var routeAwaitingYes = false

    val isRoutePlaying: Boolean get() = playingRoute != null

    /**
     * FELVÉTEL: egy megtett lépés eltétele.
     *
     * Csak akkor csinál bármit, ha megy a felvétel. Ez azért fontos, mert így
     * a felvétel nem külön "mód", amiben minden másképp működik — ugyanúgy
     * használod a telefont, mint mindig, csak közben figyelünk.
     */
    private fun recordStep(
        action: com.superdl.launcher.macro.TaskStep.Action,
        node: AccessibilityNodeInfo?,
        desiredChecked: Boolean? = null
    ) {
        if (!com.superdl.launcher.macro.TaskRouteStore.isRecording(this)) return
        if (playingRoute != null) return
        try {
            val pkg = currentPackage.orEmpty()
            val print = node?.let { ElementFingerprint.of(it, screenWidth(), screenHeight()) }
            com.superdl.launcher.macro.TaskRouteStore.addStep(
                com.superdl.launcher.macro.TaskStep(
                    action = action,
                    fingerprint = print?.serialize().orEmpty(),
                    label = node?.let { describeWithCustomLabel(it) }.orEmpty(),
                    packageName = pkg,
                    desiredChecked = desiredChecked
                )
            )
            sounds?.play(ScreenReaderSounds.Sound.PIP)
        } catch (_: Exception) {
        }
    }

    /**
     * FELVÉTEL INDÍTÁSA ÉS LEÁLLÍTÁSA — egy gesztussal, oda-vissza.
     *
     * MIÉRT UGYANAZ A MOZDULAT MINDKETTŐRE: mert a felvétel közben a
     * felhasználó az adott alkalmazásban dolgozik, és nem akar egy MÁSODIK
     * mozdulatot is fejben tartani. Amit elindítottál, azt ugyanazzal állítod
     * meg — ez a legkevesebb, amit meg kell jegyezni.
     */
    fun toggleRouteRecording() {
        stopContinuousReading()
        val store = com.superdl.launcher.macro.TaskRouteStore
        if (playingRoute != null) {
            say("Most épp lejátszás megy. Balra söpréssel tudod megállítani.")
            return
        }

        if (!store.isRecording(this)) {
            store.startRecording(this, currentPackage.orEmpty())
            sounds?.play(ScreenReaderSounds.Sound.ON)
            say(
                "Felvétel elindult. Csináld végig a lépéseket úgy, ahogy szoktad — " +
                    "minden megnyomást megjegyzek. Ha kész vagy, ${routeRecordingGestureName()}."
            )
            return
        }

        val count = store.recordedCount()
        if (count == 0) {
            store.cancelRecording(this)
            sounds?.play(ScreenReaderSounds.Sound.EDGE)
            say("A felvétel véget ért, de nem volt benne egyetlen lépés sem. Nem mentettem el semmit.")
            return
        }

        sounds?.play(ScreenReaderSounds.Sound.OFF)
        val vi = voiceInput
        if (vi != null && vi.isAvailable()) {
            say("$count lépés. Mondd, minek nevezzem.")
            handler.postDelayed({
                vi.listenPrompt(
                    prompt = "Mondd a műveletsor nevét.",
                    onResult = { spoken -> handler.post { finishRecording(spoken) } },
                    onError = { handler.post { finishRecording("") } }
                )
            }, 2200L)
        } else {
            finishRecording("")
        }
    }

    private fun finishRecording(name: String) {
        val store = com.superdl.launcher.macro.TaskRouteStore
        val fallback = "Műveletsor ${store.all(this).size + 1}"
        val route = store.finishRecording(this, name.trim().ifBlank { fallback })
        if (route == null) {
            say("Nem sikerült elmenteni a műveletsort.")
            return
        }
        sounds?.play(ScreenReaderSounds.Sound.FANFARE)
        say(
            "Elmentve: ${route.name}, ${route.steps.size} lépés. " +
                "A menüben, a Műveletsorok pontban tudod elindítani."
        )
    }

    /**
     * LEJÁTSZÁS INDÍTÁSA.
     *
     * Előbb megnyitjuk azt az alkalmazást, ahol a felvétel indult. Enélkül a
     * műveletsor csak akkor menne, ha a felhasználó magától pont ott áll, ahol
     * a felvételkor állt — ami épp az a teher, amit le akarunk venni róla.
     */
    fun startRoute(route: com.superdl.launcher.macro.TaskRoute) {
        stopContinuousReading()
        playingRoute = route
        playIndex = 0
        routeAwaitingYes = false
        say(
            "${route.name}. ${route.steps.size} lépés. " +
                "Balra söpréssel bármikor megállítom."
        )
        var launched = false
        if (route.startPackage.isNotBlank() && route.startPackage != packageName) {
            launched = try {
                packageManager.getLaunchIntentForPackage(route.startPackage)?.let {
                    it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(it)
                    true
                } ?: false
            } catch (_: Exception) {
                false
            }
        }
        // Az alkalmazás indulása időbe telik. Ha nem kellett indítani, akkor is
        // hagyunk időt, hogy a bevezető mondat elhangozzon.
        // MIÉRT: a névvel ellátott routeRunner kell, hogy a stopRoute() le
        // tudja venni — egy névtelen lambdát nem, és az újraindított műveletsor
        // kétszer léphetett volna.
        handler.removeCallbacks(routeRunner)
        handler.postDelayed(routeRunner, if (launched) 3000L else 2200L)
    }

    fun stopRoute(reason: String) {
        // A HIBAJELENTÉS LÁSSA, HOL AKADT EL. A kimondott mondat elszáll;
        // mire jelentés készül, senki nem tudja megmondani, hol állt meg.
        playingRoute?.let { r ->
            runCatching {
                com.superdl.launcher.macro.TaskRouteStore.noteStop(this, r.name, playIndex, reason)
            }
        }
        playingRoute = null
        routeAwaitingYes = false
        handler.removeCallbacks(routeRunner)
        sounds?.play(ScreenReaderSounds.Sound.EDGE)
        say(reason)
        nodesStale = true
    }

    private val routeRunner = Runnable { runNextStep() }

    /**
     * A KÖVETKEZŐ LÉPÉS.
     *
     * Minden lépés előtt ELLENŐRZÜNK. Ha nem az van a képernyőn, amit várunk,
     * a program AZONNAL MEGÁLL, és megmondja, hol tart. Soha nem nyomkod
     * tovább vakon.
     *
     * Ez a `domino` gondolat: az automatizálás vakon csak akkor bízható meg,
     * ha TUD FÉLNI. Egy műveletsor, ami mindenáron végigmegy, előbb-utóbb
     * olyat nyom meg, amit nem lehet visszacsinálni.
     */
    private fun runNextStep() {
        val route = playingRoute ?: return
        if (playIndex >= route.steps.size) {
            playingRoute = null
            sounds?.play(ScreenReaderSounds.Sound.FANFARE)
            say("${route.name}: kész, mind a ${route.steps.size} lépés megvolt.")
            nodesStale = true
            return
        }

        val step = route.steps[playIndex]

        // ── AMIT SOHA NEM CSINÁL MAGÁTÓL ──────────────────────────────────
        // Fizetés, végleges küldés, törlés. Itt MINDIG megáll és megkérdez,
        // akkor is, ha a felvételkor TE nyomtad meg. A felvétel arról szólt,
        // hogy mit szoktál csinálni — nem arról, hogy ezt most is akarod.
        if (step.needsTarget && LabelSharing.isDangerous(step.label)) {
            routeAwaitingYes = true
            sounds?.play(ScreenReaderSounds.Sound.LONG_PRESS)
            say(
                "Megállok. A következő lépés: ${step.speak()}. " +
                    "Ez visszafordíthatatlan lehet, ezért nem csinálom meg magamtól. " +
                    "Jobbra igen, balra nem."
            )
            return
        }

        performStep(step)
    }

    /** A lépés végrehajtása — a megerősítés (ha kellett) már megvan. */
    private fun performStep(step: com.superdl.launcher.macro.TaskStep) {
        val route = playingRoute ?: return

        if (!step.needsTarget) {
            say(step.speak())
            when (step.action) {
                com.superdl.launcher.macro.TaskStep.Action.BACK ->
                    performGlobalAction(GLOBAL_ACTION_BACK)
                com.superdl.launcher.macro.TaskStep.Action.HOME ->
                    performGlobalAction(GLOBAL_ACTION_HOME)
                com.superdl.launcher.macro.TaskStep.Action.SCROLL_FORWARD ->
                    scrollForRoute(true)
                com.superdl.launcher.macro.TaskStep.Action.SCROLL_BACK ->
                    scrollForRoute(false)
                else -> {}
            }
            advance()
            return
        }

        // ── AZ ELLENŐRZÉS ────────────────────────────────────────────────
        val wanted = ElementFingerprint.parse(step.fingerprint)
        if (wanted == null) {
            stopRoute(
                "Megálltam a ${playIndex + 1}. lépésnél. Ezt a lépést nem tudom " +
                    "azonosítani — valószínűleg egy régi felvételből való."
            )
            return
        }

        val root = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        }
        // MIÉRT: más alkalmazásban egy hasonló ujjlenyomatú elem is elég jó
        // pontot kaphat — ott megnyomni vak nyomkodás lenne. (A gyökér csomagját
        // is elfogadjuk, mert a currentPackage az eseményekkel késhet.)
        if (step.packageName.isNotBlank()) {
            val rootPkg = try {
                root?.packageName?.toString()
            } catch (_: Exception) {
                null
            }
            if (step.packageName != currentPackage && step.packageName != rootPkg) {
                stopRoute(
                    "Megálltam a ${playIndex + 1}. lépésnél: nem abban az alkalmazásban " +
                        "vagyok, ahol ez a lépés volt."
                )
                return
            }
        }
        var best: AccessibilityNodeInfo? = null
        var bestScore = 0f
        for (node in ScreenReaderNavigator.collectNodes(root, screenWidth = screenWidth(), screenHeight = screenHeight())) {
            val print = ElementFingerprint.of(node, screenWidth(), screenHeight()) ?: continue
            val s = ElementFingerprint.score(wanted, print)
            if (s > bestScore) {
                bestScore = s
                best = node
            }
        }

        // NEM TALÁLTAM: megállunk, és megmondjuk, hol. A felhasználó innen
        // kézzel folytathatja — tudja, meddig jutottunk.
        if (best == null || bestScore < ElementFingerprint.THRESHOLD_MAYBE) {
            stopRoute(
                "Megálltam a ${playIndex + 1}. lépésnél. Nem találom ezt: ${step.label}. " +
                    "Lehet, hogy az alkalmazás megváltozott. Innen kézzel tudod folytatni."
            )
            return
        }

        // BIZONYTALAN VAGYOK: megtaláltam valamit, de nem elég biztosan.
        // Ilyenkor sem nyomom meg magamtól — megkérdezem. A rossz gomb
        // megnyomása sokkal drágább, mint egy kérdés.
        if (bestScore < ElementFingerprint.THRESHOLD_SURE) {
            routeAwaitingYes = true
            val found = describeWithCustomLabel(best)
            say(
                "Megállok. Ezt keresem: ${step.label}. Ezt találtam: $found. " +
                    "Nem vagyok biztos benne, hogy ugyanaz. Megnyomjam? Jobbra igen, balra nem."
            )
            pendingTarget = best
            return
        }

        // ── MÁR JÓ ÁLLAPOTBAN VAN? ────────────────────────────────────────
        // Egy kapcsolónál a megnyomás azt jelenti: "változtasd meg". Ha a
        // kapcsoló MÁR abban az állapotban van, amit el akartunk érni, akkor a
        // megnyomás pont elrontaná. Ilyenkor a helyes lépés a KIHAGYÁS — és ki
        // is mondjuk, hogy ne tűnjön úgy, mintha nem történt volna semmi.
        val wantedState = step.desiredChecked
        if (wantedState != null && best.isCheckable && best.isChecked == wantedState) {
            say(
                if (wantedState) "${step.label}: már bekapcsolva, kihagyom."
                else "${step.label}: már kikapcsolva, kihagyom."
            )
            advance()
            return
        }

        say(step.speak())
        val ok = if (step.action == com.superdl.launcher.macro.TaskStep.Action.LONG_CLICK) {
            longPressNode(best)
        } else {
            pressNode(best)
        }
        if (!ok) {
            stopRoute(
                "Megálltam a ${playIndex + 1}. lépésnél. Megtaláltam, de nem sikerült " +
                    "megnyomni: ${step.label}."
            )
            return
        }
        advance()
    }

    /** A bizonytalan találat, ami megerősítésre vár. */
    private var pendingTarget: AccessibilityNodeInfo? = null

    private fun scrollForRoute(forward: Boolean) {
        val root = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        }
        val scrollable = ScreenReaderNavigator.findScrollable(root)
        if (scrollable != null) ScreenReaderNavigator.scroll(scrollable, forward)
    }

    /**
     * TOVÁBB A KÖVETKEZŐ LÉPÉSRE.
     *
     * A várakozás nem díszítés: az alkalmazásnak idő kell átrajzolni a
     * képernyőt. Ha rögtön keresnénk, még a RÉGI képernyőt látnánk, és vagy
     * rossz elemet nyomnánk meg, vagy feleslegesen megállnánk.
     */
    private fun advance() {
        playIndex++
        nodesStale = true
        clearNodes()
        handler.removeCallbacks(routeRunner)
        handler.postDelayed(routeRunner, 1400L)
    }

    /**
     * A megerősítő kérdés megválaszolása.
     * @return igaz, ha a gesztus ide tartozott, és nem kell tovább kezelni
     */
    private fun handleRouteGesture(gestureId: Int): Boolean {
        if (playingRoute == null) return false

        // MIÉRT: CSÖRGŐ HÍVÁSNÁL a jobbra/balra söprés a hívásé (fogadás,
        // elutasítás) — a műveletsort leállítjuk, és a szokásos ág kezeli.
        if (ScreenReaderCallControl.isRinging(this)) {
            pendingTarget = null
            stopRoute("Hívás jött, a műveletsort leállítottam.")
            return false
        }

        if (routeAwaitingYes) {
            when (gestureId) {
                GESTURE_SWIPE_RIGHT -> {
                    routeAwaitingYes = false
                    val step = playingRoute?.steps?.getOrNull(playIndex)
                    val target = pendingTarget
                    pendingTarget = null
                    if (step == null) return true
                    if (target != null) {
                        // A bizonytalan találatot most már jóváhagytad.
                        say(step.speak())
                        val ok = if (step.action ==
                            com.superdl.launcher.macro.TaskStep.Action.LONG_CLICK
                        ) {
                            longPressNode(target)
                        } else {
                            pressNode(target)
                        }
                        if (ok) advance() else stopRoute("Nem sikerült megnyomni.")
                    } else {
                        performStep(step)
                    }
                    return true
                }
                GESTURE_SWIPE_LEFT -> {
                    pendingTarget = null
                    stopRoute("Rendben, itt megálltam. Innen kézzel folytathatod.")
                    return true
                }
                else -> {
                    say("Jobbra igen, balra nem.")
                    return true
                }
            }
        }

        // LEJÁTSZÁS KÖZBEN a balra söprés MEGSZAKÍT. Ez a legfontosabb
        // gesztus itt: bármikor ki lehet szállni, egy mozdulattal.
        if (gestureId == GESTURE_SWIPE_LEFT) {
            pendingTarget = null
            stopRoute("Megszakítva a ${playIndex + 1}. lépésnél.")
            return true
        }
        return false
    }

    // ══════════════════════════════════════════════════════════════════════
    //  HANGTÉRKÉP
    // ══════════════════════════════════════════════════════════════════════

    /**
     * MILYEN EZ A KÉPERNYŐ? Egy gesztus, másfél másodperc hang.
     *
     * Nem mondja meg, MI van rajta — arra ott a lépkedés és a felderítés.
     * Azt mondja meg, MILYEN: lista-e, űrlap-e, vagy majdnem üres egy nagy
     * gombbal. Ez a fél másodperces pillantás vak megfelelője.
     */
    fun playScreenMap() {
        stopContinuousReading()
        val root = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        }
        val map = ScreenMap.of(root, screenWidth(), screenHeight())
        if (map.isEmpty) {
            sounds?.play(ScreenReaderSounds.Sound.EDGE)
            say("Nem látok semmit ezen a képernyőn.")
            return
        }
        val style = ScreenReaderPrefs.getScreenMapStyle(this)
        val tempo = ScreenReaderPrefs.getScreenMapTempo(this)
        ScreenMapPlayer.play(map, style, tempo, sounds, handler) { text -> say(text) }
    }

    /**
     * A HANGNYELV VÁLTÁSA, és rögtön a próbája.
     *
     * MIÉRT SZÓL EGYBŐL: egy hangnyelvet nem a nevéből lehet megítélni, hanem
     * abból, ahogy szól. Ha csak bemondaná, hogy "Pásztázó", azzal semmit nem
     * mondana — az összehasonlításhoz az kell, hogy ugyanazt a képernyőt
     * halld a másik nyelven, azonnal.
     */
    fun cycleScreenMapStyle() {
        val next = ScreenReaderPrefs.cycleScreenMapStyle(this)
        say("Hangtérkép: ${ScreenMapPlayer.styleName(next)}.")
        handler.postDelayed({ playScreenMap() }, 1200L)
    }

    /**
     * SZÍNFELISMERÉS: milyen színű a kurzor alatti elem?
     * A hibaüzenet piros, a siker zöld, az inaktív szürke — ez az információ
     * eddig teljesen rejtve maradt.
     */
    fun readColorsAtCursor() {
        stopContinuousReading()
        val reader = imageReader
        if (reader == null || !reader.isAvailable()) {
            say("A színfelismerés ezen a rendszeren nem érhető el.")
            return
        }
        ensureNodes()
        val node = filtered.getOrNull(index)
        sounds?.play(ScreenReaderSounds.Sound.FIELD)
        reader.sampleColors(node) { reading ->
            handler.post {
                if (reading == null) {
                    sounds?.play(ScreenReaderSounds.Sound.ERROR)
                    say("A színt nem sikerült megállapítani.")
                } else {
                    sounds?.play(ScreenReaderSounds.Sound.ACTIVATE)
                    say(reading.speak())
                }
            }
        }
    }

    /**
     * TÁBLÁZAT-NAVIGÁCIÓ: mozgás sor vagy oszlop szerint.
     * Egy tíz oszlopos táblázatban a soronkénti lépkedés használhatatlan lenne.
     */
    private fun focusedTable(): AccessibilityNodeInfo? {
        ensureNodes()
        return filtered.getOrNull(index)?.let(ScreenReaderTable::tableOf)
    }

    private fun focusBoundaryCell(table: AccessibilityNodeInfo, first: Boolean) {
        val cells = filtered.withIndex().filter { (_, node) ->
            node != table && ScreenReaderTable.positionOf(node) != null && ScreenReaderTable.tableOf(node) == table
        }
        val target = if (first) cells.firstOrNull() else cells.lastOrNull()
        if (target == null) say("Ebben a táblázatban nincs elérhető cella.")
        else focusGridCell(target.index)
    }

    private fun announceGridFromRotor(): Boolean {
        val control = profileReadingControl
        if (control != ProfileReadingControl.TABLE_ROWS && control != ProfileReadingControl.TABLE_COLUMNS &&
            control != ProfileReadingControl.TABLES
        ) return false
        val table = focusedTable() ?: return false
        val current = filtered.getOrNull(index) ?: return false
        if (current == table || ScreenReaderTable.positionOf(current) == null) {
            focusBoundaryCell(table, first = true)
        } else {
            focusGridCell(index)
        }
        return true
    }

    fun moveInGrid(byRow: Boolean, forward: Boolean) {
        stopContinuousReading()
        ensureNodes()
        val current = filtered.getOrNull(index)
        if (current == null) {
            say("Nincs kiválasztott elem.")
            return
        }
        if (!ScreenReaderTable.isInGrid(current)) {
            sounds?.play(ScreenReaderSounds.Sound.EDGE)
            say("Ez a tartalom nem táblázat, itt a szokásos mozgás használható.")
            return
        }
        val target = ScreenReaderTable.findNeighbour(filtered, current, byRow, forward)
        if (target < 0) {
            sounds?.play(ScreenReaderSounds.Sound.EDGE)
            say(
                when {
                    byRow && forward -> "Nincs elérhető következő sor ebben az oszlopban."
                    byRow -> "Nincs elérhető előző sor ebben az oszlopban."
                    forward -> "Nincs elérhető következő oszlop ebben a sorban."
                    else -> "Nincs elérhető előző oszlop ebben a sorban."
                }
            )
            return
        }
        focusGridCell(target)
    }

    private fun focusGridCell(target: Int) {
        index = target
        val node = filtered[index]
        lastLabel = ScreenReaderNavigator.labelOf(node)
        prepareSegments(node, fromEnd = false)
        sounds?.play(ScreenReaderSounds.Sound.NEXT)
        say(listOf(describeWithCustomLabel(node), ScreenReaderTable.speakPosition(node))
            .filter { it.isNotBlank() }.joinToString(". "))
    }

    /**
     * HOL TARTUNK a listában, 0.0-tól 1.0-ig — a helyzetjelző hang magasságához.
     *
     * FONTOS: elsősorban a VALÓDI lista-pozíciót használjuk (hányadik sor a
     * hányból), nem a képernyőn látható elemek sorrendjét. Egy 200 elemű
     * listából ugyanis egyszerre csak tíz látszik — a látható sorrend alapján
     * a hang végig ugyanazt mutatná, és semmit nem érne.
     */
    private fun positionRatio(): Float {
        val node = filtered.getOrNull(index)
        if (node != null) {
            try {
                val item = node.collectionItemInfo
                val total = ScreenReaderTable.gridSizeOf(node)?.first ?: 0
                if (item != null && total > 1) {
                    return (item.rowIndex.toFloat() / (total - 1)).coerceIn(0f, 1f)
                }
            } catch (_: Exception) {
            }
        }
        // Tartalék: a képernyőn látható elemek szerinti helyzet.
        if (filtered.size <= 1) return 0f
        return index.toFloat() / (filtered.size - 1)
    }

    /** Az aktuális pozíció százalékban, felolvasáshoz. */
    private fun positionPercent(): Int = (positionRatio() * 100).toInt()

    /** Elutasítás vagy letétel. Ha nincs hívás, ezt kimondja, és nem csinál mást. */
    private fun rejectOrEndCall() {
        if (!endCallIfActive()) say("Nincs folyamatban lévő hívás.")
    }

    private fun routeRecordingGestureName(): String = when (effectiveGestureProfile()) {
        ScreenReaderGestureProfile.TALKBACK -> "három ujjal jobbra"
        ScreenReaderGestureProfile.VOICE_OVER -> "balra majd fel"
        ScreenReaderGestureProfile.SUPER_DL -> "balra majd fel"
    }

    /**
     * CSÖRGŐ HÍVÁS FOGADÁSA jobbra söpréssel.
     * @return igaz, ha csörgött a telefon és fogadtuk
     */
    private fun answerCallIfRinging(): Boolean {
        if (!ScreenReaderCallControl.isRinging(this)) return false
        val ok = ScreenReaderCallControl.answer(this)
        if (ok) {
            sounds?.play(ScreenReaderSounds.Sound.ACTIVATE)
            say("Hívás fogadva.")
        } else {
            // Ha a rendszer nem engedi, NE tettessük, hogy sikerült.
            say("A hívást nem sikerült fogadni. Használd a képernyő gombjait.")
        }
        return true
    }

    /**
     * HÍVÁS ELUTASÍTÁSA vagy LETÉTELE balra söpréssel.
     * Csörgésnél elutasít, beszélgetés közben leteszi.
     */
    private fun endCallIfActive(): Boolean {
        val ringing = ScreenReaderCallControl.isRinging(this)
        val inCall = ScreenReaderCallControl.isInCall(this)
        if (!ringing && !inCall) return false
        val ok = ScreenReaderCallControl.endCall(this)
        if (ok) {
            sounds?.play(ScreenReaderSounds.Sound.BACK)
            say(if (ringing) "Hívás elutasítva." else "Hívás vége.")
        } else {
            say("A hívást nem sikerült lezárni. Használd a képernyő gombjait.")
        }
        return true
    }

    /**
     * PÁRBESZÉD-KEZELÉS: az ELUTASÍTÓ gomb megnyomása balra söpréskor.
     * @return igaz, ha volt párbeszéd és megnyomtuk a "nem" gombot
     */
    private fun rejectDialogIfPresent(): Boolean {
        val buttons = currentDialogButtons() ?: return false
        val ok = pressNode(buttons.second)
        if (ok) {
            sounds?.play(ScreenReaderSounds.Sound.BACK)
            say("Nem. ${ScreenReaderNavigator.labelOf(buttons.second).orEmpty()}")
            clearNodes()
            lastLabel = null
        }
        return ok
    }

    /**
     * PÁRBESZÉD-KEZELÉS: a MEGERŐSÍTŐ gomb megnyomása jobbra söpréskor.
     * @return igaz, ha volt párbeszéd és megnyomtuk az "igen" gombot
     */
    private fun confirmDialogIfPresent(): Boolean {
        val buttons = currentDialogButtons() ?: return false
        val ok = pressNode(buttons.first)
        if (ok) {
            sounds?.play(ScreenReaderSounds.Sound.ACTIVATE)
            say("Igen. ${ScreenReaderNavigator.labelOf(buttons.first).orEmpty()}")
            clearNodes()
            lastLabel = null
        }
        return ok
    }

    /** A képernyőn lévő párbeszéd gombpárja, ha van ilyen. */
    private fun currentDialogButtons(): Pair<AccessibilityNodeInfo, AccessibilityNodeInfo>? {
        ensureNodes()
        return ScreenReaderNavigator.findConfirmButtons(nodes)
    }

    // ── GESZTUS-TANULÁS ─────────────────────────────────────────────────────

    /** Minden tanuló módban érkező mozdulat itt fut le. */
    private fun handleTrainingGesture(gestureId: Int) {
        // KILÉPÉS: NÉGY GYORS KOPPINTÁS bárhol a kijelzőn.
        //
        // MIÉRT ÍGY: a négy ujjas söprés a TÁBLÁZAT-navigációé, azt nem
        // vehetjük el — egy táblázat gyakorlásakor véletlenül kilépnénk.
        // A koppintgatás viszont egyik órában sem szerepel, bárhol elvégezhető
        // (nem kell megkeresni semmit), és véletlenül nem jön össze.
        //
        // A rendszer DUPLA koppintást jelez, ezért KÉT dupla koppintást
        // figyelünk gyors egymásutánban — ez a felhasználó négy koppintása.
        if (gestureId == GESTURE_DOUBLE_TAP) {
            val now = System.currentTimeMillis()
            if (now - lastTrainingDoubleTapAt < 2500L) {
                lastTrainingDoubleTapAt = 0L
                cancelExamTimers()
                TrainingState.stop()
                sounds?.play(ScreenReaderSounds.Sound.OFF)
                say("Tanulás befejezve. A képernyőolvasó a szokásos módon működik tovább.")
                return
            }
            lastTrainingDoubleTapAt = now
            sounds?.play(ScreenReaderSounds.Sound.NEXT)
            say("Koppints még kétszer a kilépéshez.")
            return
        }
        when (TrainingState.mode) {
            TrainingState.Mode.FREE_PRACTICE -> {
                // SZABAD GYAKORLÁS: csak elmondjuk, mit csinált volna.
                sounds?.play(ScreenReaderSounds.Sound.NEXT)
                val name = ScreenReaderTraining.nameOf(gestureId)
                val effect = ScreenReaderTraining.effectOf(gestureId)
                say("$name. Élesben ezzel $effect.")
            }
            TrainingState.Mode.LESSONS -> handleLessonGesture(gestureId)
            TrainingState.Mode.EXAM -> handleExamGesture(gestureId)
            TrainingState.Mode.OFF -> {}
        }
    }

    /** ÓRÁK: csak akkor engedünk tovább, ha a kért mozdulat sikerült. */
    private fun handleLessonGesture(gestureId: Int) {
        val lessons = ScreenReaderTraining.LESSONS
        val lesson = lessons.getOrNull(TrainingState.index) ?: return

        if (gestureId != lesson.gestureId) {
            sounds?.play(ScreenReaderSounds.Sound.EDGE)
            say(
                "Ez a ${ScreenReaderTraining.nameOf(gestureId)} volt. " +
                    "Most a ${lesson.name} kellene. ${lesson.instruction}"
            )
            return
        }

        // SIKER — rövid ünneplés, aztán jöhet a következő óra.
        playFanfare()
        TrainingState.index++
        if (TrainingState.index >= lessons.size) {
            say(
                "Minden órát elvégeztél! Elena tanárnő gratulál. " +
                    "Ha készen érzed magad, jöhet a vizsga."
            )
            TrainingState.stop()
            return
        }
        val next = lessons[TrainingState.index]
        say(
            "Nagyon jó! Ezzel ${lesson.whatItDoes}. " +
                "${TrainingState.index + 1}. óra a ${lessons.size}-ből. ${next.instruction}"
        )
    }

    /** VIZSGA: a feladat CSAK A CÉLT mondja meg, a mozdulatot nem. */
    private fun handleExamGesture(gestureId: Int) {
        if (TrainingState.inCompositePhase) {
            handleCompositeGesture(gestureId)
            return
        }
        val order = TrainingState.examOrder
        val question = order.getOrNull(TrainingState.index) ?: return

        if (gestureId != question.gestureId) {
            TrainingState.errors++
            sounds?.play(ScreenReaderSounds.Sound.ERROR)
            if (checkExamFailed()) return
            // A VIZSGÁN NEM SÚGUNK: csak a feladatot ismételjük meg.
            say("Nem ez volt. ${TrainingState.errors} hiba eddig. ${question.examTask}")
            return
        }

        sounds?.play(ScreenReaderSounds.Sound.ACTIVATE)
        TrainingState.index++
        if (TrainingState.index >= order.size) {
            // Jöhet a MÁSODIK SZAKASZ: az összetett, élethelyzet-alapú feladatok.
            TrainingState.inCompositePhase = true
            TrainingState.index = 0
            TrainingState.compositeStep = 0
            say(
                "A mozdulatokkal megvagy. Most jönnek az ÖSSZETETT FELADATOK: " +
                    "több lépés egymás után, valós helyzetekben. Figyelj!"
            )
            handler.removeCallbacks(compositeAnnounce)
            handler.postDelayed(compositeAnnounce, 3500L)
            return
        }
        say("Helyes! ${TrainingState.index + 1}. feladat. ${order[TrainingState.index].examTask}")
    }

    /** Az aktuális összetett feladat bemondása, és ha kell, az időzítő indítása. */
    private fun announceCompositeTask() {
        // MIÉRT: késleltetve fut; ha közben kiléptek a vizsgából, a kiürült
        // feladatlista miatt különben „Vizsga vége" hangzana el a semmiből.
        if (!isCompositeExamRunning()) return
        val task = TrainingState.compositeOrder.getOrNull(TrainingState.index)
        if (task == null) {
            finishExam()
            return
        }
        val total = TrainingState.compositeOrder.size
        say("${TrainingState.index + 1}. összetett feladat a $total-ből. ${task.prompt}")
        startCompositeTimer(task)
    }

    /**
     * IDŐZÍTŐ az összetett feladathoz.
     * Csörgő telefonnál az élet sem vár — ha lejár, az HIBA.
     */
    private fun startCompositeTimer(task: ScreenReaderTraining.CompositeTask) {
        cancelCompositeTimer()
        if (task.timeLimitSec <= 0) return
        compositeTimeout = Runnable {
            if (!isCompositeExamRunning()) return@Runnable
            TrainingState.errors++
            sounds?.play(ScreenReaderSounds.Sound.ERROR)
            if (checkExamFailed()) return@Runnable
            say("${task.timeoutMessage} ${TrainingState.errors} hiba eddig.")
            nextCompositeTask()
        }
        handler.postDelayed(compositeTimeout!!, task.timeLimitSec * 1000L)
    }

    private fun cancelCompositeTimer() {
        compositeTimeout?.let { handler.removeCallbacks(it) }
        compositeTimeout = null
    }

    /** A következő összetett feladat késleltetett bemondása (visszavonható). */
    private val compositeAnnounce = Runnable { announceCompositeTask() }

    private fun isCompositeExamRunning(): Boolean =
        TrainingState.mode == TrainingState.Mode.EXAM && TrainingState.inCompositePhase

    /** A vizsga MINDEN függő időzítőjének leállítása — kilépéskor. */
    private fun cancelExamTimers() {
        cancelCompositeTimer()
        handler.removeCallbacks(compositeAnnounce)
    }

    /** ÖSSZETETT FELADAT: több mozdulat, helyes SORRENDBEN. */
    private fun handleCompositeGesture(gestureId: Int) {
        val task = TrainingState.compositeOrder.getOrNull(TrainingState.index) ?: return
        val expected = task.steps.getOrNull(TrainingState.compositeStep) ?: return

        if (gestureId != expected) {
            cancelCompositeTimer()
            TrainingState.errors++
            sounds?.play(ScreenReaderSounds.Sound.ERROR)
            if (checkExamFailed()) return
            say("Nem jó lépés. ${TrainingState.errors} hiba eddig.")
            nextCompositeTask()
            return
        }

        TrainingState.compositeStep++
        if (TrainingState.compositeStep >= task.steps.size) {
            // KÉSZ a feladat.
            cancelCompositeTimer()
            sounds?.play(ScreenReaderSounds.Sound.ACTIVATE)
            say("Megvan!")
            nextCompositeTask()
            return
        }
        // Van még lépés — jelezzük, hogy jó úton jár, de NEM súgjuk meg a
        // következő mozdulatot, csak azt, hogy mit kell elérnie.
        sounds?.play(ScreenReaderSounds.Sound.NEXT)
        val hint = task.stepHints.getOrNull(TrainingState.compositeStep).orEmpty()
        say("Jó. Következő lépés: $hint.")
    }

    private fun nextCompositeTask() {
        TrainingState.index++
        TrainingState.compositeStep = 0
        if (TrainingState.index >= TrainingState.compositeOrder.size) {
            finishExam()
            return
        }
        handler.removeCallbacks(compositeAnnounce)
        handler.postDelayed(compositeAnnounce, 1800L)
    }

    /** Elérte-e a bukás-határt? @return igaz, ha a vizsga megszakadt */
    private fun checkExamFailed(): Boolean {
        if (TrainingState.errors < ScreenReaderTraining.MAX_ERRORS) return false
        cancelCompositeTimer()
        val errors = TrainingState.errors
        TrainingState.stop()
        sounds?.play(ScreenReaderSounds.Sound.FAIL)
        say(
            "${ScreenReaderTraining.MAX_ERRORS} hiba. A vizsga megszakad. " +
                ScreenReaderTraining.teacherComment(errors)
        )
        return true
    }

    private var compositeTimeout: Runnable? = null

    /** A vizsga vége: osztályzat és Elena tanárnő szavai. */
    private fun finishExam() {
        cancelCompositeTimer()
        val errors = TrainingState.errors
        val total = ScreenReaderTraining.EXAM_LENGTH
        val grade = ScreenReaderTraining.grade(errors)
        TrainingState.stop()
        // A JEGYHEZ ILLŐ HANG: jelesnél fanfár, bukásnál lekonyuló hang.
        when {
            grade >= 4 -> sounds?.play(ScreenReaderSounds.Sound.FANFARE)
            grade == 1 -> sounds?.play(ScreenReaderSounds.Sound.FAIL)
            else -> sounds?.play(ScreenReaderSounds.Sound.ACTIVATE)
        }
        val gradeName = when (grade) {
            5 -> "jeles, ötös"
            4 -> "jó, négyes"
            3 -> "közepes, hármas"
            2 -> "elégséges, kettes"
            else -> "elégtelen, egyes"
        }
        // ELENA SAJÁT HANGJA a jegyhez, ha fel van véve. MINDEGYIK jegyhez
        // lehet külön felvétel — ami hiányzik, azt a felolvasó mondja.
        val ownVoice = ElenaVoice.play(
            this,
            when (grade) {
                5 -> "otos.wav"
                4 -> "negyes.wav"
                3 -> "harmas.wav"
                2 -> "kettes.wav"
                else -> "egyes.wav"
            }
        )
        if (ownVoice) {
            // A saját hang mondja a kommentárt — mi csak a száraz tényeket.
            say("Vizsga vége. $total feladatból $errors hiba. Osztályzat: $gradeName.")
            return
        }
        say(
            "Vizsga vége. $total feladatból $errors hibával teljesítetted. " +
                "Az osztályzatod: $gradeName. ${ScreenReaderTraining.teacherComment(errors)}"
        )
    }

    /**
     * Siker-jelzés az óra teljesítésekor: a fanfár.
     * SZÁNDÉKOSAN nem Elena hangja — ez tizenháromszor szólal meg egy tanulás
     * alatt, és egy beszélt mondat annyiszor fárasztó lenne.
     */
    private fun playFanfare() {
        sounds?.play(ScreenReaderSounds.Sound.FANFARE)
    }

    /**
     * A KAPCSOLÓ ÁLLAPOTÁNAK HANGJA.
     *
     * Csak be- vagy kikapcsolható elemeknél szólal meg (kapcsolók,
     * jelölőnégyzetek, választógombok). Bemondás nincs — a hang gyorsabb, és
     * nem szakítja félbe a felolvasást.
     */
    private fun playStateSound(node: AccessibilityNodeInfo) {
        try {
            if (!node.isCheckable) return
            sounds?.play(
                if (node.isChecked) ScreenReaderSounds.Sound.STATE_ON
                else ScreenReaderSounds.Sound.STATE_OFF
            )
        } catch (_: Exception) {
        }
    }

    /**
     * MEGNYOMÁS UTÁNI VISSZAJELZÉS kapcsolóknál.
     *
     * MIÉRT KELL: eddig megnyomás után SEMMI nem jelezte, sikerült-e —
     * le kellett söpörni egy elemet, majd vissza, hogy kiderüljön. Ez
     * fölösleges időveszteség, és bizonytalanná teszi az embert.
     *
     * A kis késleltetés azért kell, mert az alkalmazásnak idő kell, hogy
     * TÉNYLEGESEN átállítsa a kapcsolót — ha azonnal kérdeznénk, a régi
     * állapotot kapnánk vissza.
     */
    private fun announceStateAfterActivate(node: AccessibilityNodeInfo) {
        if (!node.isCheckable) return
        handler.postDelayed({
            try {
                if (ScreenReaderNavigator.refresh(node)) {
                    playStateSound(node)
                }
            } catch (_: Exception) {
            }
        }, 350L)
    }

    /**
     * ÖNMŰKÖDŐ GÖRGETÉS: a lista szélén magától továbbgörget.
     *
     * @return igaz, ha sikerült görgetni (ilyenkor NEM lépünk elemet)
     */
    private fun tryAutoScroll(forward: Boolean): Boolean {
        val hasRoot = try {
            rootInActiveWindow != null
        } catch (_: Exception) {
            false
        }
        if (!hasRoot) return false
        // MIÉRT: a gyökér szinte sosem görgethető, és a scroll() csak az elemet
        // és a szülőit nézi, ezért az aktuális elemtől indulunk (a listája görög).
        // A fában keresett tartalék görgethető NINCS: az gyakran a fül-lapozó
        // volt, így a lista végén véletlenül fület váltott.
        val ok = ScreenReaderNavigator.scroll(filtered.getOrNull(index), forward, preferTallContainer = true)
        if (!ok) return false

        sounds?.play(
            if (forward) ScreenReaderSounds.Sound.SCROLL_DOWN
            else ScreenReaderSounds.Sound.SCROLL_UP
        )
        // A tartalom kicserélődött: friss beolvasás, és a görgetés IRÁNYÁNAK
        // megfelelő végére állunk, hogy folytonos legyen az olvasás.
        nodesStale = true
        handler.postDelayed({
            ensureNodes()
            if (filtered.isEmpty()) {
                say("Nincs több elem.")
                return@postDelayed
            }
            index = if (forward) 0 else filtered.lastIndex
            val node = filtered[index]
            lastLabel = ScreenReaderNavigator.labelOf(node)
            prepareSegments(node, fromEnd = !forward)
            sounds?.playPercent(positionRatio())
            say(describeWithCustomLabel(node))
        }, 400L)
        return true
    }

    /**
     * SZÖVEG MÁSOLÁSA a vágólapra.
     *
     * MIÉRT KELL: eddig egy alkalmazásból NEM lehetett szöveget kimenteni —
     * se telefonszámot, se címet, se üzenetet. Ez a képernyőolvasók egyik
     * alapfunkciója: amit felolvas, azt tovább is lehet adni.
     */
    fun copyCurrentToClipboard() {
        stopContinuousReading()
        ensureNodes()
        val node = filtered.getOrNull(index)
        val text = node?.takeUnless { it.isPassword }?.let { ScreenReaderNavigator.labelOf(it) }
        if (text.isNullOrBlank()) {
            sounds?.play(ScreenReaderSounds.Sound.ERROR)
            say("Ezen az elemen nincs másolható szöveg.")
            return
        }
        try {
            val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager
            clipboard.setPrimaryClip(
                android.content.ClipData.newPlainText("SuperDL", text)
            )
            sounds?.play(ScreenReaderSounds.Sound.ACTIVATE)
            say("Másolva: ${text.take(60)}")
        } catch (e: Exception) {
            sounds?.play(ScreenReaderSounds.Sound.ERROR)
            say("A másolás nem sikerült.")
        }
    }

    /**
     * GYORS ELNÉMÍTÁS — a beszéd azonnali leállítása.
     *
     * MIÉRT KELL: ha valaki megszólít, vagy meg akarsz hallgatni valamit, a
     * hosszú felolvasás közben nincs mód elhallgattatni — végig kell várni,
     * vagy elnavigálni. Ez egy mozdulattal megoldja: csend lesz, de a
     * pozíciód MEGMARAD, tehát ott folytathatod, ahol abbahagytad.
     */
    fun silenceNow() {
        stopContinuousReading()
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        sounds?.play(ScreenReaderSounds.Sound.OFF)
    }

    /**
     * KÖZELSÉG-ÉRZÉKELŐ: tenyérrel letakarva elhallgat.
     *
     * MIÉRT EZ, ÉS NEM MOZDULAT: a némítás olyasmi, amit AZONNAL kell tudni —
     * ha valaki megszólít, vagy hallani akarsz valamit. Egy mozdulathoz
     * viszont meg kell keresni a kijelzőt és pontosan söpörni. A tenyeret
     * viszont csak rá kell tenni a telefon tetejére — ezt vakon is bárki
     * megtalálja, akár zsebből előhúzás közben.
     *
     * FONTOS RÉSZLET: csak a LETAKARÁS PILLANATÁBAN némítunk, nem tartósan.
     * Így a zsebben lévő telefon (ahol az érzékelő végig takarva van) NEM
     * marad néma — csak egyszer, a betakarásnál hallgat el.
     */
    private var proximitySensor: android.hardware.Sensor? = null
    private var proximityNear = false

    private val proximityListener = object : android.hardware.SensorEventListener {
        override fun onSensorChanged(event: android.hardware.SensorEvent?) {
            val value = event?.values?.firstOrNull() ?: return
            val maxRange = proximitySensor?.maximumRange ?: 5f
            val near = value < maxRange && value < 5f
            if (near == proximityNear) return
            proximityNear = near
            // Csak a LETAKARÁS pillanatában némítunk.
            if (near && touchModeActive && !lockSuspended) {
                silenceNow()
            }
        }

        override fun onAccuracyChanged(sensor: android.hardware.Sensor?, accuracy: Int) {}
    }

    private fun startProximityWatch() {
        if (proximitySensor != null) return
        try {
            val manager = getSystemService(android.content.Context.SENSOR_SERVICE)
                as android.hardware.SensorManager
            val sensor = manager.getDefaultSensor(android.hardware.Sensor.TYPE_PROXIMITY)
            if (sensor == null) {
                android.util.Log.i(ScreenReaderPrefs.TAG, "nincs kozelseg-erzekelo ezen a keszuleken")
                return
            }
            manager.registerListener(
                proximityListener, sensor, android.hardware.SensorManager.SENSOR_DELAY_NORMAL
            )
            proximitySensor = sensor
            android.util.Log.i(ScreenReaderPrefs.TAG, "kozelseg-erzekelo figyelese elindult")
        } catch (e: Exception) {
            android.util.Log.w(ScreenReaderPrefs.TAG, "kozelseg-erzekelo hiba: ${e.message}")
        }
    }

    private fun stopProximityWatch() {
        try {
            val manager = getSystemService(android.content.Context.SENSOR_SERVICE)
                as android.hardware.SensorManager
            manager.unregisterListener(proximityListener)
        } catch (_: Exception) {
        }
        proximitySensor = null
        proximityNear = false
    }

    // ══════════════════════════════════════════════════════════════════════
    //  SZÖVEG KIJELÖLÉSE ÉS BEILLESZTÉSE
    // ══════════════════════════════════════════════════════════════════════

    /** Tart-e éppen kijelölés. */
    private var selectionMode = false
    private var editingSelectionUnit = ReadingGranularity.CHARACTER
    private data class CursorNavigation(val owner: AccessibilityNodeInfo, val unit: ReadingGranularity)
    private var cursorNavigation: CursorNavigation? = null

    /** Hol kezdődött a kijelölés (karakter-pozíció a mezőben). */
    private var selectionStart = 0

    /**
     * KIJELÖLÉS MÓD be- és kikapcsolása.
     *
     * MŰKÖDÉS: bekapcsolod, majd a MEGSZOKOTT fel-le söpréssel mozogsz — az
     * aktuális részletesség szerint (betű, szó, mondat). Amerre haladsz, a
     * kijelölés NŐ. Kikapcsoláskor a kijelölt szöveg MAGÁTÓL a vágólapra kerül.
     *
     * MIÉRT ÍGY, ÉS NEM UJJAK RAJTATARTÁSÁVAL: a képernyőolvasó a rendszertől
     * KÉSZ mozdulatokat kap ("két ujjal jobbra söpörtek"), nem folyamatos
     * ujjkövetést — nem tudja, hogy egy ujjad épp rajta van-e a kijelzőn.
     * Ez a megoldás viszont UGYANAZT az élményt adja, és a megszokott
     * mozdulatokat használja: nem kell újat tanulni.
     */
    fun toggleSelectionMode() {
        stopContinuousReading()
        ensureNodes()
        val node = filtered.getOrNull(index)

        if (selectionMode) {
            // KIKAPCSOLÁS: a kijelölt szöveg a vágólapra kerül.
            selectionMode = false
            val copied = copySelection(node)
            if (copied != null) {
                sounds?.play(ScreenReaderSounds.Sound.ACTIVATE)
                say("Kijelölés vége. Vágólapra másolva: ${copied.take(60)}")
            } else {
                sounds?.play(ScreenReaderSounds.Sound.OFF)
                say("Kijelölés vége. Nem volt kijelölt szöveg.")
            }
            return
        }

        // BEKAPCSOLÁS — csak szerkeszthető mezőben van értelme.
        if (node?.isPassword == true) {
            say("Jelszómezőben a képernyőolvasó nem indít kijelölést.")
            return
        }
        if (node == null || !node.isEditable) {
            sounds?.play(ScreenReaderSounds.Sound.EDGE)
            say(
                "Ez a szöveg nem jelölhető ki részletenként. " +
                    "Négy ujjal duplán koppintva viszont az egészet lemásolhatod."
            )
            return
        }
        selectionMode = true
        selectionStart = try {
            node.textSelectionEnd.coerceAtLeast(0)
        } catch (_: Exception) {
            0
        }
        sounds?.play(ScreenReaderSounds.Sound.ON)
        val label = if (appliedGestureProfile == ScreenReaderGestureProfile.TALKBACK &&
            granularity == ReadingGranularity.ELEMENT
        ) ReadingGranularity.CHARACTER.label else granularity.label
        say("Kijelölés elindult. Mozogj fel-le a $label szerint. A befejezéshez ismételd meg ezt a mozdulatot.")
    }

    /** A kijelölt szöveg vágólapra másolása. */
    private fun copySelection(node: AccessibilityNodeInfo?): String? {
        if (node == null) return null
        return try {
            if (!ScreenReaderNavigator.refresh(node)) return null
            val start = node.textSelectionStart
            val end = node.textSelectionEnd
            val full = node.text?.toString() ?: return null
            if (start < 0 || end < 0 || start == end) return null
            val from = minOf(start, end).coerceIn(0, full.length)
            val to = maxOf(start, end).coerceIn(0, full.length)
            val selected = full.substring(from, to)
            if (selected.isBlank()) return null
            if (node.isPassword) return null
            if (node.performAction(AccessibilityNodeInfo.ACTION_COPY)) selected
            else {
                val clipboard = getSystemService(android.content.ClipboardManager::class.java) ?: return null
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("SuperDL", selected))
                selected
            }
        } catch (e: Exception) {
            android.util.Log.w(ScreenReaderPrefs.TAG, "kijeloles masolas hiba: ${e.message}")
            null
        }
    }

    /**
     * MOZGÁS KIJELÖLÉS KÖZBEN: a kijelölés NŐ, ahogy haladsz.
     * @return igaz, ha a kijelölés kezelte a mozdulatot
     */
    private fun moveWithSelection(forward: Boolean, unit: ReadingGranularity = granularity): Boolean {
        if (!selectionMode) return false
        val node = filtered.getOrNull(index) ?: return false
        if (!ScreenReaderNavigator.refresh(node) || node.isPassword) return false
        return try {
            val ok = performEditorMovement(node, forward, unit, extend = true)
            if (ok) {
                sounds?.play(ScreenReaderSounds.Sound.NEXT)
                // Bemondjuk, MENNYI van kijelölve — így tudod, hol tartasz.
                ScreenReaderNavigator.refresh(node)
                val len = kotlin.math.abs(node.textSelectionEnd - node.textSelectionStart)
                say("$len karakter kijelölve.")
            }
            ok
        } catch (e: Exception) {
            android.util.Log.w(ScreenReaderPrefs.TAG, "kijeloles mozgas hiba: ${e.message}")
            false
        }
    }

    private fun editorMovementGranularity(unit: ReadingGranularity): Int = when (unit) {
        ReadingGranularity.CHARACTER -> AccessibilityNodeInfo.MOVEMENT_GRANULARITY_CHARACTER
        ReadingGranularity.WORD -> AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD
        else -> AccessibilityNodeInfo.MOVEMENT_GRANULARITY_LINE
    }

    private fun performEditorMovement(
        node: AccessibilityNodeInfo,
        forward: Boolean,
        unit: ReadingGranularity,
        extend: Boolean
    ): Boolean {
        val args = android.os.Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVEMENT_GRANULARITY_INT, editorMovementGranularity(unit))
            putBoolean(AccessibilityNodeInfo.ACTION_ARGUMENT_EXTEND_SELECTION_BOOLEAN, extend)
        }
        val action = if (forward) AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY
            else AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY
        return node.performAction(action, args)
    }

    /**
     * BEILLESZTÉS a vágólapról a kiválasztott szövegmezőbe.
     *
     * A másolás párja: amit egy alkalmazásból kimentettél, azt egy másikba
     * be is tudod tenni — telefonszámot, címet, jelszót.
     */
    fun pasteFromClipboard() {
        stopContinuousReading()
        ensureNodes()
        val node = filtered.getOrNull(index)
        if (node == null || !node.isEditable) {
            sounds?.play(ScreenReaderSounds.Sound.EDGE)
            say("Ide nem lehet beilleszteni. Állj egy szövegmezőre.")
            return
        }
        try {
            if (node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                sounds?.play(ScreenReaderSounds.Sound.ACTIVATE)
                say("Beillesztve.")
            } else {
                sounds?.play(ScreenReaderSounds.Sound.ERROR)
                say("A beillesztés nem sikerült. Ellenőrizd a vágólapot és a szövegmezőt.")
            }
        } catch (e: Exception) {
            sounds?.play(ScreenReaderSounds.Sound.ERROR)
            say("A beillesztés nem sikerült.")
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    //  FELDERÍTÉS ÉRINTÉSSEL
    // ══════════════════════════════════════════════════════════════════════

    private val explorer = TouchExplorer()

    /**
     * Az ujj egy elem fölé ért.
     *
     * KÉT ÁLLAPOT VAN:
     *  - Ha a felderítés MÉG NEM fut: csak mérjük, mennyi ideje áll egy
     *    helyben az ujj. Három másodperc után bekapcsol.
     *  - Ha MÁR FUT: bemondjuk az elemet, és megszólal a térbeli hang.
     */
    private fun handleHoverEnter(event: AccessibilityEvent) {
        if (!touchModeActive || lockSuspended || TrainingState.isActive || talkBackPractice ||
            voiceOverPractice || profileMenu.isNotEmpty()
        ) return
        if (!ScreenReaderPrefs.isTouchExploreEnabled(this)) return

        val node = try {
            event.source
        } catch (_: Exception) {
            null
        }
        if (effectiveGestureProfile() != ScreenReaderGestureProfile.SUPER_DL) {
            if (node == null) return
            ensureNodes()
            val match = filtered.indexOf(node)
            if (match >= 0) {
                index = match
                lastLabel = ScreenReaderNavigator.labelOf(node)
                prepareSegments(node, fromEnd = false)
                say(describeWithCustomLabel(node))
            }
            return
        }
        val isNew = explorer.onHoverEnter(node)

        if (!explorer.active) {
            // MÉG NEM FUT. Ha az ujj ugyanazon az elemen marad a beállított
            // ideig, bekapcsoljuk. A késleltetett ellenőrzés azért kell, mert
            // a rendszer nem szól, ha az ujj NEM mozdul — új esemény nélkül
            // nekünk kell utánanéznünk.
            if (isNew) {
                // A beállított időt MINDEN alkalommal átvesszük: így a
                // menüben elvégzett változtatás azonnal érvényes.
                explorer.holdToStartMs = ScreenReaderPrefs.getExploreHoldMs(this)
                handler.removeCallbacks(exploreStartCheck)
                handler.postDelayed(exploreStartCheck, explorer.holdToStartMs + 100L)
            }
            return
        }

        // MÁR FUT: csak akkor szólunk, ha ÚJ elemre értünk — különben
        // ugyanazt ismételgetnénk, amíg rajta tartod az ujjad.
        if (!isNew) return
        announceExploredNode(node)
    }

    /** A hosszú nyomás ellenőrzése — ezt hívja a késleltetett vizsgálat. */
    private val exploreStartCheck = Runnable {
        if (explorer.shouldStart()) {
            explorer.start()
            sounds?.play(ScreenReaderSounds.Sound.ON)
            say("Felderítés. Húzd az ujjad a képernyőn.")
            // Az elemet is bemondjuk, amin épp áll — hogy ne kelljen elmozdulni.
            handler.postDelayed({ announceExploredNode(explorer.currentNode()) }, 900L)
        }
    }

    /**
     * Az ujj alatti elem bemondása, TÉRBELI hanggal.
     *
     * A hang megmondja, HOL vagy a képernyőn: a magassága a függőleges
     * helyzetet, a bal-jobb aránya a vízszinteset. Fülhallgatóval így néhány
     * pásztázás után megjegyezhető a képernyő térképe.
     */
    private fun announceExploredNode(node: AccessibilityNodeInfo?) {
        val position = TouchExplorer.screenPositionOf(node, screenWidth(), screenHeight())

        if (node == null) {
            // ÜRES TERÜLET: halk kattanás, hogy tudd, nem hallgattunk el.
            position?.let { sounds?.playEmptySpot(it.first, it.second) }
            return
        }

        val label = describeWithCustomLabel(node)
        if (label.isBlank()) {
            position?.let { sounds?.playEmptySpot(it.first, it.second) }
            return
        }

        if (explorer.mayPlaySound() && position != null) {
            sounds?.playAtScreenPosition(position.first, position.second)
        }
        // FÉLBESZAKÍTÓ bemondás: ha gyorsan mozogsz, ne torlódjon fel öt elem
        // neve — mindig az AKTUÁLIS szóljon.
        say(label)
    }

    /**
     * A felderítés vége: az ujj elhagyta a kijelzőt.
     *
     * A FÓKUSZ ODA UGRIK, ahol felemelted — de NEM nyomjuk meg.
     * Vakon a felengedés helye bizonytalan; ha azonnal aktiválna, véletlenül
     * törölnél, küldenél vagy vásárolnál. A megnyomás külön mozdulat.
     */
    private fun finishExploration() {
        handler.removeCallbacks(exploreStartCheck)
        if (!explorer.active) {
            explorer.onTouchEnd()
            return
        }
        val node = explorer.currentNode()
        explorer.stop()

        if (node == null) {
            sounds?.play(ScreenReaderSounds.Sound.EDGE)
            say("Nincs itt elem. A fókusz nem változott.")
            return
        }

        // A fókuszt az elemlistában is átállítjuk, hogy a fel-le söprés
        // innen folytatódjon.
        ensureNodes()
        val found = filtered.indexOfFirst { candidate ->
            try {
                val a = android.graphics.Rect()
                val b = android.graphics.Rect()
                candidate.getBoundsInScreen(a)
                node.getBoundsInScreen(b)
                a == b
            } catch (_: Exception) {
                false
            }
        }
        if (found >= 0) {
            index = found
            lastLabel = ScreenReaderNavigator.labelOf(filtered[found])
        }

        sounds?.play(ScreenReaderSounds.Sound.ACTIVATE)
        say("Fókusz: ${describeWithCustomLabel(node)}. Jobbra söprés a megnyomáshoz.")
    }

    private fun screenWidth(): Int = ScreenReaderDisplay.size(this).x

    private fun screenHeight(): Int = ScreenReaderDisplay.size(this).y

    private fun ensureNodes() {
        // Csak akkor olvasunk újra, ha üres a lista VAGY jelezték, hogy elavult.
        if (nodes.isNotEmpty() && !nodesStale) return

        // TORLÓDÁS-GÁTLÁS: nyugtalan képernyőn (élő adás, csevegő, töltésjelző)
        // felesleges másodpercenként tízszer újraépíteni a teljes elemfát —
        // a felhasználó úgysem tud olyan gyorsan olvasni, a processzort és az
        // akkumulátort viszont eszi. Ilyenkor a MEGLÉVŐ listával dolgozunk
        // tovább, amíg le nem telik a rövid várakozás.
        if (nodes.isNotEmpty() && !changeMonitor.mayRebuild()) return

        // A HELYÜNK MEGJEGYZÉSE, mielőtt eldobnánk a listát.
        // Nem sorszámmal, hanem MAGÁVAL AZ ELEMMEL — így egy átrendeződő
        // listában (csevegő, levelező) sem ugrik el a fókusz.
        val currentAnchor = FocusAnchor.of(filtered.getOrNull(index), index)
        clearNodes()
        val root = activeRootOrFallback()
        val displaySize = ScreenReaderDisplay.size(this)
        nodes = ScreenReaderNavigator.collectNodes(
            root,
            includeDocumentStructure = appliedGestureProfile == ScreenReaderGestureProfile.VOICE_OVER,
            screenWidth = displaySize.x,
            screenHeight = displaySize.y,
            includeUnlabelledControls = includeUnlabelledControls
        )
        nodesStale = false
        changeMonitor.onRebuilt()
        applyFilter()

        // A mentett elem csak az ablak első sikeres bejárásakor irányítja a fókuszt.
        val active = readerWindow
        val cachedAnchor = if (active != null && root != null && filtered.isNotEmpty() && root.windowId == active.id &&
            root.packageName?.toString() == active.packageName
        ) windowPositions.remove(active) else null
        val restored = cachedAnchor?.let { saved ->
            filtered.withIndex().singleOrNull { (_, node) ->
                val label = ScreenReaderNavigator.labelOf(node).orEmpty()
                node.windowId == readerWindow?.id &&
                    node.className?.toString().orEmpty() == saved.className &&
                    (saved.viewId.isBlank() || node.viewIdResourceName == saved.viewId) &&
                    label == saved.label && (saved.label.isNotBlank() || saved.viewId.isNotBlank())
            }?.index
        }
        val found = restored ?: FocusAnchor.findIn(currentAnchor, filtered)
        if (found >= 0) {
            index = found
            return
        }
        index = index.coerceIn(0, (filtered.size - 1).coerceAtLeast(0))
    }

    /**
     * AZ AKTÍV ABLAK GYÖKERE — és ha a rendszer épp nem adja meg, a legfelső
     * alkalmazás-ablaké.
     *
     * A rendszer néha üres kézzel tér vissza: képernyőváltás közepén, egyes
     * gyártók (Xiaomi, Samsung) saját felületein, vagy olyan felugró ablaknál,
     * ami nem veszi át a fókuszt. Ilyenkor eddig azt hallottad: „Nincs
     * felolvasható elem" — pedig a képernyő tele volt. Most ilyenkor a
     * legfelül lévő alkalmazás-ablakot olvassuk: azt, amit látsz.
     */
    private fun activeRootOrFallback(): AccessibilityNodeInfo? {
        val root = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        }
        val keyboardIsRoot = root != null && runCatching {
            windows.any { it.id == root.windowId &&
                it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        }.getOrDefault(false)
        if (root != null && !keyboardIsRoot) return root
        if (keyboardIsRoot || editorWindowId != null) applicationWindowBehindKeyboard()?.root?.let { return it }
        return try {
            windows
                .filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
                .maxByOrNull { it.layer }
                ?.root
        } catch (_: Exception) {
            null
        }
    }

    /** A módra szűrt lista előállítása a teljes elemlistából. */
    private fun applyFilter() {
        val candidates = if (mode == NavigationMode.ALL) nodes
            else nodes.filter { ScreenReaderFilter.matches(it, mode) }
        val group = voiceOverGroups.lastOrNull()?.node
        filtered = if (group == null) candidates else candidates.filter { isInsideGroup(it, group) }
    }

    private fun isInsideGroup(node: AccessibilityNodeInfo, group: AccessibilityNodeInfo): Boolean {
        if (node.windowId != group.windowId || node == group) return false
        return generateSequence(node.parent) { it.parent }.take(32).any { it == group }
    }

    @Suppress("DEPRECATION")
    private fun enterVoiceOverGroup() {
        ensureNodes()
        val entry = filtered.getOrNull(index)
        if (entry == null) {
            say("Nincs kijelölt elem.")
            return
        }
        val activeGroup = voiceOverGroups.lastOrNull()?.node
        val group = generateSequence(entry) { it.parent }.take(32)
            .takeWhile { it != activeGroup && it.parent != null }
            .firstOrNull { candidate ->
                // A lapos Android-listában az elem maga is lehet csoportjelölő.
                // Ha az app csak a gyereket adja át, a legközelebbi értelmes szülőt használjuk.
                val children = filtered.count { isInsideGroup(it, candidate) }
                if (candidate == entry) children > 0 && !candidate.isEditable
                else children >= 2 && (candidate.isScrollable || candidate.collectionInfo != null ||
                    (candidate.childCount >= 2 && !candidate.isClickable))
            }
        if (group == null) {
            say("Itt nincs bejárható csoport.")
            return
        }
        voiceOverGroups.add(VoiceOverGroup(AccessibilityNodeInfo.obtain(group), AccessibilityNodeInfo.obtain(entry)))
        applyFilter()
        focusAfterVoiceOverGroupChange("Belépés a csoportba. ${filtered.size} elem.", 0)
    }

    private fun leaveVoiceOverGroup() {
        val group = voiceOverGroups.removeLastOrNull()
        if (group == null) {
            say("Nincs megnyitott csoport.")
            return
        }
        ensureNodes()
        applyFilter()
        val entryIndex = filtered.indexOf(group.entry)
        focusAfterVoiceOverGroupChange(
            if (voiceOverGroups.isEmpty()) "Kilépés a csoportból." else "Vissza a külső csoportba.",
            entryIndex.coerceAtLeast(0)
        )
    }

    private fun focusAfterVoiceOverGroupChange(announcement: String, position: Int) {
        index = position
        val node = filtered.getOrNull(index)
        lastLabel = node?.let { ScreenReaderNavigator.labelOf(it) }
        if (node == null) {
            segments = emptyList()
            say(announcement)
            return
        }
        markSystemFocus(node)
        prepareSegments(node, fromEnd = false)
        say("$announcement ${describeWithCustomLabel(node)}")
    }

    // ── BESZÉDSEBESSÉG ÉS CSÚSZKÁK ──────────────────────────────────────────

    /** Egy lépés a sebességben. Kicsi, hogy ne ugorjon át a jó fölött. */
    private val SEBESSEG_LEPES = 0.1f

    /**
     * CSÚSZKA-E EZ AZ ELEM.
     *
     * HÁROM JELET NÉZÜNK, mert egy jel kevés:
     *
     * - `rangeInfo`: ez a mérvadó. Ha az elem megmondja, hogy van
     *   minimuma, maximuma és pillanatnyi értéke, akkor csúszka, akárminek
     *   is hívják az osztályát.
     * - az osztály neve (`SeekBar`, `Slider`, `RatingBar`): régebbi és
     *   egyedi elemek nem mindig adnak `rangeInfo`-t.
     * - a SET_PROGRESS művelet megléte: a Material csúszkák ezzel jelzik
     *   magukat akkor is, ha az osztálynevük semmitmondó.
     *
     * A haladásjelzőt (ProgressBar) SZÁNDÉKOSAN nem vesszük ide: annak is
     * van `rangeInfo`-ja, de nem állítható — ott a fel-le söprés csak
     * hiábavaló próbálkozás lenne. Ezért kérjük külön az állíthatóság
     * valamelyik jelét is.
     */
    private fun csuszkaE(node: AccessibilityNodeInfo): Boolean {
        val cls = node.className?.toString().orEmpty()
        val nevRe = cls.contains("SeekBar", true) ||
            cls.contains("Slider", true) ||
            cls.contains("RatingBar", true)
        val allithato = try {
            node.actionList.any {
                it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id ||
                    it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ||
                    it.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            }
        } catch (_: Exception) {
            false
        }
        val vanTartomany = try {
            node.rangeInfo != null
        } catch (_: Exception) {
            false
        }
        return (nevRe || vanTartomany) && (allithato || nevRe)
    }

    /**
     * A SEBESSÉG-ÁLLÍTÁS ELINDÍTÁSA.
     *
     * Miért mód, és nem két külön gesztus: két szabad mozdulat nem volt, egy
     * viszont igen. Így is jobb — a módban a MEGSZOKOTT fel-le mozdulattal
     * lehet állítani, nem kell új mozdulatot megtanulni, és annyit lépegetsz,
     * amennyit akarsz.
     */
    private fun sebessegModInditas() {
        allitasMod = AllitasMod.SEBESSEG
        csuszkaNode = null
        sounds?.play(ScreenReaderSounds.Sound.FIELD)
        val most = ScreenReaderPrefs.speechRate(this)
        sayInfo(
            "Beszédsebesség: ${sebessegSzoban(most)}. " +
                "Söpörj felfelé a gyorsításhoz, lefelé a lassításhoz. " +
                "Jobbra vagy balra: kész."
        )
    }

    /**
     * A SEBESSÉG SZÁMA EMBERI SZÓVAL.
     *
     * „Egész egy" helyett „száztíz százalék" — vakon egy százalék
     * elképzelhető, egy tizedes tört kevésbé. A normálhoz képest mondjuk,
     * mert az a fogódzó: tudni akarod, mennyivel tértél el tőle.
     */
    private fun sebessegSzoban(rate: Float): String {
        val szazalek = Math.round(rate * 100)
        return when {
            szazalek == 100 -> "normál"
            else -> "$szazalek százalék"
        }
    }

    /**
     * A CSÚSZKA-MÓD ELINDÍTÁSA.
     *
     * A HIBA, AMIT EZ JAVÍT (Alph, 2026-09-10): „ha valamilyen elemhez csúszka
     * tartozik, azt nem tudja az olvasó kezelni. Azt mondja, hogy nem nyomható
     * az adott elem."
     *
     * Igaza volt, és az ok egyszerű: a csúszkát NEM MEGNYOMNI kell. Az
     * Androidban a csúszka nem kattintható elem, tehát a megnyomás tényleg
     * nem sikerült — a program pedig ezt jelentette vissza, szó szerint és
     * teljesen félrevezetően. Aki ezt hallja, azt hiszi, elromlott valami,
     * pedig csak rossz kérdést tettünk fel az elemnek.
     *
     * Egy csúszkát ÁLLÍTANI lehet: kisebbre, nagyobbra. Ez pedig ugyanaz a
     * fel-le mozdulat, amit a felhasználó már ismer.
     */
    private fun csuszkaModInditas(node: AccessibilityNodeInfo) {
        allitasMod = AllitasMod.CSUSZKA
        csuszkaNode = node
        sounds?.play(ScreenReaderSounds.Sound.FIELD)
        sayInfo(
            "Csúszka. ${csuszkaAllas(node)}. " +
                "Söpörj felfelé a növeléshez, lefelé a csökkentéshez. " +
                "Jobbra vagy balra: kész."
        )
    }

    /** A csúszka pillanatnyi állása felolvasva — százalékban, ha lehet. */
    private fun csuszkaAllas(node: AccessibilityNodeInfo): String {
        val r = try {
            node.rangeInfo
        } catch (_: Exception) {
            null
        } ?: return node.text?.toString().orEmpty().ifBlank { "állás ismeretlen" }
        val min = r.min
        val max = r.max
        val ertek = r.current
        // SZÁZALÉK, ha van értelmes tartomány. Egy „hét egész kettő" típusú
        // nyers szám vakon semmit nem mond arról, hol tartasz a csúszkán.
        return if (max > min) {
            val szazalek = Math.round((ertek - min) / (max - min) * 100f)
            "$szazalek százalék"
        } else {
            "${Math.round(ertek)}"
        }
    }

    /**
     * A FEL-LE ÉS A KILÉPÉS ÁLLÍTÁS KÖZBEN.
     *
     * A jobbra és a balra EGYARÁNT kilép. Állításnál nincs értelme
     * „mégsem"-nek: amit közben hallottál, az már beállt — a csúszka is, a
     * sebesség is. Ha visszaállítanánk, az lenne a meglepetés.
     */
    private fun kezelAllitas(gestureId: Int) {
        when (gestureId) {
            GESTURE_SWIPE_UP -> allitasLep(+1)
            GESTURE_SWIPE_DOWN -> allitasLep(-1)
            else -> allitasBezar(csendben = false)
        }
    }

    private fun allitasLep(irany: Int) {
        when (allitasMod) {
            AllitasMod.SEBESSEG -> {
                val most = ScreenReaderPrefs.speechRate(this)
                val uj = (most + irany * SEBESSEG_LEPES).coerceIn(0.5f, 3.0f)
                if (kotlin.math.abs(uj - most) < 0.001f) {
                    sounds?.play(ScreenReaderSounds.Sound.EDGE)
                    // A SZÉLÉN IS MEGMONDJUK, HOL VAGYUNK. Enélkül egy néma
                    // koppanás azt is jelenthetné, hogy elromlott valami.
                    sayInfo(
                        if (irany > 0) "Ez a leggyorsabb. ${sebessegSzoban(most)}."
                        else "Ez a leglassabb. ${sebessegSzoban(most)}."
                    )
                    return
                }
                ScreenReaderPrefs.setSpeechRate(this, uj)
                // A VISSZAJELZÉS MÁR AZ ÚJ TEMPÓVAL SZÓL — ez a lényeg: nem
                // elolvasni akarod a számot, hanem HALLANI, milyen lett.
                sayInfo(sebessegSzoban(uj))
            }
            AllitasMod.CSUSZKA -> {
                val node = csuszkaNode
                if (node == null) {
                    allitasBezar(csendben = true)
                    return
                }
                val siker = csuszkatAllit(node, irany > 0)
                if (siker) {
                    sounds?.play(ScreenReaderSounds.Sound.NEXT)
                    // Friss beolvasás: az elem állapota az állítás után
                    // változott, a régi példány még a régit mondaná.
                    val friss = try {
                        node.refresh(); node
                    } catch (_: Exception) {
                        node
                    }
                    sayInfo(csuszkaAllas(friss))
                } else {
                    sounds?.play(ScreenReaderSounds.Sound.EDGE)
                    sayInfo(
                        if (irany > 0) "Nem lehet tovább növelni."
                        else "Nem lehet tovább csökkenteni."
                    )
                }
            }
            AllitasMod.NINCS -> {}
        }
    }

    /**
     * A CSÚSZKA TÉNYLEGES ÁLLÍTÁSA — KÉT ÚTON.
     *
     * 1. ACTION_SET_PROGRESS (Android 7 óta): pontos, mi mondjuk meg az új
     *    értéket. A lépés a tartomány huszada — elég finom a hangerőhöz, és
     *    elég nagy ahhoz, hogy húsz mozdulattal végig lehessen menni.
     * 2. Ha az elem ezt nem támogatja: a görgetés előre és vissza. Sok
     *    csúszka ezt ismeri, és a rendszer maga dönti el a lépésközt.
     *
     * A kettő közül az elsőt próbáljuk előbb, mert az kiszámítható.
     */
    private fun csuszkatAllit(node: AccessibilityNodeInfo, novel: Boolean): Boolean {
        val r = try {
            node.rangeInfo
        } catch (_: Exception) {
            null
        }
        if (r != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
            val min = r.min
            val max = r.max
            if (max > min) {
                val lepes = (max - min) / 20f
                val uj = (r.current + if (novel) lepes else -lepes).coerceIn(min, max)
                if (kotlin.math.abs(uj - r.current) < 0.0001f) return false
                val args = android.os.Bundle().apply {
                    putFloat(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,
                        uj
                    )
                }
                val ok = try {
                    node.performAction(
                        AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                        args
                    )
                } catch (_: Exception) {
                    false
                }
                if (ok) return true
            }
        }
        return try {
            node.performAction(
                if (novel) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            )
        } catch (_: Exception) {
            false
        }
    }

    private fun allitasBezar(csendben: Boolean) {
        val volt = allitasMod
        allitasMod = AllitasMod.NINCS
        csuszkaNode = null
        if (csendben || volt == AllitasMod.NINCS) return
        sounds?.play(ScreenReaderSounds.Sound.ACTIVATE)
        when (volt) {
            AllitasMod.SEBESSEG ->
                sayInfo("Beszédsebesség beállítva: ${sebessegSzoban(ScreenReaderPrefs.speechRate(this))}.")
            AllitasMod.CSUSZKA -> sayInfo("Kész.")
            AllitasMod.NINCS -> {}
        }
    }

    /**
     * A TEMPÓ ÉRVÉNYESÍTÉSE MINDEN MEGSZÓLALÁS ELŐTT.
     *
     * MIÉRT ITT, ÉS MIÉRT MINDEN ALKALOMMAL. A képernyőolvasó szolgáltatás a
     * bekapcsolástól a telefon újraindításáig él. A beszédmotorja a tempót
     * eddig EGYSZER, induláskor olvasta ki — tehát ami sebességgel elindult,
     * azzal is maradt. Aki menet közben állította át, a menüben hallotta a
     * változást, a képernyőolvasóban nem. Kívülről ez pontosan úgy hangzik,
     * mintha a program „fölvett volna egy automatikus sebességet". (Alph,
     * 2026-09-10.)
     *
     * Egy beállítás-olvasás megszólalásonként elhanyagolható költség, cserébe
     * a változás AZONNAL hallatszik — ami egy sebesség-állításnál nem
     * kényelem, hanem maga a funkció: hallani kell, amit beállítasz.
     */
    private fun applySpeechRate() {
        val motor = tts ?: return
        val kert = ScreenReaderPrefs.speechRate(this)
        if (kotlin.math.abs(motor.speechRate - kert) > 0.001f) {
            motor.speechRate = kert
        }
    }

    private fun rememberScreenContent(node: AccessibilityNodeInfo, text: String) {
        if (!lockSuspended && !TrainingState.isActive && tts?.outputMuted == false &&
            !node.isPassword && !node.isEditable
        ) speechHistory.add(text)
    }

    private fun sayScreenContent(node: AccessibilityNodeInfo, text: String) {
        rememberScreenContent(node, text)
        say(text)
    }

    private fun say(text: String) {
        applySpeechRate()
        lastSpoken = text
        // A GESZTUS-ISKOLA SZÖVEGÉT NEM FORDÍTJUK EL.
        //
        // Az órák és a vizsga a VALÓDI, FIZIKAI mozdulatot nevezik meg
        // („Söpörj JOBBRA, hogy megnyomd"), és a gyakorlat is a fizikai
        // gesztust várja vissza. Ha a szófordító elforgatott módban ezt is
        // átírná, a tanárnő „felfelé"-t mondana, közben jobbra söprést várna
        // — vagyis pont a tanulás közben hazudna a program. Egy tanuló, aki
        // épp most ismerkedik a mozdulatokkal, ezt magára venné.
        //
        // Ugyanaz az elv, mint a „Felület elforgatása" menüpont szabályánál:
        // ami MÁR fizikai irányokban beszél, azt nem fordítjuk le újra.
        val prepared = if (TrainingState.mode != TrainingState.Mode.OFF) {
            com.superdl.launcher.gestures.GestureWords.literal(text)
        } else {
            text
        }
        tts?.speak(prepared)
    }

    /**
     * A PROGRAM SAJÁT ÜZENETE — más hangszínnel, mint a képernyő tartalma.
     *
     * Így a felhasználó egy pillanat alatt tudja, hogy amit hall, NEM az
     * alkalmazásból jött, hanem a SuperDL mondja neki. Enélkül a szövegből
     * kellene kitalálnia — és ez félreértésekhez vezet ("a bank azt mondta,
     * hogy nincs hálózat" — nem, a program mondta).
     */
    private fun sayInfo(text: String) {
        applySpeechRate()
        lastSpoken = text
        tts?.speak(text, com.superdl.launcher.tts.SpeechRole.SYSTEM)
    }

    /**
     * FIGYELMEZTETÉS — mélyebb, lassabb hang.
     * A mélyebb hang ösztönösen komolyabbnak hat, a lassúbb tempó időt ad
     * felfogni. Hibáknál és "nem sikerült" üzeneteknél használjuk.
     */
    private fun sayWarning(text: String) {
        lastSpoken = text
        tts?.speak(text, com.superdl.launcher.tts.SpeechRole.WARNING)
    }

    /**
     * Az elemlista ürítése — a rendszer-objektumokat EL KELL ENGEDNI.
     *
     * Enélkül minden képernyőváltásnál ottmaradtak a régi elemek a memóriában
     * (300 elem képernyőnként), ami hosszú használat mellett lassuláshoz
     * vezetett volna.
     */
    private fun clearNodes() {
        if (nodes.isEmpty()) return
        ScreenReaderNavigator.recycleAll(nodes)
        nodes = emptyList()
        // A SZŰRT LISTÁT IS ÜRÍTENI KELL.
        //
        // JAVÍTVA: a szűrt lista UGYANAZOKRA az elemekre mutatott, amiket az
        // imént felszabadítottunk. Ha utána bárki hozzányúlt (mert a kód
        // ebből dolgozik), az már FELSZABADÍTOTT elem lett volna — ez
        // kiszámíthatatlan viselkedést és összeomlást okozhat.
        filtered = emptyList()
    }

    private fun move(delta: Int, elementOnly: Boolean = false) {
        stopContinuousReading()
        // KIJELÖLÉS közben a fel-le mozgás a kijelölést NÖVELI, nem elemet vált.
        if (moveWithSelection(delta > 0)) return

        // NYUGTALAN KÉPERNYŐ: ha a felület folyamatosan frissül (élő adás,
        // csevegő, töltésjelző), EGYSZER megmondjuk. Enélkül a felhasználó azt
        // hinné, a program akadozik vagy elromlott — pedig csak becsületesen
        // követi, ami a képernyőn történik.
        if (changeMonitor.shouldAnnounceRestless()) {
            say(
                "Ez a képernyő folyamatosan frissül, ezért csendesebb módra váltottam. " +
                    "A léptetés működik."
            )
        }
        ensureNodes()
        if (filtered.isEmpty()) {
            sounds?.play(ScreenReaderSounds.Sound.EDGE)
            say(
                if (mode == NavigationMode.ALL) "Nincs felolvasható elem ezen a képernyőn."
                else "Ebben a módban nincs elem: ${mode.label}."
            )
            return
        }

        // RÉSZLETESSÉG: ha nem elem-szinten olvasunk, előbb a jelenlegi elem
        // szövegén belül lépkedünk, és csak a végén megyünk tovább.
        if (!elementOnly && granularity != ReadingGranularity.ELEMENT && segments.isNotEmpty()) {
            val nextSeg = segmentIndex + delta
            if (nextSeg in segments.indices) {
                segmentIndex = nextSeg
                speakSegment()
                return
            }
            // A szöveg végére (vagy elejére) értünk: jöhet a következő elem.
        }

        // ÖNMŰKÖDŐ GÖRGETÉS a lista szélén.
        //
        // MIÉRT: eddig a lista végén KÖRBEUGROTT az elejére — pedig a
        // képernyőn kívül még volt tartalom. A felhasználónak kézzel kellett
        // görgetnie, ami külön mozdulat, és könnyű elfelejteni. Egy hosszú
        // listában (üzenetek, névjegyek, weboldal) ez a leggyakoribb bosszúság.
        //
        // Most, ha a szélén továbblépnél, ELŐBB megpróbálunk görgetni. Csak ha
        // az sem megy — tehát tényleg a tartalom vége —, akkor jelezzük a szélt.
        val atEdge = (delta > 0 && index == filtered.lastIndex) ||
            (delta < 0 && index == 0)
        if (atEdge && voiceOverGroups.isNotEmpty()) {
            val group = voiceOverGroups.last().node
            val action = if (delta > 0) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            if (group.isScrollable && group.performAction(action)) {
                nodesStale = true
                return
            }
            sounds?.play(ScreenReaderSounds.Sound.EDGE)
            say(if (delta > 0) "A csoport vége." else "A csoport eleje.")
            return
        }
        if (atEdge && tryAutoScroll(delta > 0)) return

        index = (index + delta + filtered.size) % filtered.size
        val node = filtered[index]

        // Ha az elem közben eltűnt (az alkalmazás átrajzolta a képernyőt),
        // frissen olvassuk be a listát, és onnan lépünk tovább.
        if (!ScreenReaderNavigator.refresh(node)) {
            nodesStale = true
            ensureNodes()
            if (filtered.isEmpty()) {
                sounds?.play(ScreenReaderSounds.Sound.EDGE)
                say("A képernyő megváltozott, nincs felolvasható elem.")
                return
            }
            index = index.coerceIn(0, filtered.lastIndex)
        }

        // A mozgás-hang mellett a VÉKONY PITTYEGÉS mutatja a helyzetet:
        // két oktávot fog át a lista eleje és vége között.
        sounds?.play(
            if (delta > 0) ScreenReaderSounds.Sound.NEXT else ScreenReaderSounds.Sound.PREV
        )
        sounds?.playPercent(positionRatio())
        val current = filtered[index]
        markSystemFocus(current)
        lastLabel = ScreenReaderNavigator.labelOf(current)
        prepareSegments(current, fromEnd = delta < 0)
        // KAPCSOLÓ ÁLLAPOTA HANGGAL: ha az elem be- vagy kikapcsolható,
        // rögtön hallod, MELYIK állapotban van — nem kell megvárni a
        // felolvasás végét.
        playStateSound(current)

        if (granularity == ReadingGranularity.ELEMENT || segments.size <= 1) {
            val counter = if (ScreenReaderPrefs.isSpeakCounter(this)) {
                ". ${index + 1} / ${filtered.size}"
            } else ""
            sayScreenContent(current, "${describeWithCustomLabel(current)}$counter")
        } else {
            speakSegment()
        }
        ScreenReaderPrefs.reportSuccess(this)
    }

    /**
     * Az elem leírása, a SAJÁT ELNEVEZÉST előnyben részesítve.
     * Ha egyszer elnevezted, az a név a legjobb — jobb, mint bármi, amit a
     * program kitalálhatna.
     */
    private fun describeWithCustomLabel(node: AccessibilityNodeInfo): String {
        val pkg = currentPackage
        if (pkg != null) {
            val extra = if (node.isCheckable) {
                if (node.isChecked) ", bekapcsolva" else ", kikapcsolva"
            } else ""

            // 1. PONTOS TALÁLAT: ugyanaz a kulcs. Ez a régi, bevált út —
            //    változatlanul ez az első.
            ScreenReaderLabels.labelFor(this, node, pkg)?.let { custom ->
                return "$custom$extra"
            }

            // 2. UJJLENYOMAT: a kulcs nem talált, de lehet, hogy csak
            //    elmozdult az elem. Itt eddig egyszerűen elveszett a név.
            //
            //    A LÉNYEG A BIZONYTALANSÁG KIMONDÁSA: ha az egyezés nem elég
            //    erős, a program NEM állítja, hanem valószínűsíti. A "gomb"
            //    is ott marad a mondatban, hogy tudd, ez nem biztos tudás.
            //    Inkább hallgat, mint téveszt — de ha sejt valamit, azt
            //    sejtésként mondja el, nem hallgatja el.
            val match = try {
                ScreenReaderLabels.matchByFingerprint(
                    this, node, pkg, screenWidth(), screenHeight()
                )
            } catch (_: Exception) {
                null
            }
            // MIÉRT: a BIZONYTALAN egyezés csak névtelen elemre kerülhet — ha
            // az elemnek van saját szövege, egy hasonló elem neve ne írja felül.
            val hasOwnText = try {
                !node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank()
            } catch (_: Exception) {
                false
            }
            if (match != null && (match.sure || !hasOwnText)) {
                return speakMatch(match, node, extra)
            }

            // 3. KÖZÖSSÉGI CÍMKE. VASSZABÁLY: ez az UTOLSÓ út — a saját
            //    címkéd mindig veri a közösét, mert a fentiek előbb futnak le.
            //    Amit valaki más adott, azt csak akkor halljuk, ha nekünk
            //    magunknak nincs jobb nevünk rá.
            val shared = try {
                LabelPackStore.match(
                    this, node, pkg,
                    ScreenReaderLabels.keyOf(node, pkg),
                    screenWidth(), screenHeight()
                )
            } catch (_: Exception) {
                null
            }
            if (shared != null && (shared.sure || !hasOwnText)) {
                return speakMatch(shared, node, extra)
            }
        }
        return ScreenReaderNavigator.describe(node)
    }

    /**
     * A találat kimondása — a BIZONYTALANSÁGGAL együtt.
     *
     * Ha az egyezés nem elég erős, a program nem állít, hanem valószínűsít, és
     * ott hagyja az eredeti leírást is, hogy legyen mihez viszonyítani.
     * Inkább hallgat, mint téveszt — de ha sejt valamit, azt sejtésként mondja
     * el, nem hallgatja el.
     */
    private fun speakMatch(
        match: ScreenReaderLabels.Match,
        node: AccessibilityNodeInfo,
        extra: String
    ): String = if (match.sure) {
        "${match.label}$extra"
    } else {
        "valószínűleg ${match.label}$extra, ${ScreenReaderNavigator.describe(node)}"
    }

    /** Az aktuális elem szövegének felbontása a kért részletességre. */
    private fun prepareSegments(node: AccessibilityNodeInfo, fromEnd: Boolean) {
        val text = ScreenReaderNavigator.labelOf(node).orEmpty()
        segments = ScreenReaderFilter.segments(text, granularity)
        segmentIndex = if (fromEnd && segments.isNotEmpty()) segments.lastIndex else 0
    }

    /** A szöveg aktuális darabjának kimondása. */
    private fun speakSegment() {
        val seg = segments.getOrNull(segmentIndex) ?: return
        sounds?.play(ScreenReaderSounds.Sound.NEXT)
        val spoken = if (granularity == ReadingGranularity.CHARACTER) {
            ScreenReaderFilter.speakCharacter(seg, ScreenReaderPrefs.isPhonetic(this))
        } else {
            seg
        }
        say(spoken)
    }

    private fun activateCurrent() {
        stopContinuousReading()
        // PÁRBESZÉDNÉL a jobbra söprés a MEGERŐSÍTŐ gombot nyomja meg —
        // nem kell odanavigálni, és nem lehet véletlenül a rosszat választani.
        if (confirmDialogIfPresent()) return
        ensureNodes()
        val node = filtered.getOrNull(index)
        if (node == null) {
            sounds?.play(ScreenReaderSounds.Sound.ERROR)
            tts?.speak("Nincs kiválasztott elem.")
            return
        }
        // SZÖVEGMEZŐ: nem "megnyomni" kell, hanem beleállni — ilyenkor jön elő a
        // billentyűzet, amivel be lehet írni (a rendszer hangbevitele is onnan
        // érhető el). A jelenlegi tartalmat felolvassuk, hogy tudd, mi van benne.
        if (node.isEditable) {
            val focused = try {
                node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) ||
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            } catch (_: Exception) {
                false
            }
            if (focused) {
                sounds?.play(ScreenReaderSounds.Sound.FIELD)
                tts?.speak("Szövegmező kiválasztva. ${ScreenReaderNavigator.describeFieldContent(node)}")
            } else {
                sounds?.play(ScreenReaderSounds.Sound.ERROR)
                tts?.speak("A szövegmező nem választható ki.")
            }
            return
        }

        // CSÚSZKA: NEM MEGNYOMNI KELL, HANEM ÁLLÍTANI.
        //
        // Ez a sor a válasz Alph jelentésére: „ha valamilyen elemhez csúszka
        // tartozik, azt nem tudja az olvasó kezelni, azt mondja, hogy nem
        // nyomható az adott elem." A csúszka az Androidban nem kattintható,
        // tehát a megnyomás tényleg nem sikerült — csak épp rossz kérdést
        // tettünk fel neki. Hangerő, fényerő, lejátszó-pozíció: mind ilyen.
        if (csuszkaE(node)) {
            csuszkaModInditas(node)
            return
        }

        // A KAPCSOLÓ ÁLLAPOTÁT A MEGNYOMÁS ELŐTT olvassuk ki: utána már az új
        // állapotot látnánk, és nem tudnánk, mit AKART a felhasználó.
        val wantedState = if (node.isCheckable) !node.isChecked else null

        // pressNode: ha a rendes kérés nem ér célba, valódi koppintás
        // (lásd tapAtNode — így működnek a TikTok kamera gombjai is).
        val ok = pressNode(node)
        if (ok) {
            recordStep(com.superdl.launcher.macro.TaskStep.Action.CLICK, node, wantedState)
            sounds?.play(ScreenReaderSounds.Sound.ACTIVATE)
            // KAPCSOLÓNÁL azonnal jelezzük az ÚJ állapotot — eddig ehhez
            // le kellett söpörni és visszalépni.
            announceStateAfterActivate(node)
        } else {
            sounds?.play(ScreenReaderSounds.Sound.ERROR)
            tts?.speak("Ez az elem nem nyomható meg.")
        }
        // KAPCSOLÓNÁL a képernyő NEM változik, csak az állapot billen át —
        // ezért az elemlistát MEGTARTJUK, csak elavultnak jelöljük.
        // (Ha itt kiürítenénk, az elem hivatkozása is megszűnne, és a
        // késleltetett állapot-ellenőrzés nem működne.)
        if (node.isCheckable) {
            nodesStale = true
        } else {
            clearNodes()
            lastLabel = null
        }
    }

    /**
     * A RENDSZER IS TUDJA, HOL ÁLLUNK.
     *
     * Eddig csak MI tudtuk, melyik elemen áll a felhasználó — a telefon nem.
     * Ennek három csendes következménye volt:
     *
     * 1. A TalkBackből hozott egyujjas DUPLA KOPPINTÁS (amit szándékosan
     *    szabadon hagytunk) nem azt nyomta meg, amin álltál: a rendszer nem
     *    tudta, mi az. Most tudja, tehát a megszokott mozdulat is működik.
     * 2. A félig kilógó listaelemet a lista nem görgette be a képernyőre.
     *    A rendszer-fókuszra a listák maguktól begörgetik az elemet.
     * 3. Némely lejátszó csak akkor mutatja a vezérlőit, ha fókusz van rajta.
     *
     * Ez ugyanaz, amit minden képernyőolvasó csinál. Ha nem sikerül, csendben
     * továbbmegyünk — a saját léptetésünk ettől független.
     */
    private fun markSystemFocus(node: AccessibilityNodeInfo) {
        try {
            node.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
        } catch (_: Exception) {
        }
    }

    /**
     * MEGNYOMÁS, MINDEN ÚTON EGYFORMÁN: előbb a rendes kérés, és ha az nem
     * ér célba, valódi koppintás. Ezt használja a sima megnyomás, a
     * párbeszéd igen/nem gombja és a műveletsor visszajátszása is — így ami
     * kézzel megy, az a rögzített műveletsorban is menni fog.
     */
    private fun pressNode(node: AccessibilityNodeInfo): Boolean {
        // Folyamatban lévő befecskendezést nem szakítunk meg új aktiválással.
        if (fallbackTapSession.pending) return false
        // A NAPLÓ MEGMONDJA, MELYIK ÚT MENT. A TikTok Live lapfülénél (2026-09-25)
        // nem derült ki, miért nem történt semmit — mert csendben siker lett.
        if (ScreenReaderNavigator.activate(node)) {
            android.util.Log.i(ScreenReaderPrefs.TAG, "megnyomas: rendes keres (megnyomhato elem)")
            return true
        }
        if (tapAtNode(node)) return true
        if (ScreenReaderNavigator.offersClick(node)) {
            val ok = try {
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            } catch (_: Exception) {
                false
            }
            android.util.Log.i(ScreenReaderPrefs.TAG, "megnyomas: felkinalt keres -> $ok")
            return ok
        }
        android.util.Log.i(ScreenReaderPrefs.TAG, "megnyomas: egyik ut sem ment")
        return false
    }

    /**
     * HOSSZÚ NYOMÁS ugyanígy: ha a rendes kérés nem megy, az ujjat a
     * rendszer hosszú-nyomás idejénél kicsit tovább tartjuk az elemen.
     */
    private fun longPressNode(node: AccessibilityNodeInfo): Boolean {
        if (fallbackTapSession.pending) return false
        return ScreenReaderNavigator.longPress(node) ||
            tapAtNode(node, android.view.ViewConfiguration.getLongPressTimeout().toLong() + 300L)
    }

    /**
     * Fizikai aktiválás az Android műveletét elutasító egyedi vezérlőknek.
     * MIÉRT: dispatchGesture(true) csak a küldést igazolja. A régi egyetlen
     * koppintást az érintéses felfedezés fókuszálássá alakíthatta, így a
     * TikTok Alkotás/LIVE fül nem kapott kattintást, bár a callback lefutott.
     */
    private fun tapAtNode(node: AccessibilityNodeInfo, holdMs: Long = 60L): Boolean {
        val r = android.graphics.Rect()
        try {
            if (!node.refresh() || !node.isVisibleToUser || !node.isEnabled) return false
            val activeRoot = activeRootOrFallback() ?: return false
            if (activeRoot.windowId != node.windowId) return false
            node.getBoundsInScreen(r)
        } catch (_: Exception) {
            return false
        }
        val displaySize = ScreenReaderDisplay.size(this)
        if (displaySize.x <= 0 || displaySize.y <= 0 ||
            !r.intersect(0, 0, displaySize.x, displaySize.y) || r.isEmpty) return false

        val token = fallbackTapSession.begin() ?: return false
        val plan = FallbackTapPlan.create(
            touchModeActive, android.os.Build.VERSION.SDK_INT >= 30,
            holdMs, android.view.ViewConfiguration.getTapTimeout().toLong()
        )
        val timeout = Runnable {
            if (finishFallbackTap(token)) {
                android.util.Log.w(ScreenReaderPrefs.TAG, "tartalek koppintas: visszajelzesi idokorlat")
            }
        }
        try {
            if (plan.passthrough) {
                // Csak a cél középpontja körül: a többi érintés és a profil
                // billentyűzet-/élterületei a megszokott kezelésben maradnak.
                val x = r.centerX()
                val y = r.centerY()
                fallbackTapRegion.set(x, y, x + 1, y + 1)
                check(applyVoiceOverPassRegion()) { "A célpont érintési területe nem állítható be." }
            }
            val path = android.graphics.Path().apply { moveTo(r.centerX().toFloat(), r.centerY().toFloat()) }
            val builder = android.accessibilityservice.GestureDescription.Builder()
            plan.strokes.forEach { stroke ->
                builder.addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(
                    path, stroke.startMs, stroke.durationMs
                ))
            }
            val callback = object : GestureResultCallback() {
                override fun onCompleted(d: android.accessibilityservice.GestureDescription?) {
                    handler.removeCallbacks(timeout)
                    finishFallbackTap(token)
                    android.util.Log.i(ScreenReaderPrefs.TAG, "tartalek koppintas: LEMENT, atengedes=${plan.passthrough}")
                }

                override fun onCancelled(d: android.accessibilityservice.GestureDescription?) {
                    handler.removeCallbacks(timeout)
                    if (finishFallbackTap(token)) {
                        android.util.Log.w(ScreenReaderPrefs.TAG, "tartalek koppintas: MEGSZAKADT, nincs ujrakuldes")
                        sounds?.play(ScreenReaderSounds.Sound.ERROR)
                        tts?.speak("Az érintés megszakadt. Próbáld újra.")
                    }
                }
            }
            handler.postDelayed(timeout, plan.timeoutMs)
            val sent = dispatchGesture(builder.build(), callback, handler)
            if (!sent) {
                handler.removeCallbacks(timeout)
                finishFallbackTap(token)
            }
            android.util.Log.i(ScreenReaderPrefs.TAG,
                "tartalek koppintas (${r.centerX()}, ${r.centerY()}): elkuldve=$sent, atengedes=${plan.passthrough}")
            return sent
        } catch (error: Exception) {
            handler.removeCallbacks(timeout)
            finishFallbackTap(token)
            android.util.Log.w(ScreenReaderPrefs.TAG, "tartalek koppintas hiba", error)
            return false
        }
    }

    private fun finishFallbackTap(token: Long): Boolean {
        if (!fallbackTapSession.finish(token)) return false
        fallbackTapRegion.setEmpty()
        // A pillanatnyi billentyűzet- és élterületekből állítjuk vissza,
        // nem egy korábbi állapotot írunk rá az időközben változott képernyőre.
        applyVoiceOverPassRegion()
        return true
    }

    override fun onInterrupt() {
        // A rendszer megszakította a felolvasást.
    }

    override fun onDestroy() {
        fallbackTapSession.cancel()
        fallbackTapRegion.setEmpty()
        if (live === this) live = null
        unregisterUnlockWatcher()
        clearTalkBackPass()
        updateVoiceOverTouch(false)
        updateVoiceOverEdges(false)
        setTouchExploration(false)
        stopProximityWatch()
        handler.removeCallbacksAndMessages(null)
        clearNodes()
        try {
            sounds?.release()
        } catch (_: Exception) {
        }
        sounds = null
        try {
            imageReader?.release()
        } catch (_: Exception) {
        }
        imageReader = null
        try {
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        super.onDestroy()
    }
}
