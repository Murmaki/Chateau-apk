package fr.gael.chateau

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Home : Screen
    data object Notifications : Screen
    data object Messages : Screen
    data class Thread(val id: Long, val address: String, val name: String) : Screen
    data object Phone : Screen
    data class Compose(val text: String) : Screen
    data class Inventory(val kind: Kind?) : Screen
    data object Setup : Screen
}

class MainActivity : ComponentActivity() {
    private var screen by mutableStateOf<Screen>(Screen.Home)

    /** Augmente à chaque retour sur le launcher, pour revérifier les autorisations. */
    private var resumes by mutableIntStateOf(0)
    private var loading: Job? = null

    /** L'accueil est onScreen : les animations tournent seulement dans ce cas. */
    private var onScreen by mutableStateOf(false)
    private var gate by mutableStateOf(GateState.Open)
    private var front = false
    private var leftAt = 0L
    private val main = Handler(Looper.getMainLooper())

    private val screenEvents = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    // L'écran s'éteint juste après la mise en pause : on tolère un petit délai.
                    // Écran déjà rallumé : l'annonce arrive trop tard, on laisse ouvert.
                    val interactive = getSystemService(PowerManager::class.java)?.isInteractive == true
                    val wasHere = front || SystemClock.uptimeMillis() - leftAt < 2_000
                    if (wasHere && !interactive && screen == Screen.Home && Motion.allowed(this@MainActivity)) gate = GateState.Closed
                }
                Intent.ACTION_USER_PRESENT -> {
                    raiseGate()
                    // Le téléphone s'est ouvert sur une autre appli : pas de herse au retour.
                    main.postDelayed({ if (!front && gate != GateState.Open) gate = GateState.Open }, 1_000)
                }
            }
        }
    }

    private fun unlocked() = getSystemService(PowerManager::class.java)?.isInteractive == true &&
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true

    /** Lève la herse dès que le téléphone est ouvert. Les annonces d'Android arrivent parfois trop tôt ou trop tard : on revérifie. */
    private val raise = object : Runnable {
        override fun run() {
            main.removeCallbacks(this)
            if (gate != GateState.Closed || !front) return
            if (unlocked()) gate = GateState.Rising else main.postDelayed(this, 80)
        }
    }

    private fun raiseGate() = raise.run()

    private val packages = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = loadApps()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, packages, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        val events = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(this, screenEvents, events, ContextCompat.RECEIVER_NOT_EXPORTED)
        LockSound.watch(this)
        loadApps()

        val prefs = getSharedPreferences("chateau", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("deja_ouvert", false)) {
            prefs.edit().putBoolean("deja_ouvert", true).apply()
            screen = Screen.Setup
        }
        if (savedInstanceState == null) handle(intent)
        setContent {
            ChateauApp(screen, resumes, onScreen, gate, onGateOpen = { gate = GateState.Open }) { screen = it }
        }
    }

    override fun onResume() {
        super.onResume()
        SmsStore.observe(this)
        PhoneStore.observe(this)
        LockService.check()
        resumes++
        front = true
        lifecycleScope.launch { Updates.check(applicationContext) }
        WeatherStore.refresh(this)
        raiseGate()
    }

    override fun onPause() {
        front = false
        leftAt = SystemClock.uptimeMillis()
        super.onPause()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // Un doigt sur l'écran : la herse ne fait jamais attendre.
        if (event.actionMasked == MotionEvent.ACTION_DOWN && gate != GateState.Open && unlocked()) gate = GateState.Open
        Portal.x = event.x
        Portal.y = event.y
        return super.dispatchTouchEvent(event)
    }

    override fun onStart() {
        super.onStart()
        AfterUpdate.back(this)
        Banner.front = screen
        onScreen = true
    }

    override fun onStop() {
        Banner.front = null
        onScreen = false
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!handle(intent) && intent.hasCategory(Intent.CATEGORY_HOME)) screen = Screen.Home
    }

    /** Ouvre la bonne page : options, conversation d'une notification, ou lien « envoyer un SMS ». */
    private fun handle(intent: Intent): Boolean {
        if (intent.getBooleanExtra("options", false)) {
            screen = Screen.Setup
            return true
        }
        intent.getStringExtra("composer")?.let {
            PhoneStore.dialed = it
            screen = Screen.Phone
            return true
        }
        if (intent.getBooleanExtra("journal", false)) {
            screen = Screen.Phone
            return true
        }
        val text = intent.getStringExtra("sms_texte")
        val to = (intent.getStringExtra("fil_a") ?: intent.getStringExtra("sms_a")).orEmpty()
            .split(';', ',').map { it.trim() }.filter { it.isNotEmpty() }
        if (to.isEmpty()) {
            if (text == null) return false
            screen = Screen.Compose(text)
            return true
        }
        lifecycleScope.launch {
            screen = withContext(Dispatchers.IO) {
                val thread = intent.getLongExtra("fil", 0L).takeIf { it > 0 } ?: SmsStore.threadFor(applicationContext, to)
                if (!text.isNullOrEmpty()) SmsPrefs.setDraft(applicationContext, thread, text)
                Screen.Thread(thread, to.joinToString(";"), SmsStore.nameOf(applicationContext, to))
            }
        }
        return true
    }

    override fun onDestroy() {
        unregisterReceiver(packages)
        unregisterReceiver(screenEvents)
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun loadApps() {
        loading?.cancel()
        loading = lifecycleScope.launch {
            val (apps, roles) = withContext(Dispatchers.IO) { Apps.load(applicationContext) }
            Apps.all = apps
            Apps.roles = roles
        }
    }
}
