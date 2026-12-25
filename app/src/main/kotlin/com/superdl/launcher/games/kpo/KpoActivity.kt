package com.superdl.launcher.games.kpo

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.superdl.launcher.chat.NetRoom
import com.superdl.launcher.chat.RoomMessage
import com.superdl.launcher.gestures.SwipeGestureListener
import com.superdl.launcher.tts.TtsManager
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.random.Random

/**
 * Kő-papír-olló / Répa-nyuszi-pisztoly a telefonon – a SuperDL saját gesztus-
 * felületén (mint a Csevejcenter): fel-le söprés a lehetőségek között (mindet
 * felolvassa), jobbra kiválasztás, balra vissza, dupla koppintás: ismétlés.
 *
 * Gép ellen (szerencsés vagy ravasz gép, 1/3/5/7 kör) és ONLINE egy barát ellen
 * – a `kpo:` Ably-szobában, ugyanott, ahol a PC-s SuperDL játszik, így telefon
 * és számítógép is játszhat egymással. A játék magja: KpoGame.kt.
 */
class KpoActivity : AppCompatActivity() {

    private lateinit var tts: TtsManager
    private lateinit var kijelzo: TextView
    private lateinit var sounds: KpoSounds
    private lateinit var data: KpoData
    private val main = Handler(Looper.getMainLooper())

    private data class Opcio(val cimke: String, val muvelet: () -> Unit)
    private var opciok: List<Opcio> = emptyList()
    private var idx = 0
    private enum class Kepernyo { MENU, GEP, LOBBI, SZOBA }
    private var kepernyo = Kepernyo.MENU

    // beállítások
    private var valtKulcs = "kpo"
    private var korDb = 5
    private var stilus = "ravasz"
    private var nev = ""

    // gép elleni játék
    private var meccs = Match(5)
    private var gep: Machine = CleverMachine()
    private var gepNev = "Robi"
    private var foglalt = false

    // online
    private var room: NetRoom? = null
    private var online: KpoOnline? = null
    private var kod = ""
    private var sender: ExecutorService? = null

    private enum class Diktalas { NEV, KOD, UZENET }
    private var pendingDiktalas: Diktalas? = null
    private val speechLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { onSpeech(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Kő, papír, olló"
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        tts = TtsManager(this)
        sounds = KpoSounds(this)
        data = KpoData(assets.open("kpo_szovegek.json").bufferedReader(Charsets.UTF_8).use { it.readText() })
        loadPrefs()
        gepNev = listOf("Robi", "Csipszi", "Gépi Géza", "Bitbors").random()

        kijelzo = TextView(this).apply {
            textSize = 26f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            val p = (24 * resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
        }
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            isFocusable = true
            addView(kijelzo, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT))
        }
        val gl = SwipeGestureListener(this,
            onSwipeUp = { lep(-1) },
            onSwipeDown = { lep(+1) },
            onSwipeRight = { opciok.getOrNull(idx)?.muvelet?.invoke() },
            onSwipeLeft = { vissza() },
            onDoubleTap = { mondOpcio() })
        root.setOnTouchListener { _, e -> gl.detector.onTouchEvent(e); true }
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = vissza()
        })

        sounds.later(150, "kpo_belepett")
        showMenu("Kő, papír, olló – és répa, nyuszi, pisztoly! Söpörj fel-le a "
                + "lehetőségek között, jobbra a kiválasztáshoz, balra vissza. ")
    }

    // ================================================================ navigáció
    private fun lep(d: Int) {
        if (opciok.isEmpty()) return
        idx = Math.floorMod(idx + d, opciok.size)
        mondOpcio()
    }

    private fun mondOpcio() {
        val o = opciok.getOrNull(idx) ?: return
        kijelzo.text = o.cimke
        mond(o.cimke)
    }

    private fun ujOpciok(lista: List<Opcio>, megtart: Boolean = true) {
        opciok = lista
        if (!megtart || idx >= opciok.size) idx = 0
        kijelzo.text = opciok.getOrNull(idx)?.cimke ?: ""
    }

    private fun vissza() {
        when (kepernyo) {
            Kepernyo.MENU -> { mond("Kő, papír, olló bezárva."); finish() }
            Kepernyo.GEP, Kepernyo.LOBBI -> showMenu("")
            Kepernyo.SZOBA -> leaveRoom()
        }
    }

    private val valt: Variant get() = data.variant(valtKulcs)
    private fun stilusRovid() = if (stilus == "ravasz") "ravasz gép" else "szerencsés gép"

    // ================================================================ főmenü
    private fun showMenu(elotte: String) {
        kepernyo = Kepernyo.MENU
        epitMenu(megtart = false)
        mond(elotte + (opciok.firstOrNull()?.cimke ?: ""))
    }

    private fun epitMenu(megtart: Boolean = true) {
        ujOpciok(listOf(
            Opcio("Játék a gép ellen: ${valt.name}, ${KpoRules.matchText(korDb)}, ${stilusRovid()}. Jobbra: indulás.") { startGep() },
            Opcio("Online játék egy barátod ellen – telefonról vagy számítógépről. Jobbra: belépés.") { showLobby() },
            Opcio("Változat: ${valt.name}. Jobbra: váltás.") { valtValt(); epitMenu(); mondOpcio() },
            Opcio("Meccs hossza: ${KpoRules.matchText(korDb)}. Jobbra: váltás.") { korValt(); epitMenu(); mondOpcio() },
            Opcio("Gép: ${data.styleText(stilus)} Jobbra: váltás.") {
                stilus = if (stilus == "ravasz") "szerencse" else "ravasz"; savePrefs(); epitMenu(); mondOpcio()
            },
            Opcio("Szabályok. Jobbra: felolvasás.") {
                mond(data.variant("kpo").rule + " A másik változat: " + data.variant("rnp").rule +
                    " Meccsben az nyer, aki előbb szerzi meg a körök többségét; a döntetlen nem számít.")
            },
            Opcio("Kilépés. Jobbra vagy balra: kilépés.") { mond("Kő, papír, olló bezárva."); finish() }
        ), megtart)
    }

    private fun valtValt() { valtKulcs = if (valtKulcs == "kpo") "rnp" else "kpo"; savePrefs() }
    private fun korValt() {
        val l = listOf(1, 3, 5, 7)
        korDb = l[(l.indexOf(korDb).coerceAtLeast(0) + 1) % l.size]; savePrefs()
    }

    // ================================================================ gép ellen
    private fun startGep() {
        kepernyo = Kepernyo.GEP
        meccs = Match(korDb)
        gep = machine(stilus)
        epitGep()
        idx = 0
        sounds.play("kpo_belepett")
        mond("Új meccs: ${valt.name}, ${KpoRules.matchText(korDb)}, ellenfeled $gepNev, a ${stilusRovid()}. " +
            "Söpörj fel-le a választás előtt, jobbra a kiválasztás. " + (opciok.firstOrNull()?.cimke ?: ""))
    }

    private fun epitGep() {
        val l = valt.items.mapIndexed { i, el ->
            Opcio("${valt.nameOf(el).replaceFirstChar { it.uppercase() }}. Jobbra: ezt választom.") { gepValaszt(i) }
        }
        ujOpciok(l + listOf(
            Opcio("${meccs.score(gepNev)} Jobbra: felolvasás.") { mond(meccs.score(gepNev)) },
            Opcio("Új meccs. Jobbra: újrakezdés.") { startGep() },
            Opcio("Vissza a menübe. Jobbra vagy balra.") { showMenu("") }
        ))
    }

    private fun gepValaszt(i: Int) {
        if (foglalt) return
        if (meccs.over) meccs = Match(korDb)
        foglalt = true
        sounds.play("kpo_valasztas")
        sounds.later(120, "kpo_visszaszamlalas")
        main.postDelayed({ gepKiertekel(i) }, 1250)
    }

    private fun gepKiertekel(i: Int) {
        if (isFinishing) return
        val v = valt
        val gi = gep.choose()
        gep.observe(i)
        val te = v.items[i]; val ok = v.items[gi]
        val r = KpoRules.round(v, te, ok)
        meccs.record(r.result)
        sounds.play(r.sound)
        val sb = StringBuilder("Te: ${v.nameOf(te)}. $gepNev: ${v.nameOf(ok)}. ${r.text} ")
        when {
            r.result > 0 -> sb.append("Ezt a kört te nyerted! ")
            r.result < 0 -> sb.append("Ezt a kört $gepNev nyerte. ")
        }
        if (Random.nextDouble() < 0.6) {
            val k = if (r.result > 0) "nyersz" else if (r.result < 0) "vesztesz" else "dontetlen"
            sb.append(data.taunt(k, Random.Default, "gep" to gepNev)).append(' ')
        }
        if (meccs.over) {
            sb.append(data.taunt(if (meccs.won) "meccs_nyersz" else "meccs_vesztesz", Random.Default, "gep" to gepNev))
            sb.append(' ').append(meccs.score(gepNev)).append(" Új meccshez válassz újra.")
            sounds.later(1100, if (meccs.won) "kpo_meccs_nyer" else "kpo_meccs_veszit")
        } else {
            if (meccs.rounds > 1) sb.append(meccs.score(gepNev))
            if (r.result != 0) sounds.later(1100, if (r.result > 0) "kpo_kor_nyer" else "kpo_kor_veszit")
        }
        epitGep()
        mond(sb.toString().trim())
        foglalt = false
    }

    // ================================================================ online – lobbi
    private fun showLobby() {
        kepernyo = Kepernyo.LOBBI
        epitLobbi(megtart = false)
        if (NetRoom.ablyKey(this).isBlank()) {
            mond("Az online játék ebben a változatban nem elérhető. A gép elleni játék viszont mindig megy!")
            return
        }
        mond("Online játék. A szoba nyitója választja a változatot és a meccs hosszát. " +
            (opciok.firstOrNull()?.cimke ?: ""))
    }

    private fun epitLobbi(megtart: Boolean = true) {
        val n = nev.ifBlank { "nincs megadva" }
        ujOpciok(listOf(
            Opcio("Új szoba nyitása – én szervezem. Jobbra: szoba nyitása.") { ujSzoba() },
            Opcio("Csatlakozás kóddal. Jobbra: mondd be a kódot, betűnként.") { diktal(Diktalas.KOD) },
            Opcio("A neved: $n. Jobbra: név bemondása.") { diktal(Diktalas.NEV) },
            Opcio("Változat: ${valt.name}. Jobbra: váltás.") { valtValt(); epitLobbi(); mondOpcio() },
            Opcio("Meccs hossza: ${KpoRules.matchText(korDb)}. Jobbra: váltás.") { korValt(); epitLobbi(); mondOpcio() },
            Opcio("Vissza a menübe. Jobbra vagy balra.") { showMenu("") }
        ), megtart)
    }

    private fun ujSzoba() {
        if (nev.isBlank()) { diktal(Diktalas.NEV); return }
        openRoom(NetRoom.roomCode(), host = true)
    }

    private fun openRoom(k: String, host: Boolean) {
        val r = NetRoom(this, k, nev.ifBlank { "Vendég" }, prefix = "kpo")
        if (!r.available()) { mond("Nincs online kulcs vagy kód – nem tudok szobát nyitni."); return }
        val ex = Executors.newSingleThreadExecutor()
        sender = ex
        // EGY háttérszál küld, sorrendben: a lenyomat mindig a felfedés előtt érjen oda.
        val o = KpoOnline(data, r.nev, host, { t, d ->
            ex.execute { if (!r.send(t, d)) main.post { mond("Nem sikerült üzenetet küldeni – van internet?") } }
        }, variantKey = valtKulcs, rounds = korDb)
        room = r; online = o; kod = r.let { k.trim().uppercase() }
        kepernyo = Kepernyo.SZOBA
        r.listen(700) { m -> onRoom(m) }
        epitSzoba(megtart = false)
        if (host) {
            sounds.play("kpo_belepett")
            mond("Szoba nyitva! A kód: ${betuzve(kod)}. Mondd be vagy küldd el a társadnak – a vágólapra is " +
                "kimásolhatod. Ha belépett, indíthatod a meccset.")
        } else {
            o.announce()
            mond("Csatlakoztál a ${betuzve(kod)} szobához. Várd, hogy a szervező elindítsa a meccset.")
        }
    }

    // ================================================================ online – szoba
    private fun epitSzoba(megtart: Boolean = true) {
        val o = online ?: return
        val l = mutableListOf<Opcio>()
        if (o.phase == "jatek") {
            o.variant.items.forEachIndexed { i, el ->
                l += Opcio("${o.variant.nameOf(el).replaceFirstChar { it.uppercase() }}. Jobbra: ezt választom.") { onlineValaszt(i) }
            }
            l += Opcio("${o.match.score(o.otherName)} Jobbra: felolvasás.") { mond(o.match.score(o.otherName)) }
        } else if (o.phase == "vege") {
            l += Opcio("Visszavágó. Jobbra: indítás vagy kérés.") { visszavago() }
            l += Opcio("${o.match.score(o.otherName)} Jobbra: felolvasás.") { mond(o.match.score(o.otherName)) }
        } else if (o.host && o.otherPid.isNotEmpty()) {
            l += Opcio("${o.otherName} itt van! Meccs indítása: ${valt.name}, ${KpoRules.matchText(korDb)}. Jobbra: indulás.") {
                o.start(valtKulcs, korDb); onStarted()
            }
        } else {
            l += Opcio(if (o.host) "Várakozás a társadra. Jobbra: a kód újra." else "Várakozás, hogy a szervező indítson. Jobbra: a kód újra.") {
                mond("A kód: ${betuzve(kod)}.")
            }
        }
        l += Opcio("Szobakód: ${betuzve(kod)}. Jobbra: vágólapra másolás.") { copyCode() }
        l += Opcio("Üzenet a társadnak. Jobbra: mondd be.") { diktal(Diktalas.UZENET) }
        l += Opcio("Kilépés a szobából. Jobbra vagy balra.") { leaveRoom() }
        ujOpciok(l, megtart)
    }

    private fun onlineValaszt(i: Int) {
        val o = online ?: return
        if (o.phase != "jatek") return
        if (o.chosen()) { mond("Ebben a körben már választottál. Várjuk ${o.otherName} választását."); return }
        val el = o.variant.items[i]
        sounds.play("kpo_valasztas")
        val evs = o.choose(el)
        if (evs.none { it is KpoEvent.RoundDone }) mond("Választottál: ${o.variant.nameOf(el)}. Várjuk ${o.otherName} választását.")
        evs.forEach { esemeny(it) }
    }

    private fun visszavago() {
        val o = online ?: return
        if (o.host) { o.start(); onStarted() }
        else { o.rematch(); mond("Visszavágót kértél – a szervező telefonja vagy gépe azonnal indítja.") }
    }

    private fun onStarted() {
        val o = online ?: return
        valtKulcs = o.variant.key; korDb = o.rounds
        idx = 0
        epitSzoba(megtart = false)
        sounds.play("kpo_belepett")
        mond("Indul a meccs ${o.otherName} ellen: ${o.variant.name}, ${KpoRules.matchText(o.rounds)}. " +
            "${o.variant.rule} " + (opciok.firstOrNull()?.cimke ?: ""))
    }

    private fun onRoom(m: RoomMessage) {
        val o = online ?: return
        o.receive(m.type, m.ki, m.adat).forEach { esemeny(it) }
    }

    private fun esemeny(ev: KpoEvent) {
        val o = online ?: return
        when (ev) {
            is KpoEvent.Joined -> {
                sounds.play("kpo_belepett"); idx = 0; epitSzoba(megtart = false)
                mond("${ev.name} belépett a szobába! " + (opciok.firstOrNull()?.cimke ?: ""))
            }
            is KpoEvent.Started -> onStarted()
            is KpoEvent.Full -> { mond("Ez a szoba már foglalt – ketten játszanak benne. Kérj új kódot."); closeRoom(); showLobby() }
            is KpoEvent.OtherReady -> {
                sounds.play("kpo_ellenfel_kesz")
                if (!o.chosen()) mond("${ev.name} már választott. Most te jössz!")
            }
            is KpoEvent.RoundDone -> {
                sounds.play(ev.sound)
                val k = if (ev.result > 0) "online_nyersz" else if (ev.result < 0) "online_vesztesz" else "online_dontetlen"
                val sb = StringBuilder("Te: ${o.variant.nameOf(ev.me)}. ${o.otherName}: ${o.variant.nameOf(ev.other)}. ${ev.text} ")
                sb.append(data.taunt(k, Random.Default, "ellenfel" to o.otherName)).append(' ')
                if (o.match.rounds > 1) sb.append(o.match.score(o.otherName))
                if (ev.result != 0 && !o.match.over) sounds.later(1100, if (ev.result > 0) "kpo_kor_nyer" else "kpo_kor_veszit")
                epitSzoba()
                mond(sb.toString().trim())
            }
            is KpoEvent.MatchOver -> {
                sounds.later(1100, if (ev.won) "kpo_meccs_nyer" else "kpo_meccs_veszit")
                idx = 0; epitSzoba(megtart = false)
                main.postDelayed({
                    mond(data.taunt(if (ev.won) "online_meccs_nyersz" else "online_meccs_vesztesz", Random.Default,
                        "ellenfel" to o.otherName) + " Jobbra: visszavágó.")
                }, 2500)
            }
            is KpoEvent.Cheat -> mond("Hiba a körben: ${ev.name} választása nem egyezett a lenyomatával. A kört újrajátsszuk – válassz újra!")
            is KpoEvent.Left -> { idx = 0; epitSzoba(megtart = false); mond("${ev.name} kilépett a szobából.") }
            is KpoEvent.RematchAsked -> mond("${ev.name} visszavágót kért – indul!")
            is KpoEvent.Chat -> mond("${ev.name} üzeni: ${ev.text}")
        }
    }

    private fun copyCode() {
        if (kod.isBlank()) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Szobakód", kod))
        mond("A szobakód a vágólapon: ${betuzve(kod)}")
    }

    private fun leaveRoom() {
        online?.leave()
        main.postDelayed({ closeRoom() }, 1200)
        mond("Kiléptél a szobából.")
        showLobby()
    }

    private fun closeRoom() {
        try { room?.stop() } catch (_: Exception) { }
        val ex = sender
        sender = null
        try { ex?.shutdown() } catch (_: Exception) { }
        room = null; online = null; kod = ""
    }

    // ================================================================ diktálás
    private fun diktal(mit: Diktalas) {
        pendingDiktalas = mit
        val prompt = when (mit) {
            Diktalas.NEV -> "Mondd be a neved"
            Diktalas.KOD -> "Mondd be a szoba kódját, betűnként"
            Diktalas.UZENET -> "Mondd be az üzenetet"
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hu-HU")
            putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
        }
        try { speechLauncher.launch(intent) } catch (_: Exception) { mond("A diktálás nem elérhető ezen a telefonon.") }
    }

    private fun onSpeech(r: ActivityResult) {
        val mit = pendingDiktalas
        pendingDiktalas = null
        val text = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
        if (text.isBlank()) { mond("Nem értettem. Próbáld újra."); return }
        when (mit) {
            Diktalas.NEV -> {
                nev = text.take(30); savePrefs()
                if (kepernyo == Kepernyo.LOBBI) epitLobbi()
                mond("A neved mostantól: $nev.")
            }
            Diktalas.KOD -> {
                val k = text.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }
                if (k.isBlank()) { mond("Nem értettem a kódot. Próbáld újra."); return }
                if (nev.isBlank()) nev = "Vendég"
                openRoom(k, host = false)
            }
            Diktalas.UZENET -> { online?.chat(text); mond("Elküldve: $text") }
            null -> { }
        }
    }

    // ================================================================ segédek
    private fun mond(text: String) { try { tts.speak(text) } catch (_: Exception) { } }
    private fun betuzve(k: String) = k.toCharArray().joinToString(" ")

    private fun loadPrefs() {
        val p = getSharedPreferences("kpo", Context.MODE_PRIVATE)
        valtKulcs = p.getString("valtozat", "kpo") ?: "kpo"
        korDb = p.getInt("kor_db", 5)
        stilus = p.getString("stilus", "ravasz") ?: "ravasz"
        nev = p.getString("nev", null)
            ?: getSharedPreferences("csevej", Context.MODE_PRIVATE).getString("nev", "") ?: ""
    }

    private fun savePrefs() {
        getSharedPreferences("kpo", Context.MODE_PRIVATE).edit()
            .putString("valtozat", valtKulcs).putInt("kor_db", korDb)
            .putString("stilus", stilus).putString("nev", nev).apply()
    }

    override fun onDestroy() {
        try { online?.leave() } catch (_: Exception) { }
        val r = room
        val ex = sender
        // a „kilép" üzenetnek legyen ideje kimenni
        Thread { try { Thread.sleep(1500); r?.stop(); ex?.shutdown() } catch (_: Exception) { } }.apply { isDaemon = true }.start()
        main.removeCallbacksAndMessages(null)
        try { tts.stop(); tts.shutdown() } catch (_: Exception) { }
        sounds.release()
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) {
            context.startActivity(Intent(context, KpoActivity::class.java))
        }
    }
}
