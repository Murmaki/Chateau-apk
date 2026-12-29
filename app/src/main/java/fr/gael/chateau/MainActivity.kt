package fr.gael.chateau

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Bundle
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
    data class Inventory(val kind: Kind?) : Screen
    data object Setup : Screen
}

class MainActivity : ComponentActivity() {
    private var screen by mutableStateOf<Screen>(Screen.Home)

    /** Augmente à chaque retour sur le launcher, pour revérifier les autorisations. */
    private var resumes by mutableIntStateOf(0)
    private var loading: Job? = null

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
        loadApps()

        val prefs = getSharedPreferences("chateau", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("deja_ouvert", false)) {
            prefs.edit().putBoolean("deja_ouvert", true).apply()
            screen = Screen.Setup
        }
        setContent { ChateauApp(screen, resumes) { screen = it } }
    }

    override fun onResume() {
        super.onResume()
        SmsStore.observe(this)
        resumes++
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) screen = Screen.Home
    }

    override fun onDestroy() {
        unregisterReceiver(packages)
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
