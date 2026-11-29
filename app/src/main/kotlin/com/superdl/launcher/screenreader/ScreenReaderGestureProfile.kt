package com.superdl.launcher.screenreader

internal enum class ScreenReaderGestureProfile(val label: String, val help: String?) {
    SUPER_DL("Super DL", null),
    TALKBACK(
        "TalkBack-stílusú gesztusok",
        "Jobbra a következő, balra az előző elem. Dupla koppintás a megnyitás. " +
            "Fel vagy le az aktív olvasási beállítás szerint. Háromujjas fel vagy le az olvasási beállítás váltása. " +
            "Le, majd balra: vissza. Fel, majd balra: kezdőképernyő. Balra, majd fel: alkalmazásváltó. " +
            "Super DL parancsok, a TalkBack saját mozdulatai mellett. " +
            "Jobbra majd fel: hangtérkép. Fel majd jobbra: a hangtérkép nyelve. " +
            "Három ujjal jobbra: műveletsor felvétele vagy leállítása. Három ujjal balra: színfelismerés. " +
            "Négy ujjal fel: hol vagyok. Négy ujjal le: a kép felolvasása. " +
            "Négy ujjal balra: az elem elnevezése. Négy ujjal jobbra: hívás elutasítása vagy letétele. " +
            "Négy ujjal hármas koppintás: a szöveg másolása. " +
            "Ugyanezek a parancsok a képernyőolvasó menüben is ott vannak."
    ),
    VOICE_OVER(
        "iPhone-stílusú gesztusok",
        "Jobbra a következő, balra az előző elem. Dupla koppintás a megnyitás. " +
            "Két ujj forgatása: rotor. Egy ujjal fel vagy le a rotor szerint lép. " +
            "Két ujjal fel: felolvasás az elejétől. Két ujjal le: felolvasás innen. " +
            "Három ujjal fel vagy le: lapozás. Két ujjal Z mozdulat: vissza. " +
            "Super DL parancsok, az iPhone-mozdulatok mellett. " +
            "Balra majd fel: műveletsor felvétele vagy leállítása. Balra majd le: színfelismerés. " +
            "Jobbra majd fel: hangtérkép. Fel majd jobbra: a hangtérkép nyelve. " +
            "Le majd balra: hívás elutasítása vagy letétele. " +
            "Négy ujjal le: a kép felolvasása. Négy ujjal jobbra: keresés hanggal. " +
            "Négy ujjal dupla koppintás: másolás. Négy ujjal hármas koppintás: beillesztés. " +
            "Ugyanezek a parancsok a gyorsbeállításokban is ott vannak. " +
            "Az alsó szél közeli sávból húzz felfelé. A második hangnál engedd el a kezdőképernyőhöz, " +
            "a harmadiknál az alkalmazásváltóhoz. Felülről lefelé a második hang a gyorsbeállítások, " +
            "a harmadik az értesítések."
    )
}
