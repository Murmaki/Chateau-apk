package fr.gael.chateau

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class PhoneTab(val label: String) { Log("Journal"), People("Contacts"), Pad("Clavier") }

private class Target(val name: String, val number: String, val calls: List<Call>)

/** Demande le journal d'appels, l'appel direct et les contacts. */
@Composable
fun rememberPhoneAccess(): () -> Unit {
    val ctx = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        SmsStore.permissionsChanged()
        PhoneStore.observe(ctx)
        PhoneStore.changed()
        if (!PhoneStore.canRead(ctx)) {
            Toast.makeText(ctx, "Si Android bloque : Options, « Ouvrir la fiche », puis les trois points", Toast.LENGTH_LONG).show()
        }
    }
    return {
        ask.launch(
            arrayOf(
                Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG,
                Manifest.permission.CALL_PHONE, Manifest.permission.READ_CONTACTS,
            ),
        )
    }
}

/** Demande à Android de confier les appels à Château, après avoir dit ce que ça change. */
@Composable
fun rememberBecomePhone(): Pair<() -> Unit, @Composable () -> Unit> {
    val ctx = LocalContext.current
    var ask by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf(false) }
    val alerts = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val role = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        SmsStore.permissionsChanged()
        PhoneStore.observe(ctx)
        PhoneStore.changed()
        if (PhoneStore.isDefault(ctx)) {
            CallNotif.prepare(ctx)
            if (Build.VERSION.SDK_INT >= 33) alerts.launch("android.permission.POST_NOTIFICATIONS")
            // Sans cet accord, l'écran d'appel ne pourrait pas s'allumer quand le téléphone est verrouillé.
            if (Build.VERSION.SDK_INT >= 34 && ctx.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == false) {
                startSafely(ctx, Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", ctx.packageName, null)))
            }
        } else refused = true
    }
    val start: () -> Unit = {
        val intent = PhoneStore.askDefault(ctx)
        if (intent == null) Toast.makeText(ctx, "Ce téléphone ne permet pas de changer d'appli Téléphone", Toast.LENGTH_LONG).show()
        else runCatching { role.launch(intent) }.onFailure { refused = true }
    }
    val dialog: @Composable () -> Unit = {
        if (ask) Ask(
            Question(
                "Château, ton appli Téléphone ?",
                "Tes appels s'ouvriront dans le château : lève la herse pour décrocher, baisse-la pour refuser. " +
                    "Garde l'appli d'origine : Android s'en sert pour les urgences, et tu peux y revenir dans Options.",
                "Oui", start,
            ),
        ) { ask = false }
        if (refused) RoleRefused("Appli Téléphone") { refused = false }
    }
    return Pair({ ask = true }, dialog)
}

@Composable
fun PhoneScreen(resumes: Int, onScreen: Boolean, go: Go) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext
    val scope = rememberCoroutineScope()
    val version = PhoneStore.version
    val people = SmsStore.version
    val canRead = remember(resumes, version) { PhoneStore.canRead(ctx) }
    val access = rememberPhoneAccess()
    var tab by remember { mutableStateOf(PhoneTab.Log) }
    var onlyMissed by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var typed by remember { mutableStateOf("") }
    var target by remember { mutableStateOf<Target?>(null) }
    var question by remember { mutableStateOf<Question?>(null) }

    val (become, becomeDialog) = rememberBecomePhone()
    val isPhone = remember(resumes, version) { PhoneStore.isDefault(ctx) }
    // Un numéro touché dans une autre appli arrive ici, prêt à être appelé.
    LaunchedEffect(PhoneStore.dialed) {
        PhoneStore.dialed?.let {
            typed = it.filter { c -> c.isDigit() || c in "+*#,;" }
            tab = PhoneTab.Pad
            PhoneStore.dialed = null
        }
    }

    val calls by produceState<List<Call>?>(null, version, resumes, people) {
        value = withContext(Dispatchers.IO) { PhoneStore.calls(app) }
    }
    val friends by produceState(emptyList<Friend>(), resumes, people) {
        value = withContext(Dispatchers.IO) { PhoneStore.friends(app) }
    }
    val groups = remember(calls, onlyMissed) {
        PhoneStore.group(calls.orEmpty().filter { !onlyMissed || it.kind == CallKind.Missed })
    }
    // Les manqués sont « vus » en quittant l'écran : ils restent en doré tant qu'on les regarde.
    DisposableEffect(onScreen) { onDispose { if (onScreen) thread { PhoneStore.markSeen(app) } } }

    val write: (String, String) -> Unit = { number, name ->
        scope.launch {
            val id = withContext(Dispatchers.IO) { SmsStore.threadFor(app, listOf(number)) }
            go(Screen.Thread(id, number, name))
        }
    }

    Column(
        Modifier.fillMaxSize().wall().block().windowInsetsPadding(WindowInsets.systemBars).imePadding()
            .padding(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(17.dp),
    ) {
        T("Téléphone", size = 46, lines = 1)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PhoneTab.values().forEach { t -> Btn(t.label, Modifier.weight(1f), gold = tab == t, size = 22, height = 43.dp) { tab = t } }
        }
        when (tab) {
            PhoneTab.Log -> {
                if (canRead && !isPhone) T(
                    "Décrocher derrière la herse : fais de Château ton appli Téléphone. Touche ici.",
                    Modifier.fillMaxWidth().window().tap(onClick = become).padding(14.dp), size = 22, color = Pal.GoldHi,
                )
                if (!canRead) {
                    T(
                        "Pour voir tes appels, donne-moi accès au journal. Touche ici.",
                        Modifier.fillMaxWidth().window().tap(onClick = access).padding(20.dp), size = 24,
                    )
                    Spacer(Modifier.weight(1f))
                } else LazyColumn(Modifier.weight(1f).fillMaxWidth().window(), contentPadding = PaddingValues(vertical = 8.dp)) {
                    item(key = "filtre") {
                        T(
                            if (onlyMissed) "Manqués seulement. Voir tout" else "Voir seulement les manqués",
                            Modifier.fillMaxWidth().tap { onlyMissed = !onlyMissed }.padding(horizontal = 14.dp, vertical = 9.dp),
                            size = 21, color = Pal.GoldHi, lines = 1,
                        )
                    }
                    if (calls != null && groups.isEmpty()) item { T("Aucun appel ici.", Modifier.padding(16.dp), size = 24) }
                    itemsIndexed(groups, key = { _, g -> g.first.id }) { i, g ->
                        val c = g.first
                        val fresh = g.calls.any { it.fresh }
                        Row(
                            Modifier.animateItem().enter(i).fillMaxWidth().background(if (fresh) Color(0xFF2A3876) else Color.Transparent)
                                .tap { target = Target(c.name, c.number, g.calls) }.padding(start = 14.dp, end = 10.dp, top = 9.dp, bottom = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(13.dp),
                        ) {
                            Portrait(c.name, listOf(c.number), Sender.Person, 50.dp)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                T(
                                    c.name + if (g.calls.size > 1) " (${g.calls.size})" else "",
                                    size = 25, color = if (c.kind == CallKind.Missed) Color(0xFFFF8A94) else Pal.Text, lines = 1,
                                )
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Px(iconOf(c.kind), Modifier.size(14.dp), wordOf(c.kind))
                                    T(
                                        listOf(timeOf(c.date), PhoneStore.duration(c.seconds)).filter { it.isNotEmpty() }.joinToString(", "),
                                        color = Pal.Dim, size = 21, lines = 1,
                                    )
                                }
                            }
                            if (c.number.isNotEmpty()) IconBtn(Modifier.size(44.dp), onClick = { PhoneStore.place(ctx, c.number) }) {
                                Px(R.drawable.ic_appels, Modifier.size(30.dp), "Appeler ${c.name}")
                            }
                        }
                    }
                }
            }
            PhoneTab.People -> {
                Field(query, "Chercher un nom ou un numéro", Modifier.fillMaxWidth()) { query = it }
                val key = flat(query.trim())
                val list = remember(friends, key) {
                    if (key.isEmpty()) friends
                    else friends.filter { flat(it.name).contains(key) || (key.any { c -> c.isDigit() } && it.number.filter { c -> c.isDigit() }.contains(key.filter { c -> c.isDigit() })) }
                }
                val stars = friends.filter { it.starred }.distinctBy { it.name }
                if (key.isEmpty() && stars.isNotEmpty()) Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    stars.forEach { f ->
                        Column(
                            Modifier.width(66.dp).tap { target = Target(f.name, f.number, emptyList()) },
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Portrait(f.name, listOf(f.number), Sender.Person, 58.dp)
                            T(f.name.substringBefore(' '), size = 20, lines = 1)
                        }
                    }
                }
                FriendList(list, Modifier.weight(1f), if (friends.isEmpty()) "Aucun contact. Touche ici pour donner l'accès." else "Personne à ce nom.", access, { PhoneStore.place(ctx, it.number) }) {
                    target = Target(it.name, it.number, emptyList())
                }
            }
            PhoneTab.Pad -> {
                val found = remember(friends, typed) {
                    if (typed.length < 2 || typed.any { !it.isDigit() }) emptyList() else friends.filter { PhoneStore.matches(it, typed) }.take(20)
                }
                FriendList(found, Modifier.weight(1f), if (typed.length < 2) "Tape un numéro, ou un nom avec les lettres des touches." else "Aucun contact.", {}, { PhoneStore.place(ctx, it.number) }) {
                    target = Target(it.name, it.number, emptyList())
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T(
                        if (typed.isEmpty()) " " else PhoneStore.pretty(ctx, typed),
                        Modifier.weight(1f).tap { if (typed.isNotEmpty()) SmsStore.copy(ctx, typed) }, size = 38, lines = 1, align = TextAlign.Center,
                    )
                    if (typed.isNotEmpty()) Box(
                        Modifier.size(48.dp).tap(onLong = { typed = "" }) { typed = typed.dropLast(1) }, contentAlignment = Alignment.Center,
                    ) { Px(R.drawable.ui_erase, Modifier.size(33.dp, 27.dp), "Effacer un chiffre") }
                }
                Pad(onHoldOne = { PhoneStore.voicemail(ctx) }) { typed += it }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Btn("Accueil", Modifier.weight(1f)) { go(Screen.Home) }
            if (tab == PhoneTab.Pad) Btn("Appeler", Modifier.weight(1f), gold = typed.isNotEmpty()) {
                // Champ vide : on rappelle le dernier numéro composé, comme sur un vrai téléphone.
                if (typed.isEmpty()) typed = calls.orEmpty().firstOrNull { it.kind == CallKind.Out }?.number.orEmpty()
                else PhoneStore.place(ctx, typed)
            } else Btn("Composer", Modifier.weight(1f), gold = true) { tab = PhoneTab.Pad }
        }
    }

    target?.let { t ->
        val contact = remember(t) { if (t.number.isEmpty()) null else SmsStore.contact(ctx, t.number) }
        val history = t.calls.take(4).joinToString("\n") { c ->
            "${wordOf(c.kind)}, ${timeOf(c.date)}" + PhoneStore.duration(c.seconds).let { if (it.isEmpty()) "" else ", $it" }
        }
        val number = t.number
        val title = t.name + (if (number.isNotEmpty() && t.name != PhoneStore.pretty(ctx, number)) "\n" + PhoneStore.pretty(ctx, number) else "")
        Menu(
            title,
            listOfNotNull(
                if (number.isNotEmpty()) Choice("Appeler") { PhoneStore.place(ctx, number) } else null,
                if (number.isNotEmpty()) Choice("Écrire un SMS") { write(number, t.name) } else null,
                if (number.isNotEmpty()) Choice("Modifier avant d'appeler") {
                    typed = number
                    tab = PhoneTab.Pad
                } else null,
                when {
                    contact?.lookup != null -> Choice("Fiche du contact") { startSafely(ctx, Intent(Intent.ACTION_VIEW, contact.lookup)) }
                    number.isNotEmpty() -> Choice("Ajouter aux contacts") { addContact(ctx, number) }
                    else -> null
                },
                Choice("Changer le portrait") { SmsPrefs.nextFace(ctx, t.name) },
                if (number.isNotEmpty()) Choice("Copier le numéro") {
                    SmsStore.copy(ctx, number)
                    Toast.makeText(ctx, "Numéro copié", Toast.LENGTH_SHORT).show()
                } else null,
                if (number.isNotEmpty() && SmsStore.isDefault(ctx)) Choice("Bloquer", danger = true) {
                    question = Question("Bloquer ${t.name} ?", "Ses appels et ses messages n'arriveront plus.", "Bloquer") {
                        val ok = SmsStore.block(app, number)
                        Toast.makeText(ctx, if (ok) "${t.name} est bloqué" else "Android a refusé de bloquer ce numéro", Toast.LENGTH_LONG).show()
                    }
                } else null,
                if (t.calls.isNotEmpty()) Choice("Effacer du journal", danger = true) {
                    thread { PhoneStore.delete(app, t.calls) }
                } else null,
            ),
            note = history,
        ) { target = null }
    }
    question?.let { q -> Ask(q) { question = null } }
    becomeDialog()
}

private fun iconOf(k: CallKind) = when (k) {
    CallKind.In -> R.drawable.call_in
    CallKind.Out -> R.drawable.call_out
    CallKind.Missed -> R.drawable.call_missed
}

private fun wordOf(k: CallKind) = when (k) {
    CallKind.In -> "Reçu"
    CallKind.Out -> "Passé"
    CallKind.Missed -> "Manqué"
}

private fun timeOf(date: Long): String {
    val hour = java.text.SimpleDateFormat("HH:mm", java.util.Locale.FRENCH).format(java.util.Date(date))
    val day = whenText(date)
    return if (day == hour) hour else "$day $hour"
}

private fun addContact(ctx: Context, number: String) = startSafely(
    ctx,
    Intent(Intent.ACTION_INSERT_OR_EDIT).setType(ContactsContract.Contacts.CONTENT_ITEM_TYPE)
        .putExtra(ContactsContract.Intents.Insert.PHONE, number),
)

@Composable
private fun FriendList(
    list: List<Friend>, modifier: Modifier, empty: String, onEmpty: () -> Unit, onCall: (Friend) -> Unit, onOpen: (Friend) -> Unit,
) {
    LazyColumn(modifier.fillMaxWidth().window(), contentPadding = PaddingValues(vertical = 6.dp)) {
        if (list.isEmpty()) item { T(empty, Modifier.fillMaxWidth().tap(onClick = onEmpty).padding(16.dp), size = 23, color = Pal.Dim) }
        itemsIndexed(list) { i, f ->
            Row(
                Modifier.enter(i).fillMaxWidth().tap { onOpen(f) }.padding(start = 14.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(13.dp),
            ) {
                Portrait(f.name, listOf(f.number), Sender.Person, 42.dp)
                Column(Modifier.weight(1f)) {
                    T(f.name, size = 24, lines = 1)
                    T(f.number, size = 19, color = Pal.Dim, lines = 1)
                }
                IconBtn(Modifier.size(42.dp), onClick = { onCall(f) }) { Px(R.drawable.ic_appels, Modifier.size(28.dp), "Appeler ${f.name}") }
            }
        }
    }
}

private val KEYS = listOf(
    "1" to "", "2" to "ABC", "3" to "DEF", "4" to "GHI", "5" to "JKL", "6" to "MNO",
    "7" to "PQRS", "8" to "TUV", "9" to "WXYZ", "*" to "", "0" to "+", "#" to "",
)

/** Le pavé de pierre, avec un bruitage par chiffre. */
@Composable
fun Pad(onHoldOne: () -> Unit, onKey: (String) -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val sound = remember { PadSound(ctx.applicationContext) }
    DisposableEffect(Unit) { onDispose { sound.release() } }
    fun press(key: String) {
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        sound.play(key)
        onKey(key)
    }
    Column(verticalArrangement = Arrangement.spacedBy(13.dp)) {
        KEYS.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(15.dp)) {
                row.forEach { (key, letters) ->
                    Column(
                        Modifier.weight(1f).height(54.dp).relief().tap(
                            onLong = if (key == "0") ({ onKey("+") }) else if (key == "1") onHoldOne else null,
                        ) { press(key) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        T(key, size = 31, lines = 1)
                        if (letters.isNotEmpty()) T(letters, size = 15, color = Pal.Dim, lines = 1)
                    }
                }
            }
        }
    }
}
