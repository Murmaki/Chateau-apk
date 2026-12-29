package fr.gael.chateau

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.provider.ContactsContract
import android.telephony.SmsMessage
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun toast(ctx: Context, text: String) = Toast.makeText(ctx, text, Toast.LENGTH_LONG).show()

private fun dial(ctx: Context, address: String) = PhoneStore.place(ctx, address)

// ---------------------------------------------------------------- Portraits

private val photos = ConcurrentHashMap<Uri, ImageBitmap>()

/** Une boutique pour les pubs, une clé pour les codes, la photo du contact pixelisée, ou un petit portrait. */
@Composable
fun Portrait(name: String, addresses: List<String>, sender: Sender, box: Dp) {
    val ctx = LocalContext.current
    val version = SmsStore.version
    val face = remember(name, version) { SmsPrefs.face(ctx, name) }
    val photo by produceState<ImageBitmap?>(null, name, version) {
        value = withContext(Dispatchers.IO) {
            val uri = addresses.singleOrNull()?.let { SmsStore.contact(ctx, it).photo }
            if (uri == null) null
            else photos[uri] ?: Mms.thumbnail(ctx, uri, 48)?.let { bitmap -> Apps.pixelate { bitmap } }?.also { photos[uri] = it }
        }
    }
    val inside = Modifier.size(box * 0.86f)
    Box(Modifier.size(box).relief(), contentAlignment = Alignment.Center) {
        val pic = photo
        when {
            face >= 0 -> Px(FACES[face], inside)
            sender == Sender.Code -> Px(R.drawable.ic_cle, inside)
            sender == Sender.Shop -> Px(R.drawable.ic_boutique, inside)
            pic != null -> PxBitmap(pic, inside)
            else -> Px(faceOf(name), inside)
        }
    }
}

// ---------------------------------------------------------------- Menus

class Choice(val label: String, val danger: Boolean = false, val run: () -> Unit)

class Question(val title: String, val text: String, val yes: String, val run: () -> Unit)

@Composable
private fun Sheet(onClose: () -> Unit, content: @Composable () -> Unit) {
    BackHandler(onBack = onClose)
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().background(Color(0xB3070A18)).tap(onClick = onClose))
        Column(
            Modifier.align(Alignment.Center).windowInsetsPadding(WindowInsets.systemBars).padding(horizontal = 30.dp)
                .fillMaxWidth().block().unfold(Unit).window().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) { content() }
    }
}

@Composable
fun Menu(title: String, choices: List<Choice>, note: String = "", onClose: () -> Unit) {
    Sheet(onClose) {
        T(title, size = 27, color = Pal.GoldHi, lines = 3)
        if (note.isNotEmpty()) T(note, size = 20, color = Pal.Dim)
        Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
            choices.forEach { c ->
                T(
                    c.label,
                    Modifier.fillMaxWidth().tap {
                        onClose()
                        c.run()
                    }.padding(vertical = 11.dp),
                    size = 24, color = if (c.danger) Color(0xFFFF8A94) else Pal.Text, lines = 1,
                )
            }
        }
    }
}

@Composable
fun Ask(q: Question, onClose: () -> Unit) {
    Sheet(onClose) {
        T(q.title, size = 28, color = Pal.GoldHi)
        T(q.text, size = 23)
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Btn("Non", Modifier.weight(1f), onClick = onClose)
            Btn(q.yes, Modifier.weight(1f), gold = true) {
                onClose()
                q.run()
            }
        }
    }
}

/** Android refuse parfois sans rien afficher : on explique quoi faire au lieu de laisser croire que rien ne se passe. */
@Composable
fun RoleRefused(what: String, onClose: () -> Unit) {
    val ctx = LocalContext.current
    Menu(
        "Android n'a pas accepté",
        listOf(
            Choice("1. Ouvrir la fiche") { Apps.info(ctx, ctx.packageName) },
            Choice("2. Choisir à la main") { startSafely(ctx, Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) },
            Choice("Plus tard") {},
        ),
        note = "Si tu as touché Annuler, recommence simplement. Sinon : dans la fiche, touche les trois points en haut à droite, puis " +
            "« Autoriser les paramètres restreints ». Reviens ici et choisis à la main : $what, puis Château.",
        onClose = onClose,
    )
}

/** Demande à Android de faire de Château l'appli SMS, après avoir dit ce que ça change. */
@Composable
fun rememberBecomeSms(): Pair<() -> Unit, @Composable () -> Unit> {
    val ctx = LocalContext.current
    var ask by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf(false) }
    val alerts = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val role = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        SmsStore.permissionsChanged()
        SmsStore.observe(ctx)
        if (SmsStore.isDefault(ctx)) {
            SmsNotifs.prepare(ctx)
            if (Build.VERSION.SDK_INT >= 33) alerts.launch("android.permission.POST_NOTIFICATIONS")
        } else refused = true
    }
    val start: () -> Unit = {
        val intent = SmsStore.askDefault(ctx)
        if (intent == null) toast(ctx, "Ce téléphone ne permet pas de changer d'appli SMS")
        else runCatching { role.launch(intent) }.onFailure { refused = true }
    }
    val dialog: @Composable () -> Unit = {
        if (ask) Ask(
            Question(
                "Château, ton appli SMS ?",
                "Tes SMS et tes photos arriveront ici, et tu pourras supprimer, bloquer et répondre depuis la notification. " +
                    "Tes anciens messages restent. Attention : les discussions RCS (« chat ») de Google Messages ne passent pas par ici. " +
                    "Tu peux revenir en arrière quand tu veux dans les réglages Android.",
                "Oui", start,
            ),
        ) { ask = false }
        if (refused) RoleRefused("Appli SMS") { refused = false }
    }
    return Pair({ ask = true }, dialog)
}

// ---------------------------------------------------------------- Liste

private enum class Tab(val label: String) { All("Tous"), People("Proches"), Shops("Pros"), Unread("Non lus") }

@Composable
fun MessagesScreen(resumes: Int, go: Go) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val version = SmsStore.version
    val canRead = remember(resumes, version) { SmsStore.canRead(ctx) }
    val isDefault = remember(resumes, version) { SmsStore.isDefault(ctx) }
    val list by produceState<List<Conversation>?>(null, version, resumes) {
        value = withContext(Dispatchers.IO) { SmsStore.conversations(ctx.applicationContext) }
    }
    var tab by remember { mutableStateOf(Tab.All) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf<Conversation?>(null) }
    var general by remember { mutableStateOf(false) }
    var question by remember { mutableStateOf<Question?>(null) }
    val (become, becomeDialog) = rememberBecomeSms()

    val all = list.orEmpty()
    val unread = all.count { it.unread }
    val key = flat(query.trim())
    val shown = all.filter { c ->
        when (tab) {
            Tab.All -> true
            Tab.People -> c.sender == Sender.Person
            Tab.Shops -> c.sender != Sender.Person
            Tab.Unread -> c.unread
        } && (key.isEmpty() || flat(c.name).contains(key) || c.addresses.any { it.contains(key) })
    }
    val found by produceState(emptyList<Found>(), query, version) {
        if (query.trim().length < 2) {
            value = emptyList()
        } else {
            delay(200)
            value = withContext(Dispatchers.IO) { SmsStore.search(ctx.applicationContext, query) }
        }
    }
    BackHandler(enabled = searching) {
        searching = false
        query = ""
    }

    Column(
        Modifier.fillMaxSize().wall().block().windowInsetsPadding(WindowInsets.systemBars).imePadding()
            .padding(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(17.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            T("SMS", size = 46, lines = 1)
            T(
                when (unread) { 0 -> ""; 1 -> "1 non lu"; else -> "$unread non lus" },
                Modifier.weight(1f), color = Pal.GoldHi, lines = 1, align = TextAlign.End,
            )
            IconBtn(Modifier.size(42.dp), gold = searching, onClick = { searching = !searching; query = "" }) {
                Px(R.drawable.ic_loupe, Modifier.size(24.dp), "Chercher")
            }
            IconBtn(Modifier.size(42.dp), onClick = { general = true }) { Px(R.drawable.ic_menu, Modifier.size(24.dp), "Options des SMS") }
        }
        if (searching) Field(query, "Nom, numéro ou mot", Modifier.fillMaxWidth(), action = ImeAction.Search) { query = it }
        else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Tab.values().forEach { t -> Btn(t.label, Modifier.weight(1f), gold = tab == t, size = 21, height = 42.dp) { tab = t } }
        }
        if (canRead && !isDefault) Row(
            Modifier.fillMaxWidth().relief(gold = true).tap(onClick = become).padding(horizontal = 14.dp, vertical = 10.dp),
        ) { T("Fais de Château ta vraie appli SMS. Touche ici.", color = Pal.OnGold, size = 23) }

        if (!canRead) {
            T(
                "Je n'ai pas encore le droit de lire tes SMS. Touche ici pour régler ça.",
                Modifier.fillMaxWidth().window().tap { go(Screen.Setup) }.padding(20.dp), size = 24,
            )
            Spacer(Modifier.weight(1f))
        } else LazyColumn(Modifier.weight(1f).fillMaxWidth().window(), contentPadding = PaddingValues(vertical = 8.dp)) {
            if (list != null && shown.isEmpty() && found.isEmpty()) item {
                T(
                    if (key.isNotEmpty()) "Rien trouvé." else if (tab == Tab.Unread) "Tout est lu. Le château dort." else "Aucun message ici.",
                    Modifier.padding(16.dp), size = 24,
                )
            }
            itemsIndexed(shown, key = { _, c -> "c${c.thread}" }) { i, c ->
                Row(
                    Modifier.animateItem().enter(i).fillMaxWidth().background(if (c.unread) Color(0xFF2A3876) else Color.Transparent)
                        .tap(onLong = { menu = c }) { go(Screen.Thread(c.thread, c.address, c.name)) }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Portrait(c.name, c.addresses, c.sender, 54.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            T(c.name, Modifier.weight(1f), size = 26, color = if (c.unread) Pal.GoldHi else Pal.Text, lines = 1)
                            if (c.pinned) Px(R.drawable.ic_epingle, Modifier.size(18.dp), "Épinglée")
                            T(whenText(c.date), color = if (c.unread) Pal.GoldHi else Pal.Dim, lines = 1)
                        }
                        val draft = remember(c.thread, version) { SmsPrefs.draft(ctx, c.thread) }
                        val code = if (c.unread && !c.mine) SmsStore.codeIn(c.last) else null
                        if (code != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            T(c.last, Modifier.weight(1f), lines = 1)
                            T(
                                "Copier $code",
                                Modifier.relief(gold = true).tap {
                                    SmsStore.copy(ctx, code, secret = true)
                                    toast(ctx, "Code copié")
                                }.padding(horizontal = 9.dp, vertical = 5.dp),
                                size = 20, color = Pal.OnGold, lines = 1,
                            )
                        } else T(
                            if (draft.isNotEmpty()) "Brouillon : $draft" else if (c.mine) "Vous : ${c.last}" else c.last,
                            color = if (draft.isNotEmpty()) Pal.Gold else if (c.unread) Pal.Text else Pal.Dim, lines = 1,
                        )
                    }
                }
            }
            if (found.isNotEmpty()) item(key = "titre") {
                T("Dans les messages", Modifier.padding(start = 14.dp, top = 16.dp, bottom = 4.dp), color = Pal.GoldHi)
            }
            itemsIndexed(found, key = { i, _ -> "f$i" }) { _, f ->
                Column(
                    Modifier.fillMaxWidth().tap { go(Screen.Thread(f.thread, f.address, f.name)) }.padding(horizontal = 14.dp, vertical = 9.dp),
                ) {
                    Row {
                        T(f.name, Modifier.weight(1f), size = 24, lines = 1)
                        T(whenText(f.date), color = Pal.Dim, lines = 1)
                    }
                    T(around(f.body, query.trim()), color = Pal.Dim, lines = 2)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Btn("Accueil", Modifier.weight(1f)) { go(Screen.Home) }
            Btn("Nouveau SMS", Modifier.weight(1f), gold = true) { go(Screen.Compose("")) }
        }
    }

    menu?.let { c ->
        val contact = remember(c.thread) { c.addresses.singleOrNull()?.let { SmsStore.contact(ctx, it) } }
        Menu(
            c.name,
            conversationChoices(ctx, c.thread, c.name, c.addresses, contact, c.pinned, c.muted, isDefault, become, { question = it }) { },
        ) { menu = null }
    }
    if (general) Menu(
        "Tes SMS",
        listOfNotNull(
            Choice("Tout marquer comme lu") { scope.launch(Dispatchers.IO) { SmsStore.markAllSeen(ctx.applicationContext) } },
            if (!isDefault) Choice("Château comme appli SMS", run = become) else null,
            if (isDefault) Choice("Son et vibration des SMS") {
                SmsNotifs.prepare(ctx)
                startSafely(
                    ctx,
                    Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ctx.packageName),
                )
            } else null,
            if (isDefault) Choice("Numéros bloqués") {
                ctx.getSystemService(android.telecom.TelecomManager::class.java)?.createManageBlockedNumbersIntent()?.let { startSafely(ctx, it) }
            } else null,
            Choice("Options de Château") { go(Screen.Setup) },
        ),
    ) { general = false }
    question?.let { q -> Ask(q) { question = null } }
    becomeDialog()
}

/** Un extrait autour du mot cherché. */
private fun around(body: String, word: String): String {
    val at = body.indexOf(word, ignoreCase = true)
    return if (at > 30) "…" + body.substring(at - 25) else body
}

private fun conversationChoices(
    ctx: Context,
    thread: Long,
    name: String,
    addresses: List<String>,
    contact: Contact?,
    pinned: Boolean,
    muted: Boolean,
    isDefault: Boolean,
    become: () -> Unit,
    ask: (Question) -> Unit,
    onGone: () -> Unit,
): List<Choice> {
    val app = ctx.applicationContext
    val number = addresses.singleOrNull()?.takeIf { a -> a.none { it.isLetter() } }
    val block: () -> Unit = {
        ask(
            Question("Bloquer $name ?", "Ses appels et ses messages n'arriveront plus. Tu pourras le débloquer dans « Numéros bloqués ».", "Bloquer") {
                toast(ctx, if (number != null && SmsStore.block(app, number)) "$name est bloqué" else "Android a refusé de bloquer ce numéro")
            },
        )
    }
    val erase: () -> Unit = {
        ask(
            Question("Supprimer ?", "Toute la conversation avec $name sera effacée du téléphone. Impossible de revenir en arrière.", "Supprimer") {
                kotlin.concurrent.thread { SmsStore.deleteThread(app, thread) }
                onGone()
            },
        )
    }
    return listOfNotNull(
        number?.let { n -> Choice("Appeler") { dial(ctx, n) } },
        Choice(if (pinned) "Ne plus épingler" else "Épingler en haut") { SmsPrefs.togglePin(ctx, thread) },
        Choice("Marquer comme lu") {
            kotlin.concurrent.thread {
                SmsStore.markSeen(app, thread)
                SmsStore.changed()
            }
        },
        Choice(if (muted) "Remettre le son" else "Rendre muet") { SmsPrefs.toggleMute(ctx, thread) },
        Choice("Changer le portrait") { SmsPrefs.nextFace(ctx, name) },
        when {
            contact?.lookup != null -> Choice("Fiche du contact") { startSafely(ctx, Intent(Intent.ACTION_VIEW, contact.lookup)) }
            number != null -> Choice("Ajouter aux contacts") {
                startSafely(
                    ctx,
                    Intent(Intent.ACTION_INSERT_OR_EDIT).setType(ContactsContract.Contacts.CONTENT_ITEM_TYPE)
                        .putExtra(ContactsContract.Intents.Insert.PHONE, number),
                )
            }
            else -> null
        },
        number?.let { n ->
            Choice("Copier le numéro") {
                SmsStore.copy(ctx, n)
                toast(ctx, "Numéro copié")
            }
        },
        // Android réserve ces deux-là à l'appli SMS par défaut.
        number?.let { Choice("Bloquer", danger = true, run = if (isDefault) block else become) },
        Choice("Supprimer la conversation", danger = true, run = if (isDefault) erase else become),
    )
}

// ---------------------------------------------------------------- Nouveau message

@Composable
fun ComposeScreen(screen: Screen.Compose, go: Go) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    val list by produceState(emptyList<Pair<String, String>>(), query) {
        value = withContext(Dispatchers.IO) { SmsStore.searchContacts(ctx.applicationContext, query) }
    }
    val typed = query.trim().takeIf { q -> q.count { it.isDigit() } >= 3 && q.all { it.isDigit() || it in " +.-()#*" } }

    fun open(to: List<Pair<String, String>>) {
        scope.launch {
            val addresses = to.map { p -> p.second.filter { it.isDigit() || it in "+*#" } }.distinct()
            val next = withContext(Dispatchers.IO) {
                val thread = SmsStore.threadFor(ctx.applicationContext, addresses)
                if (screen.text.isNotEmpty()) SmsPrefs.setDraft(ctx, thread, screen.text)
                Screen.Thread(thread, addresses.joinToString(";"), SmsStore.nameOf(ctx, addresses))
            }
            go(next)
        }
    }

    Column(
        Modifier.fillMaxSize().wall().block().windowInsetsPadding(WindowInsets.systemBars).imePadding()
            .padding(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(17.dp),
    ) {
        T(if (screen.text.isEmpty()) "Nouveau SMS" else "Envoyer à", size = 42, lines = 1)
        Field(query, "Nom ou numéro", Modifier.fillMaxWidth()) { query = it }
        if (picked.isNotEmpty()) T(
            "À : " + picked.joinToString(", ") { it.first },
            Modifier.fillMaxWidth().relief().tap { picked = picked.dropLast(1) }.padding(horizontal = 12.dp, vertical = 8.dp),
            color = Pal.GoldHi, lines = 2,
        ) else T("Appui long sur un nom pour écrire à plusieurs personnes.", color = Pal.Dim, size = 20)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().window(), contentPadding = PaddingValues(vertical = 6.dp)) {
            if (typed != null) item {
                T("Écrire au $typed", Modifier.fillMaxWidth().tap { open(picked + (typed to typed)) }.padding(16.dp), size = 25, color = Pal.GoldHi, lines = 1)
            }
            itemsIndexed(list) { i, c ->
                val on = c in picked
                val flip: () -> Unit = { picked = if (on) picked - c else picked + c }
                Row(
                    Modifier.enter(i).fillMaxWidth().background(if (on) Pal.Pick else Color.Transparent)
                        .tap(onLong = flip) { if (picked.isEmpty()) open(listOf(c)) else flip() }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Portrait(c.first, listOf(c.second), Sender.Person, 44.dp)
                    Column(Modifier.weight(1f)) {
                        T(c.first, size = 25, lines = 1)
                        T(c.second, size = 20, color = Pal.Dim, lines = 1)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Btn("Annuler", Modifier.weight(1f)) { go(Screen.Messages) }
            if (picked.isNotEmpty()) {
                Btn(if (picked.size > 1) "Écrire aux ${picked.size}" else "Écrire", Modifier.weight(1f), gold = true) { open(picked) }
            }
        }
    }
}

// ---------------------------------------------------------------- Conversation

private fun dayText(time: Long): String {
    val day = when {
        DateUtils.isToday(time) -> "Aujourd'hui"
        DateUtils.isToday(time + DateUtils.DAY_IN_MILLIS) -> "Hier"
        System.currentTimeMillis() - time < 330 * DateUtils.DAY_IN_MILLIS -> SimpleDateFormat("EEEE d MMMM", Locale.FRENCH).format(Date(time))
        else -> SimpleDateFormat("d MMMM yyyy", Locale.FRENCH).format(Date(time))
    }
    return day.replaceFirstChar { it.uppercase(Locale.FRENCH) }
}

private fun dayOf(time: Long) = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(time))
private fun hour(time: Long) = SimpleDateFormat("HH:mm", Locale.FRENCH).format(Date(time))

private val LINK = Regex(
    "(?:https?://|www\\.)[^\\s<>\"]+" +
        "|\\b[a-zA-Z0-9-]+(?:\\.[a-zA-Z0-9-]+)*\\.(?:fr|com|net|org|io|co|eu|be|ch|info|me|ly|link|app|shop|page)\\b(?:/[^\\s<>\"]*)?" +
        "|(?<!\\d)(?:\\+33|0)[1-9](?:[ .-]?\\d{2}){4}(?!\\d)",
)

private fun isPhone(link: String) = link.none { it.isLetter() } && link.count { it.isDigit() } >= 9

/** Le texte, avec ses liens et ses numéros touchables. */
private fun linked(text: String, color: Color, onLink: (String) -> Unit): AnnotatedString = buildAnnotatedString {
    var at = 0
    LINK.findAll(text).forEach { m ->
        val value = m.value.trimEnd('.', ',', ')', '!', '?', ';', ':')
        append(text.substring(at, m.range.first))
        val style = TextLinkStyles(SpanStyle(color = color, textDecoration = TextDecoration.Underline))
        withLink(LinkAnnotation.Clickable("lien", style) { onLink(value) }) { append(value) }
        at = m.range.first + value.length
    }
    append(text.substring(at))
}

@Composable
private fun Photo(uri: Uri, onLong: () -> Unit, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val image by produceState<ImageBitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) { Mms.thumbnail(ctx, uri, 700)?.asImageBitmap() }
    }
    Box(Modifier.window().tap(onLong = onLong, onClick = onClick), contentAlignment = Alignment.Center) {
        val i = image
        if (i == null) T("Photo...", Modifier.padding(40.dp), color = Pal.Dim)
        else Image(i, "Photo", Modifier.widthIn(max = 240.dp).heightIn(max = 300.dp), contentScale = ContentScale.Fit)
    }
}

@Composable
private fun Bubble(m: Sms, onLong: () -> Unit, onTap: () -> Unit, onLink: (String) -> Unit) {
    val text = when {
        m.status == Status.ToDownload -> "Photo à télécharger. Touche pour réessayer."
        m.body.isNotEmpty() -> m.body
        m.other != null -> "${m.other} : à ouvrir avec une autre appli SMS"
        m.photos.isEmpty() -> "Message vide"
        else -> return
    }
    // Un ou deux emojis seuls s'affichent en grand, sans bulle.
    val big = m.body.isNotEmpty() && m.body.length <= 8 && m.body.none { it.isLetterOrDigit() || it.code in 33..126 }
    if (big) {
        T(text, Modifier.tap(onLong = onLong, onClick = onTap), size = 52)
        return
    }
    val frame = if (m.mine) Modifier.widthIn(max = 280.dp).relief(gold = true) else Modifier.widthIn(max = 280.dp).window()
    BasicText(
        remember(text, m.mine) { linked(text, if (m.mine) Pal.OnGold else Pal.GoldHi, onLink) },
        frame.tap(onLong = onLong, onClick = onTap).padding(horizontal = 14.dp, vertical = 10.dp),
        TextStyle(color = if (m.mine) Pal.OnGold else Pal.Text, fontFamily = Jersey, fontSize = 24.sp, lineHeight = 1.1.em),
    )
}

@Composable
fun ThreadScreen(thread: Screen.Thread, resumes: Int, onScreen: Boolean, go: Go) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext
    val scope = rememberCoroutineScope()
    val version = SmsStore.version
    val addresses = remember(thread) { thread.address.split(';').filter { it.isNotBlank() } }
    var draft by remember(thread.id) { mutableStateOf(SmsPrefs.draft(ctx, thread.id)) }
    var photo by remember(thread.id) { mutableStateOf<Uri?>(null) }
    var busy by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf<Sms?>(null) }
    var question by remember { mutableStateOf<Question?>(null) }
    var viewing by remember { mutableStateOf<Uri?>(null) }
    val (become, becomeDialog) = rememberBecomeSms()
    val isDefault = remember(resumes, version) { SmsStore.isDefault(ctx) }
    val contact by produceState<Contact?>(null, thread, resumes) {
        value = withContext(Dispatchers.IO) { addresses.singleOrNull()?.let { SmsStore.contact(app, it) } }
    }
    val list by produceState(emptyList<Sms>(), thread.id, version) {
        value = withContext(Dispatchers.IO) { SmsStore.messages(app, thread.id, addresses.singleOrNull()) }
    }
    val newest = list.firstOrNull()?.key
    LaunchedEffect(newest, onScreen) {
        if (onScreen) withContext(Dispatchers.IO) { SmsStore.markSeen(app, thread.id) }
    }
    DisposableEffect(thread.id, onScreen) {
        SmsStore.openThread = if (onScreen) thread.id else 0L
        onDispose { SmsStore.openThread = 0L }
    }
    val lastDraft by rememberUpdatedState(draft)
    DisposableEffect(thread.id, onScreen) { onDispose { SmsPrefs.setDraft(ctx, thread.id, lastDraft) } }
    val state = rememberLazyListState()
    LaunchedEffect(newest) { if (newest != null) state.animateScrollToItem(0) }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) photo = uri }
    val canReply = SmsStore.canReply(addresses)
    val received = list.firstOrNull { !it.mine }?.body.orEmpty()
    val sender = SmsStore.senderOf(addresses, received)
    val stop = if (sender == Sender.Shop) SmsStore.stopNumber(received) else null

    val sendMms: (String, Uri?) -> Unit = { text, pic ->
        busy = true
        scope.launch {
            val error = withContext(Dispatchers.IO) { Mms.send(app, addresses, text, pic) }
            busy = false
            if (error == null) {
                draft = ""
                photo = null
            } else toast(ctx, error)
        }
    }
    val view = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { Outbox.prepareSound(app) } }
    val send: () -> Unit = {
        val text = draft.trim()
        val pic = photo
        when {
            busy || (text.isEmpty() && pic == null) -> Unit
            (pic != null || addresses.size > 1) && !isDefault -> become()
            pic != null || addresses.size > 1 -> sendMms(text, pic)
            !SmsStore.has(app, android.Manifest.permission.SEND_SMS) -> toast(ctx, "SMS non envoyé : vérifie l'autorisation dans Options")
            else -> {
                Outbox.send(app, thread.id, addresses.first(), text)
                Outbox.playSound(app)
                view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                draft = ""
            }
        }
    }
    val openLink: (String) -> Unit = { link ->
        if (isPhone(link)) dial(ctx, link.filter { it.isDigit() || it == '+' })
        else {
            val url = if (link.startsWith("http", ignoreCase = true)) link else "https://$link"
            // Les faux messages « colis » ou « banque » passent par des liens : on montre toujours où il mène.
            val warning = if (contact?.lookup != null) ""
            else "\n\nTu n'as pas cet expéditeur dans tes contacts. Ne donne jamais un code ou ta carte bancaire après un lien reçu par SMS."
            question = Question("Ouvrir ce lien ?", "Il mène vers :\n${Uri.parse(url).host ?: link}$warning", "Ouvrir") {
                startSafely(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
        }
    }
    val retry: (Sms) -> Unit = { m ->
        scope.launch {
            val ok = withContext(Dispatchers.IO) { SmsStore.isDefault(app) && Mms.retryDownload(app, m) }
            toast(ctx, if (ok) "Téléchargement..." else "Impossible de télécharger cette photo")
        }
    }

    Column(Modifier.fillMaxSize().wall()) {
        Row(
            Modifier.fillMaxWidth().background(Pal.Win).windowInsetsPadding(WindowInsets.systemBars.onlyTop())
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(13.dp),
        ) {
            IconBtn(Modifier.size(42.dp), onClick = { go(Screen.Messages) }) { Px(R.drawable.ui_back, Modifier.size(18.dp, 21.dp), "Retour") }
            Portrait(thread.name, addresses, sender, 48.dp)
            T(thread.name, Modifier.weight(1f), size = 31, lines = 1)
            if (canReply && addresses.size == 1 && sender == Sender.Person) {
                IconBtn(Modifier.size(42.dp), onClick = { dial(ctx, addresses[0]) }) { Px(R.drawable.ic_appels, Modifier.size(28.dp), "Appeler") }
            }
            IconBtn(Modifier.size(42.dp), onClick = { menu = true }) { Px(R.drawable.ic_menu, Modifier.size(24.dp), "Options") }
        }
        Box(Modifier.fillMaxWidth().height(3.dp).background(Pal.Frame))

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            state = state,
            reverseLayout = true,
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(list, key = { _, m -> m.key }) { i, m ->
                val newer = list.getOrNull(i - 1)
                val older = list.getOrNull(i + 1)
                val fresh = m.mine && m.id < 0 && System.currentTimeMillis() - m.date < 1_500
                Column(Modifier.shoot(fresh).fillMaxWidth(), horizontalAlignment = if (m.mine) Alignment.End else Alignment.Start) {
                    if (older == null || dayOf(older.date) != dayOf(m.date)) {
                        T(dayText(m.date), Modifier.fillMaxWidth().padding(vertical = 10.dp), size = 20, color = Pal.GoldHi, align = TextAlign.Center)
                    }
                    if (addresses.size > 1 && !m.mine && m.from != null) {
                        T(SmsStore.contact(ctx, m.from).name, Modifier.padding(bottom = 6.dp), size = 19, color = Pal.GoldHi, lines = 1)
                    }
                    m.photos.forEach { p ->
                        Photo(p, onLong = { held = m }) { viewing = p }
                        Spacer(Modifier.height(9.dp))
                    }
                    Bubble(
                        m, onLong = { held = m },
                        onTap = { if (m.status == Status.ToDownload) retry(m) else if (m.status == Status.Failed) held = m }, onLink = openLink,
                    )
                    val code = if (m.mine) null else SmsStore.codeIn(m.body)
                    if (code != null) Btn("Copier $code", Modifier.padding(top = 14.dp).width(190.dp), gold = true, size = 22, height = 42.dp) {
                        SmsStore.copy(ctx, code, secret = true)
                        toast(ctx, "Code copié")
                    }
                    // L'heure seulement à la fin d'une suite de messages rapprochés.
                    if (newer == null || newer.mine != m.mine || newer.date - m.date > 300_000 || m.status != Status.Done) T(
                        when (m.status) {
                            Status.Failed -> "Non envoyé, touche pour réessayer"
                            Status.Sending -> "Envoi..."
                            else -> if (m.mine && list.firstOrNull { it.mine } === m) "Envoyé, ${hour(m.date)}" else hour(m.date)
                        },
                        Modifier.padding(top = 7.dp, bottom = 4.dp), size = 18, color = if (m.status == Status.Failed) Pal.GoldHi else Pal.Dim,
                    )
                }
            }
        }

        Column(
            Modifier.fillMaxWidth().background(Pal.SlotLo).windowInsetsPadding(WindowInsets.systemBars.onlyBottom()).imePadding()
                .padding(start = 20.dp, end = 20.dp, top = 15.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(15.dp),
        ) {
            if (stop != null) Btn("Ne plus recevoir ces pubs", Modifier.fillMaxWidth(), size = 22, height = 42.dp) {
                question = Question("Envoyer STOP ?", "Un SMS « STOP » part au $stop. C'est en général gratuit, et la marque doit arrêter ses messages.", "Envoyer") {
                    toast(ctx, if (SmsStore.send(app, stop, "STOP")) "STOP envoyé au $stop" else "STOP non envoyé")
                }
            }
            if (!canReply) T("Cet expéditeur n'accepte pas de réponse.", color = Pal.Dim)
            else {
                if (draft.isEmpty() && photo == null && sender == Sender.Person) Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    listOf("Dans 10 min", "J'arrive !", "Je t'appelle").forEach { q -> Btn(q, Modifier.weight(1f), size = 21, height = 42.dp) { draft = q } }
                }
                photo?.let { p ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        val small by produceState<ImageBitmap?>(null, p) {
                            value = withContext(Dispatchers.IO) { Mms.thumbnail(app, p, 160)?.asImageBitmap() }
                        }
                        small?.let { Image(it, "Photo à envoyer", Modifier.window().size(64.dp), contentScale = ContentScale.Crop) }
                        T(if (busy) "Préparation..." else "Photo prête à partir", Modifier.weight(1f).padding(start = 4.dp), color = Pal.GoldHi)
                        IconBtn(Modifier.size(40.dp), onClick = { photo = null }) { Px(R.drawable.ui_close, Modifier.size(18.dp), "Retirer la photo") }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconBtn(
                        Modifier.size(48.dp),
                        onClick = { if (isDefault) pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) else become() },
                    ) { Px(R.drawable.ic_photo, Modifier.size(34.dp), "Joindre une photo") }
                    Field(draft, if (addresses.size > 1) "Écrire au groupe" else "Écrire un SMS", Modifier.weight(1f), single = false) { draft = it }
                    IconBtn(Modifier.size(50.dp), gold = true, onClick = send) { Px(R.drawable.ui_send, Modifier.size(27.dp), "Envoyer") }
                }
                val count = remember(draft) { if (draft.length < 50) null else SmsMessage.calculateLength(draft, false) }
                if (count != null && photo == null && addresses.size == 1 && (count[0] > 1 || count[2] < 20)) {
                    T(if (count[0] > 1) "${count[0]} SMS, encore ${count[2]} caractères" else "Encore ${count[2]} caractères", size = 18, color = Pal.Dim)
                }
            }
        }
    }

    if (menu) {
        val id = thread.id.toString()
        Menu(
            thread.name,
            conversationChoices(
                ctx, thread.id, thread.name, addresses, contact, id in SmsPrefs.pinned(ctx), id in SmsPrefs.muted(ctx), isDefault, become, { question = it },
            ) {
                draft = ""
                go(Screen.Messages)
            },
        ) { menu = false }
    }
    held?.let { m ->
        val again: () -> Unit = {
            scope.launch {
                val error = withContext(Dispatchers.IO) {
                    val problem = when {
                        m.mms -> Mms.send(app, addresses, m.body, m.photos.firstOrNull())
                        else -> {
                            Outbox.send(app, thread.id, addresses.first(), m.body)
                            null
                        }
                    }
                    if (problem == null) SmsStore.delete(app, m)
                    problem
                }
                if (error != null) toast(ctx, error)
            }
        }
        val erase: () -> Unit = {
            question = Question("Supprimer ce message ?", "Il sera effacé de ton téléphone, pas de celui de l'autre personne.", "Supprimer") {
                kotlin.concurrent.thread { SmsStore.delete(app, m) }
            }
        }
        val hasText = m.body.isNotEmpty()
        Menu(
            dayText(m.date) + ", " + hour(m.date),
            listOfNotNull(
                if (m.status == Status.Failed) Choice("Renvoyer", run = again) else null,
                if (hasText) Choice("Copier le texte") {
                    SmsStore.copy(ctx, m.body)
                    toast(ctx, "Texte copié")
                } else null,
                if (hasText) Choice("Transférer") { go(Screen.Compose(m.body)) } else null,
                if (hasText) Choice("Partager ailleurs") {
                    startSafely(ctx, Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, m.body), null))
                } else null,
                m.photos.firstOrNull()?.let { p -> Choice("Enregistrer la photo") { scope.launch { savePhoto(ctx, p) } } },
                Choice("Supprimer ce message", danger = true, run = if (isDefault) erase else become),
            ),
        ) { held = null }
    }
    question?.let { q -> Ask(q) { question = null } }
    viewing?.let { p ->
        BackHandler { viewing = null }
        val image by produceState<ImageBitmap?>(null, p) {
            value = withContext(Dispatchers.IO) { Mms.thumbnail(app, p, 1600)?.asImageBitmap() }
        }
        Column(
            Modifier.fillMaxSize().background(Color(0xFF070A18)).block().windowInsetsPadding(WindowInsets.systemBars).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                image?.let { Image(it, "Photo", Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Btn("Fermer", Modifier.weight(1f)) { viewing = null }
                Btn("Enregistrer", Modifier.weight(1f), gold = true) { scope.launch { savePhoto(ctx, p) } }
            }
        }
    }
    becomeDialog()
}

private suspend fun savePhoto(ctx: Context, uri: Uri) {
    val ok = withContext(Dispatchers.IO) { Mms.save(ctx.applicationContext, uri) }
    toast(ctx, if (ok) "Photo enregistrée dans la galerie" else "Photo non enregistrée")
}
