# Hangadó kismester

2026. december 31. A Hangadó kismester az 1.95.0 verzióban a Játékok menüből indul.

## Használat

Induláskor a Szilveszter téma van kijelölve. Fel és le lehet lépkedni a Szilveszter, Tűzijáték és Koccintás között. Jobbra indul a játék. Az első próbát kis hangerővel érdemes kezdeni. Elég egy könnyű fordítás vagy rázás. A médiahangot a hangerőgombok szabályozzák.

Játék közben jobbra egy következő hangot lehet kérni mozdítás nélkül is. Balra vagy a Vissza gombbal az összes hang leáll. Újabb visszalépés bezárja a Hangadót. A témaváltás és az alkalmazásváltás is leállítja a játékot.

## Készülékes próba

1. Asztalon nyugalomban maradjon csendes. Mindhárom tengely mentén próbálj rövid mozdulatokat mindkét irányba, majd külön fordításokat.
2. Próbáld ki a gyors sorozatot. Legfeljebb öt hang szól egyszerre. Azonos minta nem követheti önmagát a keverési körök határán sem.
3. Ellenőrizd a szóbeli visszajelzést és a Kézi hang gombot képernyőolvasóval is. A telefon lezárásakor és a kezdőképernyőre visszatérve minden hang álljon le.
4. Visszatérés után újra indítani kell a témát. Próbáld ki a két eltérő témát is, hogy az előző hangjai ne maradjanak bent.

## Letölthető témák

A mobil-katalogus.json fájlban a modul típusa hangado, kategóriája jatekok, minimális alkalmazásverziója 1.95.0. Az azonosító hangado- előtaggal kezdődik. A csomag UTF-8 JSON, mezői id, tipus, nev, verzio és hangok. A hangok listájába 2–24 rövid, Base64 formájú Ogg Vorbis minta kerül. Használj 32 kHz-es monó hangot, legfeljebb 5 másodperces mintákkal. A forrasok mezőben add meg a felvételek eredetét. A Katalógus menti az adatokat, a Hangadó megnyitáskor olvassa be a telepített témákat. A Hangadó képernyőjét újra meg kell nyitni, ha közben megváltozott a választék.

## A hangok eredete

Az Őrjárat forrása a SuperDownloader/modules_src/jatekok/jatekok_mod/orjarat_hang mappa és a hozzá tartozó forrasok.txt. A hangok helye az Androidban az app/src/main/assets/hangado.

- durr1 – Kinoton, Big Firecracker, CC0, https://freesound.org/people/Kinoton/sounds/414515/
- durr2 – keng-wai-chane-chick-te, EXPLODE_FIRECRACKER.wav, CC0, https://freesound.org/people/keng-wai-chane-chick-te/sounds/462363/
- durr3 – Kőrösmezey Dávid által átadott lufidurranás.
- raketa és robbanas – Rudmer_Rotteveel, Whistle and Explosion Single_Firework, CC0, https://freesound.org/people/Rudmer_Rotteveel/sounds/336008/. A tuzijatek fájl a két vágást kapcsolja össze, így a sivítást akkor is követi robbanás, ha a telefon közben nyugalomba kerül.
- uj és buek – az Őrjárat unnep és mh_g_boldog jeleneteiből vágott újévi kiáltások.
- trombita és pezsgo – a Hangadóhoz készült Sound-felvételek. A pezsgőhöz külön szűrt szisszenés került.
