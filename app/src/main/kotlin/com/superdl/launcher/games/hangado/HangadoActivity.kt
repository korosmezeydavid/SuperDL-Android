package com.superdl.launcher.games.hangado

import android.graphics.Color
import android.hardware.*
import android.media.*
import android.os.Bundle
import android.view.*
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.superdl.launcher.gestures.SwipeGestureListener
import com.superdl.launcher.tts.TtsManager
import kotlin.random.Random

class HangadoActivity : AppCompatActivity(), SensorEventListener {
    private lateinit var tts: TtsManager
    private lateinit var sensors: SensorManager
    private lateinit var pool: SoundPool
    private lateinit var cim: TextView
    private lateinit var info: TextView
    private lateinit var start: Button
    private lateinit var swipe: SwipeGestureListener
    private val mintak = mutableMapOf<String,Int>()
    private val betoltve = mutableSetOf<Int>()
    private val streamek = IntArray(5)
    private var slot = 0
    private val temak = Tema.values()
    private var index = 0
    private var sor: HangSor? = null
    private var mozgas = Lendulet()
    private var attolt = false
    private var elol = false
    private var kesz = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        title = "Hangadó kismester"
        volumeControlStream = AudioManager.STREAM_MUSIC
        tts = TtsManager(this)
        sensors = getSystemService(SENSOR_SERVICE) as SensorManager
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(12,17,40))
            setPadding(36,36,36,36)
        }
        fun felirat(szoveg: String, meret: Float, szin: String) = TextView(this).apply {
            text = szoveg
            textSize = meret
            setTextColor(Color.parseColor(szin))
            gravity = Gravity.CENTER
            setPadding(0,20,0,20)
            panel.addView(this)
        }
        fun gomb(nev: String, muvelet: () -> Unit) = Button(this).apply {
            text = nev
            isAllCaps = false
            textSize = 21f
            minHeight = (64 * resources.displayMetrics.density).toInt()
            setTextColor(Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(46,56,96))
            setOnClickListener { muvelet() }
            panel.addView(this, -1, -2)
        }
        felirat("HANGADÓ KISMESTER",17f,"#89E9DF")
        cim = felirat("",32f,"#FFD467")
        info = felirat("",19f,"#FFFFFF")
        gomb("Előző téma") { valaszt(-1) }
        start = gomb("Indítás") { indit() }
        start.backgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(0,105,92))
        gomb("Következő téma") { valaszt(1) }
        gomb("Vissza") { vissza() }
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(panel) })
        swipe = SwipeGestureListener(this,
            onSwipeUp = { gesztus { valaszt(-1) } },
            onSwipeDown = { gesztus { valaszt(1) } },
            onSwipeRight = { gesztus { indit() } },
            onSwipeLeft = { gesztus { vissza() } })
        onBackPressedDispatcher.addCallback(this, object: OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = vissza()
        })
        menu()
        pool = SoundPool.Builder().setMaxStreams(streamek.size)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
        pool.setOnLoadCompleteListener { _, id, status ->
            if (isDestroyed) return@setOnLoadCompleteListener
            if (status == 0) betoltve.add(id)
            if (betoltve.size == Tema.SZILVESZTER.hangok.size) {
                kesz = true
                menu()
            } else if (status != 0) hiba()
        }
        for (nev in Tema.SZILVESZTER.hangok) {
            val id = runCatching { assets.openFd("hangado/$nev.ogg").use { pool.load(it,1) } }.getOrDefault(0)
            if (id == 0) { hiba(); break }
            mintak[nev] = id
        }
    }

    private fun hiba() {
        info.text = "Nem sikerült betölteni a hangokat."
        tts.speak(info.text.toString())
    }

    private fun gesztus(action: () -> Unit) {
        attolt = true
        action()
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) attolt = false
        swipe.detector.onTouchEvent(e)
        if (!attolt) return super.dispatchTouchEvent(e)
        val cancel = MotionEvent.obtain(e)
        cancel.action = MotionEvent.ACTION_CANCEL
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
        return true
    }

    private fun menu() {
        cim.text = temak[index].cim
        info.text = if (kesz) "Fel és le témát vált. Jobbra indul a buli. Kezdd kis hangerővel!" else "Hangok betöltése…"
        start.text = "Indítás"
        start.isEnabled = kesz
    }

    private fun valaszt(delta: Int) {
        leallit()
        index = (index + delta + temak.size) % temak.size
        menu()
        tts.speak(temak[index].cim)
    }

    private fun indit() {
        if (!kesz || !elol) return
        if (sor != null) { lejatszik(1f,0f); return }
        sor = HangSor(temak[index])
        mozgas = Lendulet()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        var van = false
        for (tipus in listOf(Sensor.TYPE_GYROSCOPE,Sensor.TYPE_ACCELEROMETER)) {
            sensors.getDefaultSensor(tipus)?.let {
                if (sensors.registerListener(this,it,SensorManager.SENSOR_DELAY_GAME)) van = true
            }
        }
        start.text = "Kézi hang"
        info.text = if (van) "Rázd vagy fordítsd! Jobbra kézi hang, balra leállítás."
                    else "Jobbra kézi hang, balra leállítás."
        tts.speak(info.text.toString())
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (sor == null) return
        val ero = mozgas.mer(e.timestamp / 1000000, e.sensor.type == Sensor.TYPE_GYROSCOPE, e.values)
        if (ero > 0) lejatszik(ero,(e.values[0]/8f).coerceIn(-0.55f,0.55f))
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun lejatszik(ero: Float, pan: Float) {
        val nev = sor?.kovetkezo() ?: return
        val gain = (0.32f + ero * 0.06f).coerceAtMost(0.55f)
        val rate = if (nev == "uj" || nev == "buek") 1f else 0.91f + Random.nextFloat()*0.18f
        pool.stop(streamek[slot])
        streamek[slot] = pool.play(mintak.getValue(nev),gain*(1-pan.coerceAtLeast(0f)),
            gain*(1+pan.coerceAtMost(0f)),1,0,rate)
        slot = (slot+1) % streamek.size
    }

    private fun leallit() {
        sor = null
        sensors.unregisterListener(this)
        streamek.forEach { if (it != 0) pool.stop(it) }
        streamek.fill(0)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun vissza() {
        if (sor == null) finish() else {
            leallit()
            menu()
            tts.speak("Leállítva. " + temak[index].cim)
        }
    }

    override fun onResume() {
        super.onResume()
        elol = true
        tts.speak("Hangadó kismester. " + temak[index].cim + ". Fel és le témaváltás. Jobbra indítás. Kezdd kis hangerővel!")
    }

    override fun onPause() {
        elol = false
        leallit()
        menu()
        tts.stop()
        super.onPause()
    }

    override fun onDestroy() {
        pool.release()
        tts.shutdown()
        super.onDestroy()
    }
}
