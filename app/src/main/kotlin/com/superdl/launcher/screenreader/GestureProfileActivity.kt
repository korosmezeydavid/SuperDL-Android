package com.superdl.launcher.screenreader

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.FileProvider
import com.superdl.launcher.gestures.SwipeGestureListener
import com.superdl.launcher.tts.TtsManager
import java.io.File

/**
 * SAJÁT GESZTUSPROFILOK.
 *
 * Fel és le lépked, jobbra hagyja jóvá, balra visszalép. A mozdulatot nem kell
 * élesben megtenni: a kész mozdulatok listájából választod ki, mit csináljon.
 * Így működik az iPhone, a TalkBack és a Jieshuo gesztus-szerkesztője is.
 */
class GestureProfileActivity : Activity() {

    private sealed class Row {
        data class BuiltIn(val profile: ScreenReaderGestureProfile) : Row()
        data class Own(val id: String) : Row()
        data class Catalog(val profile: CustomGestureProfile) : Row()
        data object AppProfiles : Row()
        data object NewProfile : Row()
        data object ImportFile : Row()
    }

    private enum class Stage { LIST, BASE, NAME, ACTIONS, GESTURES, COMMANDS, CONFIRM }

    private lateinit var tts: TtsManager
    private lateinit var gestureListener: SwipeGestureListener
    private lateinit var titleView: TextView
    private lateinit var nameField: EditText

    private var rows: List<Row> = emptyList()
    private var index = 0
    private var stage = Stage.LIST
    private var listSpoken = false
    private var skipNextResume = false
    private var baseIndex = 0
    private var actionIndex = 0
    private var commandIndex = 0
    private var gestureIndex = 0
    private var editingId: String? = null
    private var renaming = false
    private var confirmKind = ""

    private val bases: List<String>
        get() = buildList {
            add(GestureVocabulary.EMPTY)
            add("SUPER_DL")
            if (android.os.Build.VERSION.SDK_INT >= 30) add("TALKBACK")
            if (android.os.Build.VERSION.SDK_INT >= 31) add("VOICE_OVER")
        }

    private val actions = listOf(
        "Bekapcsolás",
        "Mozdulatok",
        "Gyakorlás",
        "Súgó",
        "Elküldés",
        "Átnevezés",
        "Törlés"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            setPadding(32, 32, 32, 32)
        }
        titleView = TextView(this).apply {
            textSize = 24f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        nameField = EditText(this).apply {
            textSize = 24f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            hint = "A profil neve"
            setSingleLine(true)
            visibility = android.view.View.GONE
        }
        root.addView(titleView)
        root.addView(nameField, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        setContentView(root)
        tts = TtsManager(this)
        gestureListener = SwipeGestureListener(
            context = this,
            onSwipeUp = { onUp() },
            onSwipeDown = { onDown() },
            onSwipeRight = { onRight() },
            onSwipeLeft = { onLeft() }
        )
    }

    override fun onResume() {
        super.onResume()
        if (skipNextResume) {
            skipNextResume = false
            return
        }
        if (stage == Stage.LIST) showList(speak = !listSpoken)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean =
        gestureListener.detector.onTouchEvent(event) || super.onTouchEvent(event)

    override fun onDestroy() {
        try {
            tts.shutdown()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun showList(speak: Boolean) {
        stage = Stage.LIST
        nameField.visibility = android.view.View.GONE
        val builtIn = ScreenReaderPrefs.run {
            // A támogatott gyári profilok a választó saját szabályát követik.
            when {
                android.os.Build.VERSION.SDK_INT >= 31 -> ScreenReaderGestureProfile.entries
                android.os.Build.VERSION.SDK_INT >= 30 -> listOf(
                    ScreenReaderGestureProfile.SUPER_DL,
                    ScreenReaderGestureProfile.TALKBACK
                )
                else -> listOf(ScreenReaderGestureProfile.SUPER_DL)
            }
        }
        val own = CustomGestureProfileStore.list(this).map { Row.Own(it.id) }
        val catalog = GesturePackStore.all(this)
            .filter { !GesturePackStore.isDiscarded(this, it.id) }
            .map { Row.Catalog(it) }
        rows = builtIn.map { Row.BuiltIn(it) } + own + catalog + Row.AppProfiles + Row.NewProfile + Row.ImportFile
        if (index >= rows.size) index = 0
        titleView.text = currentLabel()
        if (speak) {
            listSpoken = true
            val ownCount = own.size
            tts.speak(
                "Saját gesztusprofilok. $ownCount saját profil. " +
                    "Fel és le lépkedés, jobbra választás, balra kilépés. ${currentLabel()}."
            )
        }
    }

    private fun currentLabel(): String {
        val activeCustom = ScreenReaderPrefs.activeCustomId(this)
        val activeBuiltIn = if (activeCustom == null) ScreenReaderPrefs.gestureProfile(this) else null
        return when (val row = rows.getOrNull(index)) {
            is Row.BuiltIn -> {
                val on = if (row.profile == activeBuiltIn) "Alapértelmezett. " else ""
                "$on${row.profile.label}."
            }
            is Row.Own -> {
                val profile = CustomGestureProfileStore.get(this, row.id)
                val on = if (row.id == activeCustom) "Alapértelmezett. " else ""
                "$on${profile?.name ?: "Hiányzó profil"}. Saját. Minta: ${
                    GestureVocabulary.baseLabel(profile?.base ?: "SUPER_DL")
                }."
            }
            is Row.Catalog -> "Katalógus. ${row.profile.name}. Minta: ${GestureVocabulary.baseLabel(row.profile.base)}."
            Row.AppProfiles -> "Alkalmazásonkénti gesztusséma."
            Row.NewProfile -> "Új saját profil."
            Row.ImportFile -> "Profil átvétele fájlból."
            null -> "Nincs elem."
        }
    }

    private fun onUp() = step(-1)
    private fun onDown() = step(1)

    private fun step(delta: Int) {
        when (stage) {
            Stage.LIST -> {
                if (rows.isEmpty()) return
                index = (index + delta + rows.size) % rows.size
                titleView.text = currentLabel()
                tts.speak(currentLabel())
            }
            Stage.BASE -> {
                baseIndex = (baseIndex + delta + bases.size) % bases.size
                speakBase()
            }
            Stage.NAME -> {
                val text = nameField.text?.toString().orEmpty()
                tts.speak(if (text.isBlank()) "A név üres. Üresen hagyva a Saját profil nevet kapja." else "Beírva: $text")
            }
            Stage.ACTIONS -> {
                actionIndex = (actionIndex + delta + actions.size) % actions.size
                titleView.text = actions[actionIndex]
                tts.speak(actions[actionIndex])
            }
            Stage.GESTURES -> {
                val keys = GestureVocabulary.choosableGestures()
                gestureIndex = (gestureIndex + delta + keys.size) % keys.size
                speakGesture()
            }
            Stage.COMMANDS -> {
                val choices = commandChoices()
                commandIndex = (commandIndex + delta + choices.size) % choices.size
                speakCommandChoice()
            }
            Stage.CONFIRM -> tts.speak(confirmQuestion())
        }
    }

    private fun onRight() {
        when (stage) {
            Stage.LIST -> openRow()
            Stage.BASE -> askName(renaming = false)
            Stage.NAME -> saveName()
            Stage.ACTIONS -> runAction()
            Stage.GESTURES -> openCommandsForGesture()
            Stage.COMMANDS -> assignChosenCommand()
            Stage.CONFIRM -> confirmYes()
        }
    }

    private fun onLeft() {
        when (stage) {
            Stage.LIST -> {
                tts.speak("Vissza a menübe.")
                finish()
            }
            Stage.BASE, Stage.NAME, Stage.ACTIONS -> showList(speak = true)
            Stage.GESTURES -> openActions()
            Stage.COMMANDS -> openGestures(intro = false)
            Stage.CONFIRM -> {
                tts.speak("Megszakítva.")
                if (confirmKind == "share" || confirmKind == "delete") openActions() else showList(speak = true)
            }
        }
    }

    private fun openRow() {
        when (val row = rows.getOrNull(index)) {
            is Row.BuiltIn -> {
                if (ScreenReaderPrefs.selectGestureProfile(this, row.profile)) {
                    tts.speak("Alapértelmezett gesztusprofil: ${row.profile.label}.")
                    showList(speak = false)
                } else {
                    tts.speak("Ez a gesztusprofil ezen az Android-verzión nem érhető el.")
                }
            }
            is Row.Own -> {
                editingId = row.id
                openActions()
            }
            is Row.Catalog -> {
                editingId = null
                confirmKind = "catalog"
                stage = Stage.CONFIRM
                titleView.text = row.profile.name
                tts.speak(confirmQuestion() + " Jobbra átveszem, balra mégsem.")
            }
            Row.AppProfiles -> startActivity(Intent(this, AppGestureProfilesActivity::class.java))
            Row.NewProfile -> {
                baseIndex = 0
                stage = Stage.BASE
                speakBase()
            }
            Row.ImportFile -> openImport()
            null -> tts.speak("Nincs elem.")
        }
    }

    private fun speakBase() {
        val base = bases[baseIndex]
        val label = GestureVocabulary.baseLabel(base)
        titleView.text = label
        val detail = if (base == GestureVocabulary.EMPTY) {
            "Üres profil. Nincs minta. Minden mozdulatot te választasz a kész listából, és amíg nem rendelsz hozzá parancsot, nem csinál semmit."
        } else {
            "Minta: $label. Amit nem cserélsz le, az a minta szerint megy."
        }
        tts.speak("$detail Fel és le választ, jobbra ezzel készül a profil, balra vissza.")
    }

    private fun askName(renaming: Boolean) {
        this.renaming = renaming
        stage = Stage.NAME
        nameField.visibility = android.view.View.VISIBLE
        val current = editingId?.let { CustomGestureProfileStore.get(this, it) }
        nameField.setText(if (renaming) current?.name.orEmpty() else "")
        titleView.text = "A profil neve"
        nameField.requestFocus()
        nameField.postDelayed({
            try {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(nameField, InputMethodManager.SHOW_IMPLICIT)
            } catch (_: Exception) {
            }
        }, 300L)
        tts.speak(
            if (renaming) "Átnevezés. Írd be az új nevet. Jobbra menti, balra vissza, lefelé felolvassa."
            else "A profil neve. Írd be, vagy hagyd üresen: akkor Saját profil lesz a neve. Jobbra menti, balra vissza."
        )
    }

    private fun saveName() {
        val typed = nameField.text?.toString()?.trim().orEmpty()
        if (renaming) {
            val id = editingId ?: return
            val profile = CustomGestureProfileStore.get(this, id) ?: return
            val name = typed.ifBlank { profile.name }
            CustomGestureProfileStore.save(this, profile.copy(name = name))
            tts.speak("Új név: $name.")
            openActions()
            return
        }
        val name = typed.ifBlank { CustomGestureProfileStore.nextName(this) }
        val profile = CustomGestureProfile(
            id = java.util.UUID.randomUUID().toString(),
            name = name,
            description = "",
            author = "",
            base = bases[baseIndex],
            bindings = emptyList()
        )
        CustomGestureProfileStore.save(this, profile)
        editingId = profile.id
        if (!ScreenReaderPrefs.selectCustomGestureProfile(this, profile.id)) {
            tts.speak("A profil elmentve, de ezen az Android-verzión nem kapcsolható be.")
        }
        val kind = if (profile.base == GestureVocabulary.EMPTY) {
            "Üres profil, minta nélkül."
        } else {
            "Minta: ${GestureVocabulary.baseLabel(profile.base)}."
        }
        tts.speak("$name elkészült, és ez az aktív profil. $kind")
        gestureIndex = 0
        openGestures(intro = true)
    }

    private fun openActions() {
        val profile = editingId?.let { CustomGestureProfileStore.get(this, it) } ?: run {
            showList(speak = true)
            return
        }
        stage = Stage.ACTIONS
        actionIndex = 0
        nameField.visibility = android.view.View.GONE
        titleView.text = actions[0]
        tts.speak("${profile.name}. ${actions[0]}. Fel és le lépkedés, jobbra választás, balra a listához.")
    }

    private fun runAction() {
        val id = editingId ?: return
        val profile = CustomGestureProfileStore.get(this, id) ?: return
        when (actions[actionIndex]) {
            "Bekapcsolás" -> {
                if (ScreenReaderPrefs.selectCustomGestureProfile(this, id)) {
                    tts.speak("Alapértelmezett gesztusprofil: ${profile.name}.")
                } else {
                    tts.speak("Ez a profil ezen az Android-verzión nem kapcsolható be.")
                }
            }
            "Mozdulatok" -> {
                gestureIndex = 0
                openGestures(intro = true)
            }
            "Gyakorlás" -> {
                if (AppGestureProfileStore.available(this).any { it.key == "custom:$id" }) {
                    CustomGestureProfileStore.setPractice(this, id)
                    tts.speak(
                        "Gyakorlás bekapcsolva. Menj egy másik alkalmazásba. A mozdulatot és a parancsát mondom, " +
                            "nem hajtom végre. Négy ujjal egyszer koppintva befejezheted."
                    )
                } else {
                    tts.speak("A gyakorláshoz ezen az Android-verzión nem kapcsolható be a profil.")
                }
            }
            "Súgó" -> tts.speak(GestureProfiles.summary(profile))
            "Elküldés" -> {
                confirmKind = "share"
                stage = Stage.CONFIRM
                tts.speak(confirmQuestion() + " Jobbra elküldöm, balra mégsem.")
            }
            "Átnevezés" -> askName(renaming = true)
            "Törlés" -> {
                confirmKind = "delete"
                stage = Stage.CONFIRM
                titleView.text = "Törlés"
                tts.speak(confirmQuestion() + " Jobbra törlöm, balra mégsem.")
            }
        }
    }

    private fun openGestures(intro: Boolean, speak: Boolean = true) {
        val profile = editingId?.let { CustomGestureProfileStore.get(this, it) } ?: run {
            showList(speak = true)
            return
        }
        stage = Stage.GESTURES
        nameField.visibility = android.view.View.GONE
        val keys = GestureVocabulary.choosableGestures()
        if (gestureIndex !in keys.indices) gestureIndex = 0
        titleView.text = gestureSpeech(profile)
        if (!speak) return
        if (intro) {
            tts.speak(
                "Kész mozdulatok. Fel, le, balra, jobbra, és az összetettek, például le majd fel, " +
                    "fel majd le, balra majd jobbra. Fel és le lépsz köztük. " +
                    "Jobbra megmondod, mit csináljon. Balra vissza. ${gestureSpeech(profile)}"
            )
        } else {
            tts.speak(gestureSpeech(profile))
        }
    }

    private fun speakGesture() {
        val profile = editingId?.let { CustomGestureProfileStore.get(this, it) } ?: return
        titleView.text = gestureSpeech(profile)
        tts.speak(gestureSpeech(profile))
    }

    private fun gestureSpeech(profile: CustomGestureProfile): String {
        val key = GestureVocabulary.choosableGestures()[gestureIndex]
        val command = GestureProfiles.commandFor(profile, key)
        val what = when {
            command != null -> "Parancs: ${GestureVocabulary.commandLabel(command)}."
            profile.base == GestureVocabulary.EMPTY -> "Nincs parancsa."
            else -> "A minta szerint."
        }
        return "${GestureVocabulary.gestureLabel(key)}. $what"
    }

    private fun commandChoices(): List<String?> = listOf(null) + GestureVocabulary.commands.keys

    private fun openCommandsForGesture() {
        val id = editingId ?: return
        val profile = CustomGestureProfileStore.get(this, id) ?: return
        val key = GestureVocabulary.choosableGestures()[gestureIndex]
        val current = GestureProfiles.commandFor(profile, key)
        commandIndex = commandChoices().indexOf(current).takeIf { it >= 0 } ?: 0
        stage = Stage.COMMANDS
        nameField.visibility = android.view.View.GONE
        tts.speak(
            "${GestureVocabulary.gestureLabel(key)}. Fel és le a parancsok. " +
                "Jobbra jóváhagyod. Balra vissza a mozdulatokhoz. ${commandChoiceSpeech()}"
        )
    }

    private fun speakCommandChoice() {
        titleView.text = commandChoiceSpeech()
        tts.speak(commandChoiceSpeech())
    }

    private fun commandChoiceSpeech(): String {
        val key = GestureVocabulary.choosableGestures()[gestureIndex]
        val choice = commandChoices()[commandIndex]
        val label = if (choice == null) "Nincs parancs" else GestureVocabulary.commandLabel(choice)
        return "${GestureVocabulary.gestureLabel(key)}. $label."
    }

    private fun assignChosenCommand() {
        val id = editingId ?: return
        val profile = CustomGestureProfileStore.get(this, id) ?: return
        val key = GestureVocabulary.choosableGestures()[gestureIndex]
        val choice = commandChoices()[commandIndex]
        val updated = if (choice == null) {
            GestureProfiles.clearGesture(profile, key)
        } else {
            when (val result = GestureProfiles.assign(profile, key, choice, replace = true)) {
                is AssignResult.Saved -> result.profile
                else -> {
                    tts.speak("Ezt a mozdulatot nem tudom hozzárendelni.")
                    return
                }
            }
        }
        CustomGestureProfileStore.save(this, updated)
        val done = if (choice == null) {
            "${GestureVocabulary.gestureLabel(key)}. Nincs parancsa."
        } else {
            "${GestureVocabulary.gestureLabel(key)} mostantól ${GestureVocabulary.commandLabel(choice)}."
        }
        tts.speak(done)
        openGestures(intro = false, speak = false)
    }

    private fun confirmQuestion(): String {
        val own = editingId?.let { CustomGestureProfileStore.get(this, it) }
        return when (confirmKind) {
            "delete" -> "${own?.name ?: "A profil"} törlése. A gyári profilok megmaradnak."
            "share" -> {
                val text = own?.let { GestureProfiles.summary(it) } ?: "Nincs profil."
                "Ezt küldenéd el. $text Semmi más nem megy a fájlban: név, minta és a hozzárendelések."
            }
            "catalog" -> {
                val row = rows.getOrNull(index) as? Row.Catalog
                val summary = row?.let { GestureProfiles.summary(it.profile) } ?: "Nincs profil."
                "Átvétel saját példánynak. $summary Bekapcsolni külön kell."
            }
            else -> "Megerősítés."
        }
    }

    private fun confirmYes() {
        when (confirmKind) {
            "delete" -> {
                val id = editingId ?: return
                val name = CustomGestureProfileStore.get(this, id)?.name ?: "A profil"
                val wasActive = ScreenReaderPrefs.activeCustomId(this) == id
                val baseName = CustomGestureProfileStore.get(this, id)?.base
                CustomGestureProfileStore.delete(this, id)
                if (wasActive) {
                    val base = ScreenReaderGestureProfile.entries.firstOrNull { it.name == baseName }
                        ?: ScreenReaderGestureProfile.SUPER_DL
                    ScreenReaderPrefs.selectGestureProfile(this, base)
                }
                editingId = null
                index = 0
                tts.speak("$name törölve.")
                showList(speak = false)
            }
            "share" -> shareCurrent()
            "catalog" -> {
                val row = rows.getOrNull(index) as? Row.Catalog ?: return
                val copy = CustomGestureProfileStore.importCopy(
                    this,
                    ParsedGestureProfile(row.profile, 0)
                )
                tts.speak("${copy.name} átvéve saját példánynak. A listán bekapcsolhatod.")
                showList(speak = false)
            }
        }
    }

    private fun shareCurrent() {
        val profile = editingId?.let { CustomGestureProfileStore.get(this, it) } ?: return
        val safe = profile.name.replace(Regex("[^\\p{L}\\p{N}]+"), "-").trim('-').ifBlank { "profil" }
        val file = File(cacheDir, "gesztusprofil-$safe.json")
        try {
            file.writeText(GestureProfiles.exportPack(listOf(profile)))
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Super DL gesztusprofil: ${profile.name}")
                putExtra(Intent.EXTRA_TEXT, GestureProfiles.summary(profile))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Gesztusprofil elküldése"))
            tts.speak("Válaszd ki, mivel küldöd el. A fájlt később a katalógusba is fel lehet tenni.")
            openActions()
        } catch (_: Exception) {
            tts.speak("A profilt nem sikerült elküldésre előkészíteni.")
            openActions()
        }
    }

    private fun openImport() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain"))
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, IMPORT_REQUEST)
        } catch (_: Exception) {
            tts.speak("A fájlválasztó nem nyitható meg.")
        }
    }

    @Deprecated("A fájlválasztó eredménye.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != IMPORT_REQUEST) return
        skipNextResume = true
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            tts.speak("Átvétel megszakítva.")
            showList(speak = false)
            return
        }
        importUri(uri)
    }

    private fun importUri(uri: Uri) {
        val text = try {
            contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (_: Exception) {
            null
        }
        val parsed = text?.let { GestureProfiles.parseDocument(it) }
        if (parsed.isNullOrEmpty()) {
            tts.speak("Ebből a fájlból nem tudok gesztusprofilt kiolvasni.")
            showList(speak = false)
            return
        }
        val copies = parsed.map { CustomGestureProfileStore.importCopy(this, it) }
        val skipped = parsed.sumOf { it.skipped }
        val names = copies.joinToString(", ") { it.name }
        val extra = if (skipped > 0) " $skipped ismeretlen hozzárendelést kihagytam." else ""
        tts.speak("${copies.size} profil átvéve: $names.$extra A listán bekapcsolhatod.")
        showList(speak = false)
    }

    companion object {
        private const val IMPORT_REQUEST = 4401
    }
}
