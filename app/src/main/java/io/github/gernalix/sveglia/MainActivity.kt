package io.github.gernalix.sveglia

import android.media.AudioManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.gms.auth.api.identity.Identity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Page(val title: String, val icon: ImageVector) {
    AGENDA("Agenda", Icons.Outlined.Alarm), EVENTS("Eventi", Icons.Outlined.CalendarMonth),
    RULES("Regole", Icons.Outlined.AutoAwesome), HISTORY("Storico", Icons.Outlined.History),
    DEVICES("Dispositivi", Icons.Outlined.Devices), SETTINGS("Impostazioni", Icons.Outlined.Settings),
}

sealed interface Editor {
    data class Manual(val id: String? = null) : Editor
    data class Event(val key: String, val series: Boolean = false) : Editor
    data class RuleForm(val id: String? = null) : Editor
    data class Detail(val run: String) : Editor
    data class TraceView(val run: String) : Editor
    data class Access(val app: String) : Editor
    data class Credential(val secret: Secret) : Editor
    data class Conflict(val key: String, val google: Boolean) : Editor
    data object Band : Editor
    data object Backend : Editor
    data object Retry : Editor
}

class Ui(val repo: Repository, private val scope: CoroutineScope) {
    var page by mutableStateOf(Page.AGENDA)
    var editor by mutableStateOf<Editor?>(null)
    var busy by mutableStateOf(false)
    var issue by mutableStateOf<String?>(null)
    var volumeTick by mutableLongStateOf(0L)
    val messages = SnackbarHostState()
    fun go(to: Page) { editor = null; page = to }
    fun close() { editor = null }
    fun tell(message: String) { scope.launch { messages.showSnackbar(message) } }
    fun save(success: String? = null, dismiss: Boolean = true, task: Repository.() -> Unit) {
        if (busy) return
        busy = true
        val current = editor
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { task.invoke(repo) } }
            busy = false
            if (result.isSuccess) {
                if (dismiss && current == editor) close()
                if (success != null) tell(success)
            } else {
                val e = result.exceptionOrNull()
                issue = when (e) {
                    is IllegalArgumentException -> "Controlla orario, campi e dimensione della configurazione."
                    is RemoteFailure -> "Connessione non riuscita. " + errorCode(e)
                    else -> "Operazione non riuscita. Controlla autorizzazioni e configurazione."
                }
            }
        }
    }
}

class MainActivity : ComponentActivity() {
    private val repo by lazy { Repository.get(this) }
    private var resumed by mutableLongStateOf(0L)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        volumeControlStream = AudioManager.STREAM_ALARM
        Work.install(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                withContext(Dispatchers.IO) {
                    val engine = SyncEngine(repo)
                    while (true) {
                        runCatching { engine.relayOnly() }
                        delay(10_000)
                    }
                }
            }
        }
        setContent {
            EverywhereTheme {
                val scope = rememberCoroutineScope()
                val ui = remember { Ui(repo, scope) }
                val sequence by repo.changes.collectAsStateWithLifecycle()
                val snapshot by produceState<Snapshot?>(null, sequence) {
                    value = withContext(Dispatchers.IO) { repo.snapshot() }
                }
                val issues = remember(resumed, sequence, ui.volumeTick) { reliability(this@MainActivity) }
                val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { resumed++ }
                val resolve = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
                    val auth = runCatching {
                        Identity.getAuthorizationClient(this@MainActivity).getAuthorizationResultFromIntent(checkNotNull(result.data))
                    }.getOrNull()
                    if (auth == null) ui.tell("Autorizzazione Google non completata")
                    else ui.save("Calendari aggiornati", false) { SyncEngine(this).connect(CalendarAuth.token(auth)) }
                }
                val authorize = {
                    CalendarAuth.request(this@MainActivity).addOnSuccessListener { result ->
                        if (result.hasResolution()) result.pendingIntent?.let {
                            resolve.launch(IntentSenderRequest.Builder(it.intentSender).build())
                        } else ui.save("Calendari aggiornati", false) { SyncEngine(this).connect(CalendarAuth.token(result)) }
                    }.addOnFailureListener { ui.tell("Verifica client OAuth, firma dell’app e Google Play Services") }
                    Unit
                }
                val data = snapshot
                if (data == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                } else Home(ui, data, issues, authorize) { perm -> permission.launch(perm) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumed++
        lifecycleScope.launch(Dispatchers.IO) { repo.syncJournal() }
    }
}

@Composable
fun Home(ui: Ui, data: Snapshot, issues: List<String>, authorize: () -> Unit, permission: (String) -> Unit) {
    BackHandler(enabled = ui.page != Page.AGENDA && ui.editor == null) { ui.go(Page.AGENDA) }
    var tick by remember { mutableLongStateOf(now()) }
    LaunchedEffect(Unit) { while (true) { delay(30000); tick = now() } }
    val page = ui.page
    Scaffold(
        snackbarHost = { SnackbarHost(ui.messages) },
        bottomBar = {
            NavigationBar(containerColor = scheme.surfaceContainer, tonalElevation = 0.dp) {
                Page.entries.take(4).forEach { p ->
                    NavigationBarItem(selected = page == p, onClick = { ui.go(p) },
                        icon = { Icon(p.icon, null) }, label = { Text(p.title) })
                }
            }
        },
        floatingActionButton = {
            if (page == Page.RULES || page == Page.AGENDA && data.agenda.isNotEmpty())
                FloatingActionButton(onClick = {
                    ui.editor = if (page == Page.AGENDA) Editor.Manual() else Editor.RuleForm()
                }, containerColor = Pine, contentColor = Lime) {
                    Icon(Icons.Outlined.Add, if (page == Page.AGENDA) "Nuova sveglia" else "Nuova regola", Modifier.size(28.dp))
                }
        },
    ) { padding ->
        key(page) {
            val state = rememberLazyListState()
            Column(Modifier.fillMaxSize().padding(padding)) {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Alarm, null, Modifier.size(19.dp), tint = scheme.primary)
                    Text("Alarms Everywhere", Modifier.padding(start = 7.dp).weight(1f), color = scheme.primary,
                        style = type.labelLarge, fontWeight = FontWeight.Bold)
                    if (ui.busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    listOf(Page.DEVICES, Page.SETTINGS).forEach { item ->
                        IconButton({ ui.go(if (page == item) Page.AGENDA else item) }) {
                            Icon(item.icon, item.title, tint = if (page == item) scheme.primary else scheme.onSurfaceVariant)
                        }
                    }
                }
                if (page == Page.HISTORY) HistoryPage(ui, data)
                else LazyColumn(state = state, modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item { PageTitle(page.title) }
                    when (page) {
                        Page.AGENDA -> agenda(ui, data, issues, tick)
                        Page.EVENTS -> events(ui, data, authorize)
                        Page.RULES -> rules(ui, data)
                        Page.DEVICES -> devices(ui, data, permission)
                        Page.SETTINGS -> settings(ui, data, issues, authorize, permission)
                        Page.HISTORY -> Unit
                    }
                }
            }
        }
    }
    key(ui.editor) {
        when (val editor = ui.editor) {
            is Editor.Manual -> ManualEditor(ui, data, editor.id)
            is Editor.Event -> EventEditor(ui, data, editor)
            is Editor.RuleForm -> RuleEditor(ui, data, editor.id)
            is Editor.Detail -> DetailDialog(ui, data, editor.run)
            is Editor.TraceView -> TraceDialog(ui, data, editor.run)
            is Editor.Access -> GrantDialog(ui, data, editor.app)
            is Editor.Credential -> CredentialDialog(ui, editor.secret)
            is Editor.Conflict -> ConflictDialog(ui, editor)
            Editor.Band -> BandDialog(ui, data)
            Editor.Backend -> BackendDialog(ui, data)
            Editor.Retry -> RetryDialog(ui, data)
            null -> Unit
        }
    }
    ui.issue?.let { problem ->
        SimpleDialog("Verifica richiesta", { ui.issue = null }, "Chiudi", onConfirm = { ui.issue = null }) { Text(problem) }
    }
}

@Composable
fun PageTitle(text: String) {
    Text(text, style = type.headlineLarge, fontWeight = FontWeight.SemiBold, letterSpacing = (-1).sp)
    Spacer(Modifier.height(4.dp))
}
