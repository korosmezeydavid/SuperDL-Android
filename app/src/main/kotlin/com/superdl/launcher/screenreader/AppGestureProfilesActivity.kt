package com.superdl.launcher.screenreader

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.TextView
import com.superdl.launcher.apps.ExternalApp
import com.superdl.launcher.apps.ExternalAppHelper
import com.superdl.launcher.gestures.SwipeGestureListener
import com.superdl.launcher.tts.TtsManager

/** A launcher saját fel/le–jobbra–balra kezelése, a külső app profiljától függetlenül. */
class AppGestureProfilesActivity : Activity() {
    private lateinit var tts: TtsManager
    private lateinit var gestures: SwipeGestureListener
    private lateinit var titleView: TextView
    private var apps: List<ExternalApp> = emptyList()
    private var appIndex = 0
    private var profileIndex = 0
    private var selectedPackage: String? = null
    private var choices: List<AppGestureProfilePolicy.Selection?> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selectedPackage = savedInstanceState?.getString("app")
        appIndex = savedInstanceState?.getInt("app_index") ?: 0
        profileIndex = savedInstanceState?.getInt("profile_index") ?: 0
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            setPadding(32, 32, 32, 32)
        }
        titleView = TextView(this).apply {
            textSize = 25f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        }
        root.addView(titleView)
        setContentView(root)
        tts = TtsManager(this)
        gestures = SwipeGestureListener(this, onSwipeUp = { step(-1) }, onSwipeDown = { step(1) },
            onSwipeRight = { choose() }, onSwipeLeft = { back() })
    }

    override fun onResume() {
        super.onResume()
        val ownPrefix = packageName.removeSuffix(".debug")
        val installed = runCatching { ExternalAppHelper.getLaunchableApps(this) }.getOrDefault(emptyList())
            .filterNot { it.packageName.startsWith(ownPrefix) }
        val known = installed.map { it.packageName }.toSet()
        // Egy eltávolított app hozzárendelése is legyen törölhető.
        val missing = AppGestureProfileStore.mappings(this).orEmpty().keys.filter { it !in known }
            .map { ExternalApp(it, "$it. Nincs az indítható alkalmazások között") }
        apps = (installed + missing).sortedBy { it.label.lowercase() }
        appIndex = appIndex.coerceIn(0, apps.lastIndex.coerceAtLeast(0))
        if (selectedPackage == null) showApps(true) else showProfiles(true)
    }

    private fun showApps(intro: Boolean) {
        selectedPackage = null
        val readFailure = AppGestureProfileStore.mappings(this) == null
        val label = apps.getOrNull(appIndex)?.let { app ->
            val selected = AppGestureProfileStore.resolve(this, app.packageName)
            val mapping = AppGestureProfileStore.mappings(this)?.get(app.packageName)
            val scope = when {
                selected.unavailableAssignment -> "A mentett profil hiányzik; alapértelmezett"
                mapping == null -> "Alapértelmezett"
                else -> "Külön profil"
            }
            "${app.label}. $scope: ${selected.label}. ${appIndex + 1} / ${apps.size}."
        } ?: "Nincs választható alkalmazás."
        titleView.text = label
        val warning = if (intro && readFailure) "A mentett hozzárendelések nem olvashatók. Az alapértelmezett profil érvényes. " else ""
        tts.speak(warning + (if (intro) "Alkalmazásonkénti gesztusséma. Fel és le alkalmazás, jobbra profilválasztás, balra vissza. " else "") + label)
    }

    private fun showProfiles(intro: Boolean) {
        val pkg = selectedPackage ?: return
        choices = listOf(null) + AppGestureProfileStore.available(this)
        profileIndex = profileIndex.coerceIn(0, choices.lastIndex)
        val assigned = AppGestureProfileStore.mappings(this)?.get(pkg)
        val choice = choices[profileIndex]
        val mark = if (choice?.key == assigned) "Kiválasztva. " else ""
        val label = "$mark${choice?.label ?: "Alapértelmezett profil követése"}"
        val app = apps.firstOrNull { it.packageName == pkg }?.label ?: pkg
        titleView.text = "$app\n$label"
        tts.speak((if (intro) "$app profilja. Fel és le választás, jobbra mentés, balra az alkalmazáslistához. " else "") + label)
    }

    private fun step(delta: Int) {
        if (selectedPackage == null) {
            if (apps.isEmpty()) return
            appIndex = (appIndex + delta + apps.size) % apps.size
            showApps(false)
        } else {
            if (choices.isEmpty()) return
            profileIndex = (profileIndex + delta + choices.size) % choices.size
            showProfiles(false)
        }
    }

    private fun choose() {
        if (selectedPackage == null) {
            selectedPackage = apps.getOrNull(appIndex)?.packageName ?: return
            val assigned = AppGestureProfileStore.mappings(this)?.get(selectedPackage)
            choices = listOf(null) + AppGestureProfileStore.available(this)
            profileIndex = choices.indexOfFirst { it?.key == assigned }.coerceAtLeast(0)
            showProfiles(true)
            return
        }
        val pkg = selectedPackage ?: return
        val key = choices.getOrNull(profileIndex)?.key
        if (!AppGestureProfileStore.assign(this, pkg, key)) {
            tts.speak("A mentés nem sikerült. A korábbi beállítás maradt érvényben.")
            return
        }
        ScreenReaderService.live?.refreshGestureProfiles()
        showApps(false)
        val profile = AppGestureProfileStore.resolve(this, pkg)
        tts.speak("Mentve. ${apps.getOrNull(appIndex)?.label ?: pkg}. Profil: ${profile.label}. " +
            if (key == null) "Az alapértelmezettet követi." else "Csak erre az alkalmazásra érvényes.")
    }

    private fun back() {
        if (selectedPackage != null) showApps(true)
        else { tts.speak("Vissza a profilokhoz."); finish() }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = gestures.detector.onTouchEvent(event) || super.onTouchEvent(event)
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("app", selectedPackage)
        outState.putInt("app_index", appIndex)
        outState.putInt("profile_index", profileIndex)
        super.onSaveInstanceState(outState)
    }
    override fun onDestroy() { tts.shutdown(); super.onDestroy() }
}
