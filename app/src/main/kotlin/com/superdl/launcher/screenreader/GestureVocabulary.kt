package com.superdl.launcher.screenreader

/**
 * A saját gesztusprofil szótára.
 *
 * A mozdulat és a parancs neve SZÖVEG, nem a telefon belső száma. A megosztott
 * fájl így olvasható marad, és egy másik telefonon is ugyanazt jelenti.
 *
 * A négyujjas egyszeri koppintás kimarad a kiosztható mozdulatok közül: ez szakítja
 * meg a hozzárendelést és zárja be a gyakorlást. Enélkül egy elrontott profilból
 * nem lehetne kilépni.
 */
object GestureVocabulary {

    const val FORMAT = 1
    const val RESERVED_GESTURE = "finger4_tap"
    const val EMPTY = "EMPTY"

    val gestures: Map<String, String> = linkedMapOf(
        "swipe_up" to "söprés felfelé",
        "swipe_down" to "söprés lefelé",
        "swipe_left" to "söprés balra",
        "swipe_right" to "söprés jobbra",
        "swipe_up_down" to "fel majd le",
        "swipe_down_up" to "le majd fel",
        "swipe_up_left" to "fel majd balra",
        "swipe_up_right" to "fel majd jobbra",
        "swipe_down_left" to "le majd balra",
        "swipe_down_right" to "le majd jobbra",
        "swipe_left_up" to "balra majd fel",
        "swipe_left_down" to "balra majd le",
        "swipe_left_right" to "balra majd jobbra",
        "swipe_right_left" to "jobbra majd balra",
        "swipe_right_up" to "jobbra majd fel",
        "swipe_right_down" to "jobbra majd le",
        "double_tap" to "dupla koppintás",
        "double_tap_hold" to "dupla koppintás és megtartás",
        "finger2_tap" to "kétujjas koppintás",
        "finger2_double_tap" to "két ujjal dupla koppintás",
        "finger2_triple_tap" to "két ujjal hármas koppintás",
        "finger2_double_tap_hold" to "kétujjas dupla koppintás és megtartás",
        "finger2_swipe_up" to "két ujjal felfelé",
        "finger2_swipe_down" to "két ujjal lefelé",
        "finger2_swipe_left" to "két ujjal balra",
        "finger2_swipe_right" to "két ujjal jobbra",
        "finger3_tap" to "háromujjas koppintás",
        "finger3_double_tap" to "három ujjal dupla koppintás",
        "finger3_triple_tap" to "három ujjal hármas koppintás",
        "finger3_double_tap_hold" to "háromujjas dupla koppintás és megtartás",
        "finger3_swipe_up" to "három ujjal felfelé",
        "finger3_swipe_down" to "három ujjal lefelé",
        "finger3_swipe_left" to "három ujjal balra",
        "finger3_swipe_right" to "három ujjal jobbra",
        "finger4_swipe_up" to "négy ujjal felfelé",
        "finger4_swipe_down" to "négy ujjal lefelé",
        "finger4_swipe_left" to "négy ujjal balra",
        "finger4_swipe_right" to "négy ujjal jobbra",
        "finger4_double_tap" to "négyujjas dupla koppintás",
        "finger4_triple_tap" to "négyujjas hármas koppintás",
        "finger4_double_tap_hold" to "négyujjas dupla koppintás és megtartás",
        "z" to "kétujjas Z mozdulat"
    )

    /** A sorrend a szerkesztő listájának a sorrendje: elöl van, ami a leggyakrabban cserére szorul. */
    val commands: Map<String, String> = linkedMapOf(
        "next" to "Következő elem",
        "previous" to "Előző elem",
        "forward" to "Tovább a beállítás szerint",
        "back_setting" to "Vissza a beállítás szerint",
        "activate" to "Megnyitás",
        "back" to "Vissza",
        "home" to "Kezdőképernyő",
        "recents" to "Alkalmazásváltó",
        "notifications" to "Értesítések",
        "long_press" to "Hosszú megnyomás",
        "read_from_start" to "Felolvasás az elejétől",
        "read_from_here" to "Felolvasás innen",
        "pause_or_repeat" to "Szünet vagy az utolsó bemondás",
        "media" to "Lejátszás vagy hívás",
        "scroll_forward" to "Görgetés előre",
        "scroll_back" to "Görgetés vissza",
        "scroll_left" to "Görgetés balra",
        "scroll_right" to "Görgetés jobbra",
        "first_item" to "Ugrás az első elemre",
        "last_item" to "Ugrás az utolsó elemre",
        "reading_finer" to "Részletesebb olvasás",
        "reading_coarser" to "Durvább olvasás",
        "where_am_i" to "Hol vagyok",
        "screen_map" to "Hangtérkép",
        "screen_map_style" to "Hangtérkép nyelve",
        "colors" to "Színfelismerés",
        "route" to "Műveletsor felvétele",
        "label" to "Elem elnevezése",
        "copy" to "Szöveg másolása",
        "app_gestures" to "Gesztusséma ehhez az alkalmazáshoz",
        "reader_menu" to "Képernyőolvasó menü",
        "screen_text" to "Képernyő szöveges áttekintése",
        "copy_screen" to "Látható képernyőszöveg másolása",
        "detailed_nodes" to "Névtelen vezérlők ki és be",
        "cut" to "Kivágás",
        "paste" to "Beillesztés",
        "reject_call" to "Hívás elutasítása vagy letétele",
        "read_image" to "Kép felolvasása",
        "search_voice" to "Keresés hanggal",
        "search_screen" to "Keresés a képernyőn",
        "help" to "Gesztussúgó",
        "enter_group" to "Csoportba belépés",
        "leave_group" to "Csoport elhagyása",
        "selection" to "Kijelölés ki és be"
    )

    fun gestureLabel(key: String): String = gestures[key] ?: "ismeretlen mozdulat"

    fun commandLabel(key: String): String = commands[key] ?: "ismeretlen parancs"

    fun baseLabel(base: String): String = when (base) {
        EMPTY -> "Üres"
        "TALKBACK" -> "TalkBack"
        "VOICE_OVER" -> "iPhone"
        else -> "Super DL"
    }

    /** A szerkesztőben választható mozdulatok. A négyujjas koppintás kimarad: az a kilépés. */
    fun choosableGestures(): List<String> = gestures.keys.filter { it != RESERVED_GESTURE }
}
