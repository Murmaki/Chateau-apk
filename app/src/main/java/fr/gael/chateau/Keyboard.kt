package fr.gael.chateau

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.inputmethodservice.InputMethodService
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.min

enum class KeySound(val label: String, val raw: Int) {
    Stone("pierre", R.raw.touche_pierre), Wood("bois", R.raw.touche_bois), Retro("rétro", R.raw.touche_retro)
}

object KeyboardPrefs {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("clavier", Context.MODE_PRIVATE)

    /** Bruit des touches, ou null si coupé. */
    fun sound(ctx: Context): KeySound? {
        val i = prefs(ctx).getInt("bruit", 0)
        return KeySound.values().getOrNull(i)
    }

    /** Passe au bruit suivant, puis à « aucun ». */
    fun nextSound(ctx: Context): KeySound? {
        val i = (prefs(ctx).getInt("bruit", 0) + 1) % (KeySound.values().size + 1)
        prefs(ctx).edit().putInt("bruit", i).apply()
        return KeySound.values().getOrNull(i)
    }
    fun buzz(ctx: Context) = prefs(ctx).getBoolean("vibration", true)
    fun setBuzz(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("vibration", on).apply()

    fun fix(ctx: Context) = prefs(ctx).getBoolean("correction", true)
    fun setFix(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("correction", on).apply()

    /** Les mots que tu as imposés au correcteur. Ils restent sur le téléphone. */
    fun learned(ctx: Context): Set<String> = prefs(ctx).getStringSet("mots", null).orEmpty().toSet()
    fun learn(ctx: Context, word: String) =
        prefs(ctx).edit().putStringSet("mots", (learned(ctx) + word.lowercase(Locale.FRENCH)).toList().takeLast(2_000).toSet()).apply()
    fun forget(ctx: Context) = prefs(ctx).edit().remove("mots").apply()

    /** Nom du correcteur du téléphone (souvent celui de Google), s'il est connu. */
    fun systemSpeller(ctx: Context): String? {
        if (Build.VERSION.SDK_INT < 31) return null
        return runCatching {
            val manager = ctx.getSystemService(TextServicesManager::class.java)
            if (manager?.isSpellCheckerEnabled != true) null
            else manager.currentSpellCheckerInfo?.loadLabel(ctx.packageManager)?.toString()
        }.getOrNull()
    }

    fun enabled(ctx: Context): Boolean =
        ctx.getSystemService(InputMethodManager::class.java)
            ?.enabledInputMethodList.orEmpty().any { it.packageName == ctx.packageName }

    fun selected(ctx: Context): Boolean =
        Settings.Secure.getString(ctx.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            .orEmpty().startsWith(ctx.packageName + "/")
}

enum class Act { Type, Shift, Delete, Enter, Space, Letters, Symbols, More, Emoji, Prev, Next, Switch, Setup, Word }

class Key(val text: String, val act: Act = Act.Type, val weight: Float = 1f, val hint: String = "", val alts: List<String> = emptyList()) {
    val box = RectF()
}

private object Layouts {
    private val accents = mapOf(
        "a" to "àâæä", "e" to "éèêë€", "i" to "îïí", "o" to "ôœöó", "u" to "ùûüú", "y" to "ÿ", "c" to "ç", "n" to "ñ", "s" to "ß",
    )

    private fun letters(row: String, digits: Boolean = false) = row.mapIndexed { i, ch ->
        val digit = if (digits) "${(i + 1) % 10}" else ""
        val alts = accents[ch.toString()].orEmpty().map { it.toString() } + listOf(digit).filter { it.isNotEmpty() }
        Key(ch.toString(), hint = digit, alts = alts)
    }

    private fun signs(row: String) = row.split(" ").map { Key(it) }

    private fun bottom(first: Key) = listOf(
        first,
        Key(",", alts = listOf(";", ":", "-", "_")),
        Key("", Act.Emoji),
        Key("espace", Act.Space, 4f),
        Key(".", alts = listOf("?", "!", "…", ":", "/")),
        Key("", Act.Enter, 1.6f),
    )

    val top = listOf(
        Key("", Act.Setup, 1.1f), Key("0", Act.Word, 2f), Key("1", Act.Word, 2f), Key("2", Act.Word, 2f), Key("", Act.Switch, 1.1f),
    )

    val abc = listOf(
        letters("azertyuiop", digits = true),
        letters("qsdfghjklm"),
        listOf(Key("", Act.Shift, 1.5f)) + letters("wxcvbn") +
            Key("'", alts = listOf("\"", "«", "»", "-")) + Key("", Act.Delete, 1.5f),
        bottom(Key("123", Act.Symbols, 1.6f)),
    )

    val symbols = listOf(
        signs("1 2 3 4 5 6 7 8 9 0"),
        signs("@ # € & _ - ( ) / +"),
        listOf(Key("=<", Act.More, 1.5f)) + signs("* \" ' : ; ! ?") + Key("", Act.Delete, 1.5f),
        bottom(Key("abc", Act.Letters, 1.6f)),
    )

    val more = listOf(
        signs("~ ` | • √ π ÷ × § ¶"),
        signs("£ $ ¥ ^ ° = { } \\ %"),
        listOf(Key("123", Act.Symbols, 1.5f)) + signs("[ ] < > « » …") + Key("", Act.Delete, 1.5f),
        bottom(Key("abc", Act.Letters, 1.6f)),
    )

    private const val COLS = 8
    private val faces = (
        "😀 😂 🤣 😊 😉 😍 😘 😎 😜 🤔 😏 😴 😅 😇 🥰 🤩 😢 😭 😡 😱 🙄 😬 🤯 🥳 " +
            "👍 👎 👌 🤝 👏 🙏 💪 👋 🤞 🤙 👀 🔥 💯 ✨ 🎉 💥 💩 🤡 👻 💀 😈 👽 🤖 🎃 " +
            "💙 💚 💛 🧡 💜 🖤 💔 💕 💋 🌹 🐶 🐱 🦊 🐻 🐼 🐸 🐵 🦄 🐉 🦇 🐺 🦉 🐍 🐢 " +
            "🎮 👾 🏆 🎲 🎯 🎧 🎬 🎸 🏰 🔮 🔑 💎 👑 💰 📜 🧪 🌙 ⭐ ⚡ 🌈 🌧 🌊 🌲 🌍 " +
            "🍕 🍔 🍟 🌮 🍣 🍩 🍪 🍫 🍺 🍷 🥂 ☕ 🍎 🍌 🍓 🥐 🚗 🚀 🏠 📱 💻 ⏰ 💡 🎁"
        ).split(" ")
    val emojiPages: Int = (faces.size + 3 * COLS - 1) / (3 * COLS)

    fun emoji(page: Int) = faces.drop(page * 3 * COLS).take(3 * COLS).chunked(COLS).map { r -> r.map { Key(it) } } + listOf(
        listOf(
            Key("abc", Act.Letters, 1.6f), Key("", Act.Prev, 1.2f), Key("espace", Act.Space, 3f),
            Key("", Act.Next, 1.2f), Key("", Act.Delete, 1.5f),
        ),
    )
}

/** Une proposition au-dessus des touches. [auto] : elle sera appliquée à l'espace. [typed] : le mot tel quel. */
class Word(val text: String, val auto: Boolean = false, val typed: Boolean = false)

class CastleKeyboard : InputMethodService(), SpellCheckerSession.SpellCheckerSessionListener {
    private var speller: Speller? = null
    private var learned: Set<String> = emptySet()
    private var session: SpellCheckerSession? = null

    /** Champ où l'on peut proposer des mots : ni mot de passe, ni adresse. */
    private var helping = false
    private var fixing = true
    private var privateField = false
    private var asked = ""
    private var systemWord = ""
    private var systemKnows = false
    private var systemSure = false
    private var systemWords: List<String> = emptyList()

    /** Dernière correction automatique (tapé, corrigé, séparateur) : un retour arrière l'annule. */
    private var lastFix: Triple<String, String, String>? = null

    /** L'espace vient d'une proposition touchée : un point tapé ensuite la remplace. */
    private var autoSpace = false
    private val main = Handler(Looper.getMainLooper())
    private val askLater = Runnable { askSystem() }

    private var board: KeyboardView? = null
    private var sounds: SoundPool? = null
    private var ticks: Map<KeySound, Int> = emptyMap()
    private var enterTick = 0
    private var keySound: KeySound? = null
    private var lastSpace = 0L

    override fun onCreate() {
        super.onCreate()
        thread(name = "dictionnaire") {
            val loaded = runCatching {
                Speller(
                    assets.open("mots.txt").bufferedReader().useLines { l -> l.filter { it.isNotEmpty() }.toList() },
                    Book(assets.open("connus.txt").use { it.readBytes() }),
                    Book(assets.open("suites.txt").use { it.readBytes() }),
                )
            }.getOrNull()
            main.post {
                speller = loaded
                suggest()
            }
        }
        sounds = SoundPool.Builder().setMaxStreams(5).setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
        ).build().also { pool ->
            ticks = KeySound.values().associateWith { pool.load(this, it.raw, 1) }
            enterTick = pool.load(this, R.raw.touche_entree, 1)
        }
    }

    override fun onDestroy() {
        sounds?.release()
        sounds = null
        session?.close()
        session = null
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onEvaluateFullscreenMode() = false

    override fun onCreateInputView(): View {
        @Suppress("DEPRECATION")
        window?.window?.navigationBarColor = 0xFF121938.toInt()
        return KeyboardView(this).also { board = it }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        lastSpace = 0L
        val kind = (info?.inputType ?: 0) and InputType.TYPE_MASK_CLASS
        val digits = kind == InputType.TYPE_CLASS_NUMBER || kind == InputType.TYPE_CLASS_PHONE || kind == InputType.TYPE_CLASS_DATETIME
        keySound = KeyboardPrefs.sound(this)
        board?.start(digits, keySound != null, KeyboardPrefs.buzz(this))
        startHelp(info)
        autoCaps()
    }

    private fun startHelp(info: EditorInfo?) {
        val type = info?.inputType ?: 0
        val variation = type and InputType.TYPE_MASK_VARIATION
        helping = type and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
            type and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS == 0 && variation !in NO_HELP
        privateField = (info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0
        fixing = helping && KeyboardPrefs.fix(this)
        learned = KeyboardPrefs.learned(this)
        lastFix = null
        autoSpace = false
        asked = ""
        systemWord = ""
        session?.close()
        session = if (!helping) null else runCatching {
            getSystemService(TextServicesManager::class.java)?.newSpellCheckerSession(null, Locale.FRENCH, this, false)
        }.getOrNull()
        suggest()
    }

    // ------------------------------------------------------------ Correction

    /** Le mot en cours, juste avant le curseur. */
    private fun word(): String {
        if (!helping) return ""
        val before = currentInputConnection?.getTextBeforeCursor(40, 0) ?: return ""
        return before.toString().takeLastWhile { it.isLetter() || it == '-' }
    }

    private fun known(w: String) =
        w.lowercase(Locale.FRENCH) in learned || speller?.knows(w) == true || (systemWord == w && systemKnows)

    private fun fixFor(w: String): String? {
        if (!fixing || w.length < 2 || known(w)) return null
        if (w.drop(1).any { it.isUpperCase() }) return null
        // Une majuscule en milieu de phrase est sûrement un nom propre.
        if (w[0].isUpperCase()) {
            val start = currentInputConnection?.getTextBeforeCursor(w.length + 3, 0)?.dropLast(w.length)?.toString().orEmpty().trimEnd(' ')
            if (start.isNotEmpty() && start.last() !in ".!?…\n") return null
        }
        speller?.fix(w)?.let { return it }
        return if (systemWord == w && systemSure) systemWords.firstOrNull()?.let { Speller.likeCase(w, it) } else null
    }

    private fun suggest() {
        val view = board ?: return
        val w = word()
        if (w.isEmpty()) {
            asked = ""
            val next = if (helping) upcoming("") else emptyList()
            view.words(if (next.isEmpty()) emptyList() else listOf(next.getOrNull(1), next[0], next.getOrNull(2)).map { it?.let { s -> Word(s) } })
            return
        }
        if (w != asked) {
            asked = w
            main.removeCallbacks(askLater)
            if (session != null && w.length >= 2) main.postDelayed(askLater, 90)
        }
        val fix = fixFor(w)
        val known = known(w)
        val out = ArrayList<Word>()
        fix?.let { out += Word(it, auto = true) }
        // Ce qui suit logiquement le mot d'avant passe en premier : « je s » propose « suis ».
        upcoming(w).forEach { s -> if (out.none { it.text == s }) out += Word(s) }
        val system = if (systemWord == w) systemWords else emptyList()
        val local = speller?.guesses(w).orEmpty().take(4).map { it.word }
        // Mot inconnu : le correcteur du téléphone passe devant ; sinon, nos fins de mots.
        (if (known) local + system else system + local).map { Speller.likeCase(w, it) }.forEach { s ->
            if (s != w && out.none { it.text == s }) out += Word(s)
        }
        // La meilleure proposition au centre, le mot tapé à gauche s'il est inconnu.
        val side = if (known) out.getOrNull(1) else Word(w, typed = true)
        view.words(listOf(side, out.getOrNull(0), out.getOrNull(if (known) 2 else 1)))
    }

    /** Les suites probables du mot précédent qui commencent par [start]. */
    private fun upcoming(start: String): List<String> {
        val spell = speller ?: return emptyList()
        val before = currentInputConnection?.getTextBeforeCursor(60 + start.length, 0)?.toString()?.dropLast(start.length) ?: return emptyList()
        val text = before.trimEnd(' ')
        val begin = text.isEmpty() || text.last() in ".!?…\n"
        val list = when {
            begin -> if (start.isEmpty()) listOf("je", "bonjour", "tu") else return emptyList()
            before.length == text.length -> return emptyList()
            else -> spell.next(text.takeLastWhile { it.isLetter() || it == '-' || it == '\'' || it == '’' })
        }
        val key = Speller.bare(start.lowercase(Locale.FRENCH))
        val upper = if (start.isEmpty()) begin && board?.isShifted == true else start[0].isUpperCase()
        return list.filter { it != start && Speller.bare(it.lowercase(Locale.FRENCH)).startsWith(key) }
            .map { if (upper) it.replaceFirstChar { c -> c.uppercase(Locale.FRENCH) } else it }
    }

    private fun askSystem() {
        val w = asked
        if (w.isEmpty()) return
        runCatching { session?.getSentenceSuggestions(arrayOf(TextInfo(w, 1, w.hashCode())), 3) }
    }

    override fun onGetSentenceSuggestions(results: Array<out SentenceSuggestionsInfo>?) {
        val sentence = results?.firstOrNull() ?: return
        if (sentence.suggestionsCount == 0) return
        val info = sentence.getSuggestionsInfoAt(0) ?: return
        if (asked.isEmpty() || info.cookie != 1 || info.sequence != asked.hashCode()) return
        systemWord = asked
        systemKnows = info.suggestionsAttributes and SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY != 0
        systemSure = info.suggestionsAttributes and SuggestionsInfo.RESULT_ATTR_HAS_RECOMMENDED_SUGGESTIONS != 0
        systemWords = (0 until info.suggestionsCount.coerceAtLeast(0)).mapNotNull { info.getSuggestionAt(it) }.filter { it.isNotBlank() }
        suggest()
    }

    @Deprecated("Ancienne méthode d'Android, non utilisée")
    override fun onGetSuggestions(results: Array<out SuggestionsInfo>?) = Unit

    private fun learn(w: String) {
        if (privateField || w.length < 2) return
        KeyboardPrefs.learn(this, w)
        learned = KeyboardPrefs.learned(this)
    }

    /** Une proposition touchée remplace le mot en cours. */
    fun choose(choice: Word) {
        val ic = currentInputConnection ?: return
        val w = word()
        if (choice.typed) learn(w)
        ic.beginBatchEdit()
        if (w.isNotEmpty()) ic.deleteSurroundingText(w.length, 0)
        ic.commitText(if (choice.text.endsWith("'")) choice.text else choice.text + " ", 1)
        ic.endBatchEdit()
        autoSpace = true
        lastFix = null
        lastSpace = 0L
    }

    /** Corrige le mot qui vient de se finir, puis écrit [after]. Renvoie false s'il n'y a rien à corriger. */
    private fun finishWord(after: String): Boolean {
        lastFix = null
        val ic = currentInputConnection ?: return false
        val w = word()
        if (w.isEmpty() || !ic.getSelectedText(0).isNullOrEmpty()) return false
        val fix = fixFor(w) ?: return false
        ic.beginBatchEdit()
        ic.deleteSurroundingText(w.length, 0)
        ic.commitText(fix + after, 1)
        ic.endBatchEdit()
        lastFix = Triple(w, fix, after)
        return true
    }

    private fun undoFix(): Boolean {
        val (typed, fixed, after) = lastFix ?: return false
        lastFix = null
        val ic = currentInputConnection ?: return false
        val written = fixed + after
        if (ic.getTextBeforeCursor(written.length, 0)?.toString() != written) return false
        ic.beginBatchEdit()
        ic.deleteSurroundingText(written.length, 0)
        ic.commitText(typed + after, 1)
        ic.endBatchEdit()
        learn(typed)
        return true
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        board?.cancel()
        session?.close()
        session = null
        main.removeCallbacks(askLater)
        super.onFinishInputView(finishingInput)
    }

    override fun onUpdateSelection(oldStart: Int, oldEnd: Int, newStart: Int, newEnd: Int, candStart: Int, candEnd: Int) {
        super.onUpdateSelection(oldStart, oldEnd, newStart, newEnd, candStart, candEnd)
        autoCaps()
        suggest()
    }

    /** Majuscule automatique en début de phrase, si le champ le demande. */
    private fun autoCaps() {
        val info = currentInputEditorInfo ?: return
        val caps = info.inputType != InputType.TYPE_NULL &&
            (currentInputConnection?.getCursorCapsMode(info.inputType) ?: 0) != 0
        board?.autoShift(caps)
    }

    /** Chaque touche varie un peu, pour ne pas sonner comme une machine. */
    fun click(act: Act) {
        val tick = ticks[keySound ?: return] ?: return
        val ringer = getSystemService(AudioManager::class.java)?.ringerMode
        if (ringer != null && ringer != AudioManager.RINGER_MODE_NORMAL) return
        when (act) {
            Act.Enter -> sounds?.play(enterTick, 0.6f, 0.6f, 1, 0, 1f)
            Act.Space -> sounds?.play(tick, 0.6f, 0.6f, 1, 0, 0.78f)
            Act.Delete -> sounds?.play(tick, 0.5f, 0.5f, 1, 0, 1.22f)
            else -> sounds?.play(tick, 0.55f, 0.55f, 1, 0, 0.93f + Math.random().toFloat() * 0.15f)
        }
    }

    fun type(text: String) {
        lastSpace = 0L
        val glue = autoSpace && text in setOf(".", ",", "…")
        autoSpace = false
        if (text in ENDS && finishWord(text)) return
        lastFix = null
        if (glue && currentInputConnection?.getTextBeforeCursor(1, 0)?.toString() == " ") {
            currentInputConnection?.deleteSurroundingText(1, 0)
        }
        currentInputConnection?.commitText(text, 1)
    }

    fun space() {
        if (autoSpace) {
            // La proposition a déjà mis l'espace : on n'en ajoute pas un deuxième.
            autoSpace = false
            if (currentInputConnection?.getTextBeforeCursor(1, 0)?.toString() == " ") return
        }
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        val before = ic.getTextBeforeCursor(2, 0)
        val textField = ((currentInputEditorInfo?.inputType ?: 0) and InputType.TYPE_MASK_VARIATION).let {
            it != InputType.TYPE_TEXT_VARIATION_PASSWORD && it != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD &&
                it != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        }
        // Deux espaces rapides après un mot : un point.
        if (textField && now - lastSpace < 400 && before?.length == 2 && before[1] == ' ' && before[0].isLetterOrDigit()) {
            ic.beginBatchEdit()
            ic.deleteSurroundingText(1, 0)
            ic.commitText(". ", 1)
            ic.endBatchEdit()
            lastSpace = 0L
        } else {
            if (!finishWord(" ")) ic.commitText(" ", 1)
            lastSpace = now
        }
    }

    fun delete() {
        lastSpace = 0L
        autoSpace = false
        if (!undoFix()) sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
    }

    fun enter() {
        val options = currentInputEditorInfo?.imeOptions ?: 0
        val action = options and EditorInfo.IME_MASK_ACTION
        val plain = options and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0 ||
            action == EditorInfo.IME_ACTION_NONE || action == EditorInfo.IME_ACTION_UNSPECIFIED
        if (plain) sendKeyChar('\n') else currentInputConnection?.performEditorAction(action)
    }

    fun nextKeyboard() {
        val switched = Build.VERSION.SDK_INT >= 28 && switchToNextInputMethod(false)
        if (!switched) getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
    }

    fun openOptions() {
        requestHideSelf(0)
        startSafely(this, Intent(this, MainActivity::class.java).putExtra("options", true))
    }

    private companion object {
        val ENDS = setOf(".", ",", "!", "?", ";", ":", "…")
        val NO_HELP = setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_FILTER,
        )
    }
}

class KeyboardView(private val ime: CastleKeyboard) : View(ime) {
    private class Spark(val x: Float, val y: Float, val dx: Float, val dy: Float, val born: Long, val gold: Boolean)

    private val sparks = ArrayList<Spark>()
    private var moving = true
    private val dp = resources.displayMetrics.density
    private val fill = Paint().apply { isAntiAlias = false }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = runCatching { resources.getFont(R.font.jersey15) }.getOrDefault(Typeface.MONOSPACE)
        textAlign = Paint.Align.CENTER
    }
    private val wall = Paint().apply {
        val tile = BitmapFactory.decodeResource(resources, R.drawable.wall, BitmapFactory.Options().apply { inScaled = false })
        val side = 16 * (3 * dp).toInt().coerceAtLeast(1)
        shader = BitmapShader(Bitmap.createScaledBitmap(tile, side, side, false), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    private var rows: List<List<Key>> = emptyList()
    private var words: List<Word?> = emptyList()
    private var page = Act.Letters
    private var emojiPage = 0
    private var shift = false
    private var locked = false
    private var lastShift = 0L
    private var sound = false
    private var buzz = true

    private var pressed: Key? = null
    private var pointer = -1
    private var repeated = false
    private var popup: List<String> = emptyList()
    private var popupLeft = 0f
    private var pick = 0

    private val main = Handler(Looper.getMainLooper())
    private val hold = Runnable { onHold() }

    private val topHeight = 42 * dp
    private var rowHeight = 54 * dp

    init {
        show(Act.Letters)
    }

    fun start(digits: Boolean, sound: Boolean, buzz: Boolean) {
        this.sound = sound
        this.buzz = buzz
        moving = Motion.allowed(ime)
        sparks.clear()
        shift = false
        locked = false
        cancel()
        show(if (digits) Act.Symbols else Act.Letters)
    }

    fun autoShift(on: Boolean) {
        if (locked || shift == on) return
        shift = on
        invalidate()
    }

    val isShifted get() = shift

    fun words(list: List<Word?>) {
        words = list
        invalidate()
    }

    private fun wordOf(k: Key): Word? = if (k.act == Act.Word) words.getOrNull(k.text.toInt()) else null

    fun cancel() {
        main.removeCallbacks(hold)
        pressed = null
        pointer = -1
        popup = emptyList()
        invalidate()
    }

    private fun show(which: Act) {
        page = which
        rows = listOf(Layouts.top) + when (which) {
            Act.Symbols -> Layouts.symbols
            Act.More -> Layouts.more
            Act.Emoji -> Layouts.emoji(emojiPage)
            else -> Layouts.abc
        }
        place()
        invalidate()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        rowHeight = min(54 * dp, resources.displayMetrics.heightPixels * 0.125f)
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), (topHeight + rowHeight * 4 + 8 * dp).toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) = place()

    private fun place() {
        if (width == 0) return
        val side = 4 * dp
        rows.forEachIndexed { r, row ->
            val total = row.sumOf { it.weight.toDouble() }.toFloat()
            val unit = (width - 2 * side) / total
            val top = if (r == 0) 0f else topHeight + (r - 1) * rowHeight
            var x = side
            row.forEach { k ->
                k.box.set(x, top, x + unit * k.weight, top + if (r == 0) topHeight else rowHeight)
                x += unit * k.weight
            }
        }
    }

    // ------------------------------------------------------------ Toucher

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                // Frappe à deux pouces : la touche précédente est validée dès que la suivante est enfoncée.
                if (pressed != null) release()
                pointer = e.getPointerId(e.actionIndex)
                press(e.getX(e.actionIndex), e.getY(e.actionIndex))
            }
            MotionEvent.ACTION_MOVE -> {
                val i = e.findPointerIndex(pointer)
                if (i >= 0) move(e.getX(i), e.getY(i))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP ->
                if (e.getPointerId(e.actionIndex) == pointer) release()
            MotionEvent.ACTION_CANCEL -> cancel()
        }
        return true
    }

    private fun keyAt(x: Float, y: Float): Key? {
        val px = x.coerceIn(5 * dp, width - 5 * dp)
        val py = y.coerceIn(0f, topHeight + rowHeight * 4 - 1)
        return rows.flatten().firstOrNull { it.box.contains(px, py) }?.takeIf { it.act != Act.Word || wordOf(it) != null }
    }

    private fun press(x: Float, y: Float) {
        val k = keyAt(x, y)
        pressed = k
        repeated = false
        popup = emptyList()
        if (k != null) {
            if (buzz) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (sound) ime.click(k.act)
            if (moving) burst(k)
            if (k.act == Act.Delete) {
                ime.delete()
                repeated = true
            }
            if (k.act == Act.Delete || k.alts.isNotEmpty()) main.postDelayed(hold, 330)
        }
        invalidate()
    }

    /** Quelques pixels jaillissent de la touche. */
    private fun burst(k: Key) {
        val now = SystemClock.uptimeMillis()
        if (sparks.size > 40) sparks.clear()
        for (i in 0 until 6) {
            val side = if (i % 2 == 0) -1 else 1
            sparks += Spark(
                k.box.centerX() + side * k.box.width() * 0.32f, k.box.top + 6 * dp,
                side * (14 + i * 9) * dp, -(46 + (i * 29 + now % 17) % 34) * dp, now, k.act == Act.Enter || i % 3 == 0,
            )
        }
    }

    private fun drawSparks(c: Canvas) {
        if (sparks.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        sparks.removeAll { now - it.born > 340 }
        sparks.forEach {
            val s = (now - it.born) / 1000f
            val size = if (s < 0.2f) 4 * dp else 2 * dp
            val x = it.x + it.dx * s
            val y = it.y + it.dy * s + 260 * dp * s * s
            box(c, x, y, x + size, y + size, if (it.gold) GOLD else FRAME)
        }
        if (sparks.isNotEmpty()) postInvalidateOnAnimation() else postInvalidate()
    }

    /** La lettre en grand au-dessus du doigt. */
    private fun drawPreview(c: Canvas) {
        val k = pressed ?: return
        if (k.act != Act.Type || page == Act.Emoji) return
        val p = 2 * dp
        val half = 24 * dp
        val x = k.box.centerX().coerceIn(half + 2 * p, width - half - 2 * p)
        val bottom = (k.box.top + 2 * p).coerceAtLeast(50 * dp)
        val top = bottom - 46 * dp
        box(c, x - half - p, top, x + half + p, bottom, FRAME)
        box(c, x - half, top - p, x + half, bottom + p, FRAME)
        box(c, x - half, top, x + half, bottom, WIN)
        label(c, cased(k.text), x, (top + bottom) / 2, 38f, GOLD_HI)
    }

    private fun onHold() {
        val k = pressed ?: return
        if (k.act == Act.Delete) {
            ime.delete()
            main.postDelayed(hold, 55)
            return
        }
        val cell = cell()
        val items = k.alts.map { cased(it) }
        // La première proposition reste toujours sous le doigt.
        val left = k.box.centerX() - cell / 2
        if (left + items.size * cell <= width) {
            popup = items
            popupLeft = left.coerceAtLeast(0f)
            pick = 0
        } else {
            popup = items.reversed()
            popupLeft = (left + cell - items.size * cell).coerceIn(0f, width - items.size * cell)
            pick = items.size - 1
        }
        if (buzz) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        invalidate()
    }

    private fun cell() = 42 * dp

    private fun move(x: Float, y: Float) {
        if (popup.isNotEmpty()) {
            val now = ((x - popupLeft) / cell()).toInt().coerceIn(0, popup.size - 1)
            if (now != pick) {
                pick = now
                invalidate()
            }
            return
        }
        val k = pressed ?: return
        val slack = 10 * dp
        val b = k.box
        if (x > b.left - slack && x < b.right + slack && y > b.top - slack && y < b.bottom + slack) return
        main.removeCallbacks(hold)
        val other = keyAt(x, y)
        // On ne glisse que d'une lettre à l'autre, pour corriger une frappe à côté.
        pressed = if (k.act == Act.Type && other?.act == Act.Type) other else null
        invalidate()
    }

    private fun release() {
        main.removeCallbacks(hold)
        val k = pressed
        val chosen = popup.getOrNull(pick)
        pressed = null
        pointer = -1
        popup = emptyList()
        if (k != null) {
            if (chosen != null) typed(chosen) else run(k)
        }
        invalidate()
    }

    private fun typed(text: String) {
        ime.type(text)
        if (shift && !locked) shift = false
    }

    private fun run(k: Key) {
        when (k.act) {
            Act.Type -> typed(cased(k.text))
            Act.Space -> ime.space()
            Act.Delete -> if (!repeated) ime.delete()
            Act.Enter -> ime.enter()
            Act.Shift -> {
                val now = SystemClock.uptimeMillis()
                when {
                    locked -> { locked = false; shift = false }
                    now - lastShift < 350 -> { locked = true; shift = true }
                    else -> shift = !shift
                }
                lastShift = now
            }
            Act.Letters, Act.Symbols, Act.More, Act.Emoji -> show(k.act)
            Act.Prev -> { emojiPage = (emojiPage + Layouts.emojiPages - 1) % Layouts.emojiPages; show(Act.Emoji) }
            Act.Next -> { emojiPage = (emojiPage + 1) % Layouts.emojiPages; show(Act.Emoji) }
            Act.Switch -> ime.nextKeyboard()
            Act.Setup -> ime.openOptions()
            Act.Word -> wordOf(k)?.let { ime.choose(it) }
        }
    }

    private fun cased(s: String) =
        if (shift && page == Act.Letters && s.length == 1 && s != "ß") s.uppercase() else s

    // ------------------------------------------------------------ Dessin

    override fun onDraw(c: Canvas) {
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), wall)
        box(c, 0f, 0f, width.toFloat(), 2 * dp, SLOT_HI)
        rows.flatten().forEach { if (it.act == Act.Word) drawWord(c, it) else drawKey(c, it) }
        if (words.all { it == null }) label(c, "Château", width / 2f, topHeight / 2, 20f, GOLD_HI)
        if (popup.isNotEmpty()) drawPopup(c) else drawPreview(c)
        drawSparks(c)
    }

    private fun box(c: Canvas, l: Float, t: Float, r: Float, b: Float, color: Int) {
        fill.color = color
        c.drawRect(l, t, r, b, fill)
    }

    private fun label(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int) {
        ink.textSize = size * dp
        ink.color = color
        c.drawText(s, x, y - (ink.ascent() + ink.descent()) / 2, ink)
    }

    private fun drawWord(c: Canvas, k: Key) {
        val word = wordOf(k) ?: return
        val b = k.box
        val gap = 3 * dp
        if (k === pressed) box(c, b.left + gap, 6 * dp, b.right - gap, b.bottom - 4 * dp, PICK)
        if (word.auto) box(c, b.left + 3 * gap, b.bottom - 7 * dp, b.right - 3 * gap, b.bottom - 5 * dp, GOLD)
        val text = if (word.typed) "« ${word.text} »" else word.text
        ink.textSize = 23 * dp
        val size = 23f * min(1f, (b.width() - 2 * gap) / ink.measureText(text).coerceAtLeast(1f))
        label(c, text, b.centerX(), topHeight / 2, size.coerceAtLeast(12f), if (word.auto) GOLD_HI else if (word.typed) DIM else TEXT)
    }

    private fun drawKey(c: Canvas, k: Key) {
        val p = 2 * dp
        val down = k === pressed
        val gold = k.act == Act.Enter || (k.act == Act.Shift && shift)
        val special = k.act != Act.Type && k.act != Act.Space
        val l = k.box.left + 2 * p
        val r = k.box.right - 2 * p
        val t = k.box.top + 2.2f * p + if (down) p else 0f
        val b = k.box.bottom - 2.2f * p + if (down) p else 0f
        val face = when {
            gold -> if (down) GOLD_LO else GOLD
            down -> PICK
            special -> DARK
            else -> SLOT
        }
        val hi = if (gold) GOLD_HI else SLOT_HI
        // Un bouton en relief ; enfoncé, il perd son ombre.
        box(c, l, t - p, r, t, if (down) SLOT_LO else hi)
        box(c, l - p, t, l, b, if (down) SLOT_LO else hi)
        if (!down) {
            box(c, r, t, r + p, b, if (gold) GOLD_LO else SLOT_LO)
            box(c, l, b, r, b + 1.5f * p, if (gold) GOLD_LO else SLOT_LO)
        }
        box(c, l, t, r, b, face)

        val x = (l + r) / 2
        val y = (t + b) / 2
        val color = if (gold) ON_GOLD else TEXT
        val art = ART[k.act]
        when {
            art != null -> sprite(c, art, x, y, color)
            k.act == Act.Space -> label(c, k.text, x, y, 20f, DIM)
            k.act != Act.Type -> label(c, k.text, x, y, 23f, color)
            page == Act.Emoji -> label(c, k.text, x, y, 25f, color)
            else -> label(c, cased(k.text), x, y, 29f, color)
        }
        if (locked && k.act == Act.Shift) box(c, x - 5 * p, b - 2.5f * p, x + 5 * p, b - 1.5f * p, ON_GOLD)
        if (k.hint.isNotEmpty()) label(c, k.hint, r - 3 * p, t + 3.5f * p, 13f, DIM)
    }

    private fun sprite(c: Canvas, art: List<String>, x: Float, y: Float, color: Int) {
        val u = 2 * dp
        val left = x - art[0].length * u / 2
        val top = y - art.size * u / 2
        fill.color = color
        art.forEachIndexed { r, line ->
            line.forEachIndexed { i, ch ->
                if (ch == '#') c.drawRect(left + i * u, top + r * u, left + (i + 1) * u, top + (r + 1) * u, fill)
            }
        }
    }

    private fun drawPopup(c: Canvas) {
        val k = pressed ?: return
        val p = 2 * dp
        val w = popup.size * cell()
        val h = 48 * dp
        val top = (k.box.top - h).coerceAtLeast(2 * p)
        box(c, popupLeft - 2 * p, top - p, popupLeft + w + 2 * p, top + h + p, INK)
        box(c, popupLeft - p, top - 2 * p, popupLeft + w + p, top + h + 2 * p, INK)
        box(c, popupLeft - p, top, popupLeft + w + p, top + h, FRAME)
        box(c, popupLeft, top - p, popupLeft + w, top + h + p, FRAME)
        box(c, popupLeft, top, popupLeft + w, top + h, WIN)
        popup.forEachIndexed { i, s ->
            val l = popupLeft + i * cell()
            if (i == pick) box(c, l, top, l + cell(), top + h, GOLD)
            label(c, s, l + cell() / 2, top + h / 2, 29f, if (i == pick) ON_GOLD else TEXT)
        }
    }

    private companion object {
        val SLOT = 0xFF2A3876.toInt()
        val DARK = 0xFF1A2452.toInt()
        val SLOT_HI = 0xFF5868A8.toInt()
        val SLOT_LO = 0xFF0A0F24.toInt()
        val PICK = 0xFF3A4A94.toInt()
        val GOLD = 0xFFFFAE52.toInt()
        val GOLD_HI = 0xFFFFD98A.toInt()
        val GOLD_LO = 0xFFA85A1C.toInt()
        val ON_GOLD = 0xFF1F1204.toInt()
        val TEXT = 0xFFF2F5F8.toInt()
        val DIM = 0xFFB4C0DC.toInt()
        val INK = 0xFF0A0F24.toInt()
        val FRAME = 0xFFE4EAF2.toInt()
        val WIN = 0xFF16204A.toInt()

        val ART: Map<Act, List<String>> = mapOf(
            Act.Shift to "....#....|...###...|..#####..|.#######.|#########|...###...|...###...|...###...",
            Act.Delete to "...########|..#########|.###.###.##|#####.#.###|######.####|#####.#.###|.###.###.##|..#########|...########",
            Act.Enter to ".........##|.........##|...#.....##|..##.....##|.##########|###########|.##########|..##.......|...#.......",
            Act.Emoji to "..#####..|.#######.|##.###.##|##.###.##|#########|#.#####.#|##.....##|.#######.|..#####..",
            Act.Prev to "....##|...##.|..##..|.##...|..##..|...##.|....##",
            Act.Next to "##....|.##...|..##..|...##.|..##..|.##...|##....",
            Act.Switch to "#############|#...........#|#.#.#.#.#.#.#|#...........#|#.#.#.#.#.#.#|#...........#|#...#####...#|#############",
            Act.Setup to "....#....|.#.###.#.|..#####..|.##...##.|###...###|.##...##.|..#####..|.#.###.#.|....#....",
        ).mapValues { it.value.split("|") }
    }
}
