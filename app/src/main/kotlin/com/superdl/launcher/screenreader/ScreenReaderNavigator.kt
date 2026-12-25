package com.superdl.launcher.screenreader

import android.view.accessibility.AccessibilityNodeInfo

/**
 * A képernyő elemeinek összegyűjtése és leírása.
 *
 * Ez a képernyőolvasó "agya": bejárja a megnyitott alkalmazás elemfáját,
 * kiválogatja azt, ami a felhasználó számára értelmes, és emberi nyelvű
 * leírást készít róla.
 *
 * SZÁNDÉKOSAN EGYSZERŰ: nem célunk a TalkBack teljes tudása. A cél, hogy a
 * gyakori alkalmazások gombjai, szövegei és beviteli mezői elérhetők legyenek a
 * megszokott négy gesztussal.
 */
object ScreenReaderNavigator {

    /** Ennyi elemnél többet nem gyűjtünk (védelem a végtelen listák ellen). */
    private const val MAX_NODES = 300
    private const val MAX_EXTRA_CONTROLS = 100

    /**
     * A képernyő felolvasható elemei, a fa bejárási sorrendjében
     * (ez a legtöbb alkalmazásnál megegyezik a vizuális sorrenddel).
     */
    fun collectNodes(
        root: AccessibilityNodeInfo?,
        includeDocumentStructure: Boolean = false,
        screenWidth: Int = 0,
        screenHeight: Int = 0,
        includeUnlabelledControls: Boolean = false
    ): List<AccessibilityNodeInfo> {
        if (root == null) return emptyList()
        val out = mutableListOf<AccessibilityNodeInfo>()
        val extras = mutableListOf<AccessibilityNodeInfo>()
        try {
            walk(
                root, out,
                spokenByRow = null,
                includeDocumentStructure = includeDocumentStructure,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                includeUnlabelledControls = includeUnlabelledControls,
                extras = extras
            )
        } catch (_: Exception) {
        }
        // A külön kért névtelen vezérlők nem fogyaszthatják el a megszokott
        // elemek keretét: külön gyűlnek, a normál bejárás változatlan marad.
        val result = out + extras
        return if (screenWidth > 0 && screenHeight > 0) {
            inReadingOrder(result, screenWidth, screenHeight)
        } else result
    }

    /**
     * @param spokenByRow amit egy FÖLÖTTES megnyomható sor MÁR bemondott.
     *        Ami ebben szerepel, azt a soron belül nem mondjuk el újra.
     */
    @Suppress("DEPRECATION")
    private fun walk(
        node: AccessibilityNodeInfo,
        out: MutableList<AccessibilityNodeInfo>,
        spokenByRow: String?,
        includeDocumentStructure: Boolean,
        screenWidth: Int,
        screenHeight: Int,
        includeUnlabelledControls: Boolean,
        extras: MutableList<AccessibilityNodeInfo>
    ) {
        if (out.size >= MAX_NODES) return
        if (!node.isVisibleToUser) return

        var covered = spokenByRow
        var added = false

        val structural = includeDocumentStructure && DocumentStructure.entries.any { it.matches(node) }
        val onScreen = mostlyOnScreen(node, screenWidth, screenHeight)
        // Külön kérhető a névtelen, de önállóan működő vezérlők elérése.
        // A rejtett háttérelemeket ettől még nem tesszük láthatóvá.
        val extraControl = includeUnlabelledControls && (node.isClickable || node.isLongClickable ||
            node.isFocusable || (android.os.Build.VERSION.SDK_INT >= 28 && node.isScreenReaderFocusable))
        val normallyIncluded = structural || (isMeaningful(node) && !isAlreadySpoken(node, covered))
        if (onScreen && normallyIncluded) {
            out.add(node)
            added = true
        } else if (onScreen && extraControl && !isAlreadySpoken(node, covered) && extras.size < MAX_EXTRA_CONTROLS) {
            extras.add(node)
            added = true
        }

        // Ha ez egy megnyomható SOR, és bekerült, akkor amit ő bemond, azt a
        // gyerekei már nem mondhatják el újra.
        if (added && node.isClickable) {
            labelOf(node)?.let { covered = it }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val before = out.size
            val extrasBefore = extras.size
            walk(child, out, covered, includeDocumentStructure, screenWidth, screenHeight, includeUnlabelledControls, extras)
            if (out.subList(before, out.size).none { it === child } &&
                extras.subList(extrasBefore, extras.size).none { it === child }) {
                try {
                    child.recycle()
                } catch (_: Exception) {
                }
            }
        }
    }

    /**
     * A következő nagy, nem interaktív lapfelületet szűrjük, nem a
     * részben látható lapfület vagy beviteli mezőt. Az Android láthatósági
     * jelzése továbbra is szükséges; a geometria csak kiegészítő szűrő.
     */
    private fun mostlyOnScreen(node: AccessibilityNodeInfo, screenWidth: Int, screenHeight: Int): Boolean {
        if (screenWidth <= 0 || screenHeight <= 0) return true
        val bounds = android.graphics.Rect()
        return try {
            node.getBoundsInScreen(bounds)
            ScreenVisibility.mostlyOnScreen(
                bounds.left, bounds.top, bounds.right, bounds.bottom,
                screenWidth, screenHeight,
                interactive = node.isEditable || node.isCheckable || node.isClickable ||
                    node.isLongClickable || node.isFocusable ||
                    (android.os.Build.VERSION.SDK_INT >= 28 && node.isScreenReaderFocusable)
            )
        } catch (_: Exception) {
            true
        }
    }

    /** Fentről lefelé, egy soron belül balról jobbra. A fa sorrendje gyakran ugrál. */
    private fun inReadingOrder(
        nodes: List<AccessibilityNodeInfo>,
        screenWidth: Int,
        screenHeight: Int
    ): List<AccessibilityNodeInfo> {
        if (nodes.size < 2) return nodes
        val bounds = android.graphics.Rect()
        return nodes.map { node ->
            val placed = try {
                node.getBoundsInScreen(bounds)
                ScreenVisibility.readingKey(
                    bounds.left, bounds.top, bounds.right, bounds.bottom,
                    screenWidth, screenHeight
                )
            } catch (_: Exception) {
                Int.MAX_VALUE to 0
            }
            node to placed
        }.sortedWith(compareBy({ it.second.first }, { it.second.second })).map { it.first }
    }

    /**
     * ELHANGZOTT-E MÁR EZ A SZÖVEG a fölöttes soron?
     *
     * A BAJ, AMIT ORVOSOL: a rendszerbeállításokban (és sok más alkalmazásban)
     * egy menüsor így néz ki: egy megnyomható doboz, aminek MAGÁNAK nincs
     * felirata, benne pedig egy szöveg. A doboz a gyerekei szövegéből kapja a
     * nevét — ezért mondja azt, hogy "Hotspot". Aztán a bejárás belelép a
     * dobozba, megtalálja ugyanazt a szöveget, és MÉGEGYSZER bemondja.
     * A felhasználó két söprést pazarol minden egyes menüpontra.
     *
     * MIÉRT NEM EGYSZERŰEN A GYEREKEKET HAGYJUK KI: mert egy soron belül lehet
     * ÖNÁLLÓ dolog is — egy kapcsoló a sor végén, egy külön megnyomható gomb.
     * Azokhoz oda kell tudni jutni. Ezért nem a helye alapján zárunk ki
     * valamit, hanem az alapján, hogy ELHANGZOTT-E MÁR.
     *
     * MIÉRT PONTOS EGYEZÉS, NEM RÉSZLET-KERESÉS: ha csak azt néznénk, hogy a
     * sor felirata TARTALMAZZA-e a gyerek szövegét, akkor a "Ki" feliratú
     * kapcsolót elnyelné egy "Wi-Fi kikapcsolva" nevű sor. Ezért a sor
     * feliratát felbontjuk ugyanazokra a részekre, amikből összeállt, és csak
     * a teljes egyezést tekintjük ismétlésnek.
     */
    private fun isAlreadySpoken(node: AccessibilityNodeInfo, spokenByRow: String?): Boolean {
        if (spokenByRow == null) return false

        // Az ÖNÁLLÓAN MŰKÖDŐ elemek soha nem esnek ki: ezekhez oda kell jutni,
        // akkor is, ha a feliratuk ugyanaz, mint a soré.
        if (node.isEditable || node.isCheckable || node.isClickable) return false

        val own = node.text?.toString()?.trim()?.takeIf { it.isNotBlank() }
            ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
            ?: return false

        if (spokenByRow.equals(own, ignoreCase = true)) return true
        return spokenByRow.split(", ").any { it.trim().equals(own, ignoreCase = true) }
    }

    /**
     * Érdemes-e megállni ezen az elemen?
     *
     * SZIGORÚ SZŰRÉS: korábban minden megnyomható elem bekerült, akkor is, ha
     * semmit nem lehetett mondani róla — ezért hallott a felhasználó rengeteg
     * "névtelen elem"-et, ami elrejtette a lényeget.
     *
     * Most csak akkor állunk meg, ha VAN MIT MONDANI (saját szöveg, leírás,
     * gyerekek szövege vagy értelmes azonosító), VAGY ha az elem beírható /
     * kapcsolható — azok ugyanis akkor is fontosak, ha névtelenek.
     */
    private fun isMeaningful(node: AccessibilityNodeInfo): Boolean {
        // A beviteli mezők és kapcsolók MINDIG fontosak.
        if (node.isEditable || node.isCheckable) return true

        val ownText = !node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank()
        if (ownText) return true

        // Nincs saját szövege: csak akkor érdekes, ha MEGNYOMHATÓ és van róla
        // mondanivalónk (a gyerekeiből vagy az azonosítójából).
        if (!node.isClickable) return false

        // Ha megnyomható, de a gyerekei közt van olyan, ami MAGA IS megnyomható
        // és van szövege, akkor inkább azon állunk meg — ne duplázzunk.
        if (hasLabelledClickableChild(node)) return false

        return labelOf(node) != null
    }

    /** Van-e olyan gyereke, ami maga is megnyomható ÉS van szövege? */
    private fun hasLabelledClickableChild(node: AccessibilityNodeInfo): Boolean {
        for (i in 0 until node.childCount) {
            val child = try { node.getChild(i) } catch (_: Exception) { null } ?: continue
            if (!child.isVisibleToUser) continue
            val childText = !child.text.isNullOrBlank() || !child.contentDescription.isNullOrBlank()
            if (child.isClickable && childText) return true
        }
        return false
    }

    /**
     * PÁRBESZÉD-FELISMERÉS: két gombos "igen vagy nem" ablak.
     *
     * MIÉRT FONTOS: egy "Törlöd?" vagy "Kilépsz mentés nélkül?" ablaknál a
     * felhasználónak oda kellene navigálnia a gombhoz, és vakon nem tudhatja,
     * melyik van jobbra. Ilyenkor egy rossz mozdulat visszafordíthatatlan.
     *
     * Ha felismerjük a párbeszédet, a SuperDL megszokott szabálya lép életbe:
     * JOBBRA = igen, megerősítés  |  BALRA = nem, mégse.
     *
     * @return a (megerősítő, elutasító) gombpár, vagy null ha nem párbeszéd
     */
    fun findConfirmButtons(
        nodes: List<AccessibilityNodeInfo>
    ): Pair<AccessibilityNodeInfo, AccessibilityNodeInfo>? {
        // Csak a megnyomható, feliratos elemeket nézzük.
        val buttons = nodes.filter { node ->
            node.isClickable && node.isEnabled && !labelOf(node).isNullOrBlank()
        }
        // Kettőnél több gombnál ez már nem egyszerű igen-nem kérdés.
        if (buttons.size !in 2..3) return null

        val positive = buttons.firstOrNull { isPositiveLabel(labelOf(it).orEmpty()) }
        val negative = buttons.firstOrNull { isNegativeLabel(labelOf(it).orEmpty()) }
        if (positive == null || negative == null) return null
        if (positive == negative) return null
        return positive to negative
    }

    private fun isPositiveLabel(label: String): Boolean {
        val l = label.trim().lowercase()
        return l in POSITIVE_WORDS || POSITIVE_WORDS.any { l.startsWith(it) }
    }

    private fun isNegativeLabel(label: String): Boolean {
        val l = label.trim().lowercase()
        return l in NEGATIVE_WORDS || NEGATIVE_WORDS.any { l.startsWith(it) }
    }

    /** Magyar ÉS angol szavak — sok alkalmazás nincs lefordítva. */
    private val POSITIVE_WORDS = setOf(
        "igen", "ok", "oké", "rendben", "elfogad", "engedélyez", "folytat",
        "megerősít", "mentés", "ment", "törlés", "küldés", "telepít", "letölt",
        "yes", "allow", "accept", "confirm", "continue", "save", "delete",
        "send", "install", "download", "agree", "grant"
    )

    private val NEGATIVE_WORDS = setOf(
        "nem", "mégse", "mégsem", "vissza", "elvet", "elutasít", "bezár",
        "kilép", "later", "no", "cancel", "deny", "reject", "dismiss",
        "close", "back", "not now"
    )

    /**
     * Az elem CÍMKÉJE — több forrásból, ebben a sorrendben.
     *
     * MIÉRT ÍGY: sok alkalmazásban (különösen a rendszerbeállításokban) az a
     * doboz, amit meg lehet nyomni, MAGA NÉVTELEN — a felirat a benne lévő
     * szövegen ül. Ha csak a saját szövegét néznénk, a felhasználó végig
     * "névtelen elem"-eket hallana, ami használhatatlan.
     *
     * Ezért sorban megnézzük: saját szöveg, leírás, súgó, buboréksúgó, majd a
     * GYEREKEK szövegét, végül az azonosítóból és a típusból következtetünk.
     */
    fun labelOf(node: AccessibilityNodeInfo): String? {
        node.text?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        node.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        // A FELIRATA EGY MÁSIK ELEMEN ÜL. Űrlapokon (bank, regisztráció,
        // bejelentkezés) az üres mező fölött álló szöveg a mező neve — „E-mail
        // cím", „Jelszó". Látó ember összeolvassa a kettőt; az alkalmazás ezt
        // meg is mondja nekünk, csak eddig nem kérdeztük meg.
        try {
            node.labeledBy?.let { lb ->
                (lb.text ?: lb.contentDescription)?.toString()?.trim()
                    ?.takeIf { it.isNotBlank() }?.let { return it }
            }
        } catch (_: Exception) {
        }
        node.hintText?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        // MIÉRT: a tooltipText csak Android 9-től létezik; régebbin
        // NoSuchMethodError (Error, nem Exception) dobódna és összeomlana.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            try {
                node.tooltipText?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
            } catch (_: Throwable) {
            }
        }

        // A gyerekek szövege: ez menti meg a "névtelen" sorokat és dobozokat.
        childText(node, depth = 0)?.let { return it }

        // Végső esetben az azonosítóból következtetünk (pl. "switch_widget").
        return labelFromId(node)
    }

    /** A gyerekek látható szövegének összefűzése (legfeljebb 3 szint mélyen). */
    private fun childText(node: AccessibilityNodeInfo, depth: Int): String? {
        if (depth > 3) return null
        val parts = mutableListOf<String>()
        for (i in 0 until node.childCount) {
            val child = try { node.getChild(i) } catch (_: Exception) { null } ?: continue
            if (!child.isVisibleToUser) continue
            val own = child.text?.toString()?.trim()?.takeIf { it.isNotBlank() }
                ?: child.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
            if (own != null) {
                parts.add(own)
            } else {
                childText(child, depth + 1)?.let { parts.add(it) }
            }
            // Kettőnél többet nem fűzünk össze: a hosszú felolvasás fárasztó.
            if (parts.size >= 2) break
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(", ")
    }

    /**
     * Következtetés az elem azonosítójából. A fejlesztők általában beszédes
     * neveket adnak ("switch_widget", "back_button"), ezek jobbak a semminél.
     */
    private fun labelFromId(node: AccessibilityNodeInfo): String? {
        val id = try {
            node.viewIdResourceName?.substringAfterLast('/')
        } catch (_: Exception) {
            null
        } ?: return null
        if (id.isBlank()) return null
        val words = id.replace('_', ' ').replace(Regex("([a-z])([A-Z])"), "$1 $2").lowercase()
        return when {
            words.contains("switch") || words.contains("toggle") -> "kapcsoló"
            words.contains("back") -> "vissza"
            words.contains("search") -> "keresés"
            words.contains("menu") -> "menü"
            words.contains("settings") -> "beállítások"
            words.contains("icon") || words.contains("image") -> null   // ikon: nem mondunk semmit
            words.contains("title") -> "cím"
            words.contains("summary") -> "leírás"
            words.contains("close") -> "bezárás"
            words.contains("delete") || words.contains("remove") -> "törlés"
            words.contains("add") -> "hozzáadás"
            words.contains("edit") -> "szerkesztés"
            words.contains("play") -> "lejátszás"
            words.contains("pause") -> "szünet"
            words.contains("next") -> "következő"
            words.contains("prev") -> "előző"
            words.contains("send") -> "küldés"
            words.contains("ok") || words.contains("confirm") -> "rendben"
            words.contains("cancel") -> "mégse"
            else -> null
        }
    }

    /**
     * Emberi nyelvű leírás: mit lát a felhasználó, milyen típusú, milyen
     * állapotban van.
     *
     * FONTOS: használat előtt FRISSÍTJÜK az elemet. Az alkalmazások menet közben
     * átrajzolják a képernyőt, és az elavult elemből hibás adat jönne (vagy
     * kivétel). A frissítés megmondja azt is, ha az elem már nem létezik.
     */
    fun describe(node: AccessibilityNodeInfo): String {
        if (!refresh(node)) return "ez az elem eltűnt"
        val parts = mutableListOf<String>()

        val label = labelOf(node)
        // Ha tényleg semmit nem tudunk mondani róla, legalább a TÍPUSÁT
        // mondjuk ki — az "ismeretlen gomb" is többet ér a "névtelen elem"-nél.
        parts += label ?: (typeOf(node) ?: "ismeretlen elem")

        // Típus — csak ha nem ez lett maga a címke.
        val kind = typeOf(node)
        val longText = (label?.length ?: 0) > 48 && kind == "megnyomható"
        if (kind != null && kind != label && !longText) parts += kind

        // Állapot.
        //
        // AZ ALKALMAZÁS SAJÁT ÁLLAPOT-SZAVA AZ ELSŐ. Android 11 óta egy elem
        // maga mondhatja meg, milyen állapotban van: „Kedvelve", „3 csillag",
        // „Lejátszás", „50 százalék". Ez pontosabb, mint a mi általános
        // „bekapcsolva / kikapcsolva" szavunk — ezért ha van, azt mondjuk.
        val state = stateOf(node)
        if (state != null) {
            if (state != label) parts += state
        } else if (node.isCheckable) {
            parts += if (node.isChecked) "bekapcsolva" else "kikapcsolva"
        }
        // LENYÍLÓ RÉSZ: tudni kell, hogy van-e mögötte még valami.
        expandStateOf(node)?.let { parts += it }
        if (isHeading(node)) parts += "címsor"
        if (!node.isEnabled) parts += "letiltva"
        if (node.isSelected) parts += "kiválasztva"
        // HIBAÜZENET a mezőn: „Érvénytelen e-mail cím". Látó ember pirosan
        // látja a mező alatt; nekünk ki kell mondani, különben nem derül
        // ki, miért nem megy tovább az űrlap.
        try {
            node.error?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { parts += "hiba: $it" }
        } catch (_: Exception) {
        }

        return parts.joinToString(", ")
    }

    /** Az elem saját állapot-szava (Android 11+), ha van. */
    private fun stateOf(node: AccessibilityNodeInfo): String? = try {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            node.stateDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
        } else null
    } catch (_: Exception) {
        null
    }

    /** Kibontható / összecsukható elem állapota — a felkínált műveletekből. */
    private fun expandStateOf(node: AccessibilityNodeInfo): String? = try {
        val ids = node.actionList.map { it.id }
        when {
            AccessibilityNodeInfo.ACTION_EXPAND in ids -> "összecsukva"
            AccessibilityNodeInfo.ACTION_COLLAPSE in ids -> "kibontva"
            else -> null
        }
    } catch (_: Exception) {
        null
    }

    private fun isHeading(node: AccessibilityNodeInfo): Boolean = try {
        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P && node.isHeading
    } catch (_: Exception) {
        false
    }

    /**
     * Az alkalmazás saját szerep-szava („Lap", „Hivatkozás", „Legördülő
     * lista"). A modern (Compose) alkalmazások és a Chrome így mondják meg,
     * mi az elem — a saját nyelvükön, tehát gyakran magyarul.
     */
    private fun roleOf(node: AccessibilityNodeInfo): String? = try {
        node.extras?.getCharSequence("AccessibilityNodeInfo.roleDescription")
            ?.toString()?.trim()?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    /** Az elem típusa emberi nyelven, vagy null, ha nem árulkodó. */
    private fun typeOf(node: AccessibilityNodeInfo): String? {
        val cls = node.className?.toString().orEmpty()
        // Ha az alkalmazás maga megmondja, mi az elem, az a legpontosabb.
        roleOf(node)?.let { return it }
        return when {
            // Jelszó: a tartalmát a rendszer pontokra cseréli, de tudni kell,
            // hogy MIÉRT nem halljuk, amit beírtunk.
            node.isPassword -> "jelszómező"
            node.isEditable -> "szövegmező"
            node.isCheckable -> "kapcsoló"
            // LAPFÜL (a TikTok Közlés / Alkotás / Live sávja is ilyen). A
            // „kiválasztva" szó mellé így értelmet kap: ez az aktív lap.
            cls.endsWith(".Tab") || cls.contains("TabView", true) ||
                cls.contains("TabWidget", true) -> "lapfül"
            cls.contains("Button", true) -> "gomb"
            cls.contains("CheckBox", true) -> "jelölőnégyzet"
            cls.contains("RadioButton", true) -> "választógomb"
            cls.contains("SeekBar", true) -> "csúszka"
            cls.contains("ImageView", true) && node.isClickable -> "kép gomb"
            node.isClickable -> "megnyomható"
            else -> null
        }
    }

    /**
     * Az elem adatainak frissítése a rendszerből.
     * @return hamis, ha az elem már nem létezik (a képernyő közben megváltozott)
     */
    fun refresh(node: AccessibilityNodeInfo): Boolean = try {
        node.refresh()
    } catch (_: Exception) {
        false
    }

    private fun hintOf(node: AccessibilityNodeInfo): String? =
        node.hintText?.toString()?.takeIf { it.isNotBlank() }

    /**
     * Elem aktiválása. Ha maga nem megnyomható, felfelé keresünk egy szülőt,
     * ami az — sok alkalmazásban ugyanis a szöveg egy megnyomható sor belsejében
     * van, és a szövegre kattintás nem működne.
     */
    fun activate(node: AccessibilityNodeInfo): Boolean {
        // Az elavult elemre küldött kattintás vagy nem hatna, vagy rossz helyre
        // menne — ezért előbb frissítünk.
        if (!refresh(node)) return false
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 6) {
            // CSAK A VALÓBAN MEGNYOMHATÓNAK JELÖLT ELEMET NYOMJUK MEG ÍGY.
            //
            // JAVÍTVA (Alph, 2026-09-25, TikTok Live lapfül): az 1.85.2-ben az
            // is ide került, ami csak „felkínálja" a megnyomást. A TikTok
            // ilyenkor igent mondott a kérésre — és nem csinált semmit. Az
            // olvasó sikert hitt, ezért a valódi koppintás el sem indult.
            // Az ilyen elemet most a valódi koppintás kezeli (lásd
            // offersClick és a szolgáltatás pressNode-ja).
            if (current.isClickable && current.isEnabled) {
                return try {
                    current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                } catch (_: Exception) {
                    false
                }
            }
            current = current.parent
            depth++
        }
        return false
    }

    /**
     * Az elem MAGA felkínálja-e a megnyomást, akkor is, ha nem jelöli magát
     * megnyomhatónak. Ez csak a VÉGSŐ tartalék: ha a valódi koppintás nem
     * küldhető el, legalább megpróbáljuk.
     */
    fun offersClick(node: AccessibilityNodeInfo): Boolean = try {
        node.isEnabled && node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
    } catch (_: Exception) {
        false
    }

    /**
     * HOSSZAN NYOMÁS megfelelője. Sok alkalmazásban itt rejtőznek a további
     * lehetőségek (törlés, megosztás, átnevezés).
     */
    fun longPress(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 6) {
            if (current.isLongClickable && current.isEnabled) {
                return try {
                    current.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
                } catch (_: Exception) {
                    false
                }
            }
            current = current.parent
            depth++
        }
        return false
    }

    // ── GÖRGETÉS ────────────────────────────────────────────────────────────

    /**
     * Megkeresi a legközelebbi GÖRGETHETŐ szülőt, és görget rajta.
     *
     * Enélkül a hosszú listák alja elérhetetlen lenne: az elemfa csak azt
     * tartalmazza, ami éppen látszik a képernyőn.
     *
     * @param forward igaz = lefelé/előre, hamis = felfelé/vissza
     * @return sikerült-e görgetni (hamis, ha nincs több)
     */
    fun scroll(from: AccessibilityNodeInfo?, forward: Boolean, preferTallContainer: Boolean = false): Boolean {
        val action = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        // Először az elem szülői közt keresünk görgethetőt.
        // A lista szélén a kis vízszintes sáv (zene, címkék) ne vigye el a
        // görgetést: az első MAGAS görgethető a videó lapozója.
        var current: AccessibilityNodeInfo? = from
        var depth = 0
        var fallback: AccessibilityNodeInfo? = null
        while (current != null && depth < 12) {
            if (current.isScrollable) {
                if (!preferTallContainer) return performScroll(current, action)
                if (fallback == null) fallback = current
                val bounds = android.graphics.Rect()
                val tall = try {
                    current.getBoundsInScreen(bounds)
                    bounds.height() >= 300
                } catch (_: Exception) {
                    false
                }
                if (tall) return performScroll(current, action)
            }
            current = current.parent
            depth++
        }
        return fallback?.let { performScroll(it, action) } ?: false
    }

    private fun performScroll(node: AccessibilityNodeInfo, action: Int): Boolean = try {
        node.performAction(action)
    } catch (_: Exception) {
        false
    }

    /** Görgethető elem keresése a teljes fában (ha az aktuális elemtől nem találunk). */
    fun findScrollable(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        if (root.isScrollable && root.isVisibleToUser) return root
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            val found = findScrollable(child)
            if (found != null) return found
        }
        return null
    }

    // ── SZÖVEGBEVITEL ───────────────────────────────────────────────────────

    /**
     * Szöveg beírása egy beviteli mezőbe. A meglévő tartalmat lecseréli.
     * Ezt használjuk a diktálás eredményének beírásához.
     */
    fun setText(node: AccessibilityNodeInfo, text: String): Boolean = try {
        val args = android.os.Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text
            )
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    } catch (_: Exception) {
        false
    }

    /** A mező tartalmának felolvasható leírása. */
    fun describeFieldContent(node: AccessibilityNodeInfo): String {
        val current = node.text?.toString()?.trim()
        return if (current.isNullOrBlank()) "A mező üres." else "Jelenlegi tartalom: $current"
    }

    /** A begyűjtött elemek elengedése (memória-felszabadítás). */
    fun recycleAll(nodes: List<AccessibilityNodeInfo>) {
        nodes.forEach {
            try {
                @Suppress("DEPRECATION")
                it.recycle()
            } catch (_: Exception) {
            }
        }
    }
}
