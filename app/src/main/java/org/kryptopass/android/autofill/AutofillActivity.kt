package org.kryptopass.android.autofill

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.autofill.Dataset
import android.service.autofill.FillResponse
import android.util.Log
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.content.IntentCompat
import java.util.Locale
import org.kryptopass.android.R
import org.kryptopass.android.security.ScreenCapturePreferences
import org.kryptopass.android.ui.AppearancePreferences
import org.kryptopass.android.ui.EmptyState
import org.kryptopass.android.ui.EmptyStateAction
import org.kryptopass.android.ui.KdeTheme
import org.kryptopass.android.ui.KryptoRowCard
import org.kryptopass.android.ui.LocalKryptoColors
import org.kryptopass.android.ui.LocalUnlockGate
import org.kryptopass.android.ui.PageList
import org.kryptopass.android.ui.SearchField
import org.kryptopass.android.ui.SectionTitle
import org.kryptopass.android.ui.UnlockGateHost
import org.kryptopass.android.ui.VaultSyncBridgeProvider
import org.kryptopass.android.ui.rememberUnlockGate
import org.kryptopass.android.vault.LocalVaultController
import org.kryptopass.android.vault.LocalVaultEntry

/**
 * Started by the system when the person taps "KryptoPass" on a login form of another app. It has
 * its own vault session: unlock (passphrase and biometrics, as in the app), pick an entry, return
 * its values to the system and lock again. Leaving the screen cancels and locks.
 */
class AutofillActivity : AppCompatActivity() {
    private var controller: LocalVaultController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        ScreenCapturePreferences.applyToWindow(this, window)
        setResult(RESULT_CANCELED)
        // This screen never asks to be autofilled itself: that would cancel the request it answers.
        window.decorView.importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS

        val usernameIds = IntentCompat.getParcelableArrayListExtra(intent, EXTRA_USERNAME_IDS, AutofillId::class.java).orEmpty()
        val passwordIds = IntentCompat.getParcelableArrayListExtra(intent, EXTRA_PASSWORD_IDS, AutofillId::class.java).orEmpty()
        val requester = intent.getStringExtra(EXTRA_PACKAGE).orEmpty()
        val webDomain = intent.getStringExtra(EXTRA_WEB_DOMAIN)
        if (usernameIds.isEmpty() && passwordIds.isEmpty()) {
            Log.w(TAG, "Autofill screen opened without fields, closing")
            finish()
            return
        }
        Log.i(TAG, "Autofill screen opened package=$requester domain=$webDomain usernames=${usernameIds.size} passwords=${passwordIds.size}")

        val vault = LocalVaultController(applicationContext).also { controller = it }
        setContent {
            KdeTheme(this, AppearancePreferences.theme(this), AppearancePreferences.dynamicColors(this)) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    AutofillPicker(
                        controller = vault,
                        requester = requester,
                        webDomain = webDomain,
                        onPick = { entry -> fill(entry, usernameIds, passwordIds) },
                        onCancel = { finish() },
                    )
                }
            }
        }
    }

    /** Leaving the screen (home, recents, another app) drops the request; the vault locks in onDestroy. */
    override fun onStop() {
        super.onStop()
        // Already finishing (a pick sets the result first): finishing again would send the result twice and crash.
        if (!isChangingConfigurations && !isFinishing) finish()
    }

    override fun onDestroy() {
        controller?.close()
        controller = null
        Log.i(TAG, "Autofill screen closed, vault session locked")
        super.onDestroy()
    }

    private fun fill(entry: LocalVaultEntry, usernameIds: List<AutofillId>, passwordIds: List<AutofillId>) {
        val presentation = RemoteViews(packageName, R.layout.autofill_unlock_item).apply {
            setTextViewText(R.id.autofill_title, entry.title.ifBlank { getString(R.string.autofill_untitled) })
            setTextViewText(R.id.autofill_subtitle, entry.username)
        }
        @Suppress("DEPRECATION")
        val dataset = Dataset.Builder(presentation)
        var filled = 0
        if (entry.username.isNotEmpty()) {
            usernameIds.forEach { @Suppress("DEPRECATION") dataset.setValue(it, AutofillValue.forText(entry.username)); filled++ }
        }
        if (entry.password.isNotEmpty()) {
            passwordIds.forEach { @Suppress("DEPRECATION") dataset.setValue(it, AutofillValue.forText(entry.password)); filled++ }
        }
        if (filled == 0) {
            Log.i(TAG, "Autofill pick has nothing for these fields")
            Toast.makeText(this, R.string.autofill_nothing_to_fill, Toast.LENGTH_SHORT).show()
            return
        }
        Log.i(TAG, "Autofill dataset returned fields=$filled")
        // The authentication was declared on the whole response, so the answer is a response holding the dataset.
        val answer = FillResponse.Builder().addDataset(dataset.build()).build()
        setResult(RESULT_OK, Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, answer))
        finish()
    }

    companion object {
        private const val TAG = "KryptoPassAutofill"
        private const val EXTRA_USERNAME_IDS = "org.kryptopass.autofill.USERNAME_IDS"
        private const val EXTRA_PASSWORD_IDS = "org.kryptopass.autofill.PASSWORD_IDS"
        private const val EXTRA_PACKAGE = "org.kryptopass.autofill.PACKAGE"
        private const val EXTRA_WEB_DOMAIN = "org.kryptopass.autofill.WEB_DOMAIN"

        fun intent(context: Context, form: AutofillForm): Intent = Intent(context, AutofillActivity::class.java)
            .putParcelableArrayListExtra(EXTRA_USERNAME_IDS, ArrayList(form.usernameIds))
            .putParcelableArrayListExtra(EXTRA_PASSWORD_IDS, ArrayList(form.passwordIds))
            .putExtra(EXTRA_PACKAGE, form.packageName)
            .putExtra(EXTRA_WEB_DOMAIN, form.webDomain)
    }
}

@Composable
private fun AutofillPicker(
    controller: LocalVaultController,
    requester: String,
    webDomain: String?,
    onPick: (LocalVaultEntry) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val snapshot by controller.state.collectAsState()
    val gate = rememberUnlockGate(controller)
    var attached by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    val origin = webDomain ?: requester
    val hasKey = snapshot.key != null

    // The vault of this phone, as the app opens it: only once its identity exists.
    LaunchedEffect(snapshot.ready, hasKey) {
        if (!snapshot.ready || !hasKey || attached) return@LaunchedEffect
        VaultSyncBridgeProvider.get(context.applicationContext).repository { repository ->
            if (repository == null) {
                Log.w("KryptoPassAutofill", "Vault repository unavailable")
                failure = "No se pudo abrir la bóveda de este teléfono."
            } else {
                controller.attachVault(repository) { attached = true }
            }
        }
    }
    LaunchedEffect(attached) {
        if (attached) gate.requestUnlock("Desbloquea para rellenar en $origin") {}
    }
    CompositionLocalProvider(LocalUnlockGate provides gate, org.kryptopass.android.ui.LocalPassphraseAutofillable provides false) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            val message = failure
            when {
                message != null -> EmptyState(
                    "Autorrelleno no disponible", message, icon = Icons.Outlined.Lock, error = true,
                    action = EmptyStateAction("Cerrar", Icons.Outlined.Close, primary = true, onClick = onCancel),
                )
                snapshot.ready && !hasKey -> EmptyState(
                    "Aún no hay bóveda", "Abre KryptoPass para crear o importar tu clave y después vuelve a intentarlo.",
                    icon = Icons.Outlined.Lock,
                    action = EmptyStateAction("Cerrar", Icons.Outlined.Close, primary = true, onClick = onCancel),
                )
                !snapshot.unlocked -> EmptyState(
                    "KryptoPass está bloqueado", "Desbloquea para elegir la credencial que se rellenará en $origin.",
                    icon = Icons.Outlined.Lock, busy = !attached || snapshot.busy,
                    action = EmptyStateAction("Desbloquear", Icons.Outlined.LockOpen, primary = true, enabled = attached && !snapshot.busy) {
                        gate.requestUnlock("Desbloquea para rellenar en $origin") {}
                    },
                    secondaryAction = EmptyStateAction("Cancelar", Icons.Outlined.Close, onClick = onCancel),
                )
                else -> EntryChooser(snapshot.entries, requester, webDomain, query, { query = it }, onPick, onCancel)
            }
        }
        UnlockGateHost(gate, controller)
    }
}

@Composable
private fun EntryChooser(
    entries: List<LocalVaultEntry>,
    requester: String,
    webDomain: String?,
    query: String,
    onQuery: (String) -> Unit,
    onPick: (LocalVaultEntry) -> Unit,
    onCancel: () -> Unit,
) {
    val extended = LocalKryptoColors.current
    val logins = remember(entries) { AutofillMatching.candidates(entries) }
    val (matching, others) = remember(logins, requester, webDomain) {
        logins.partition { AutofillMatching.matches(it, requester, webDomain) }
    }
    val needle = query.trim().lowercase(Locale.ROOT)
    fun visible(list: List<LocalVaultEntry>) = if (needle.isEmpty()) list else list.filter { entry ->
        entry.title.lowercase(Locale.ROOT).contains(needle) || entry.username.lowercase(Locale.ROOT).contains(needle) ||
            entry.urls.any { it.lowercase(Locale.ROOT).contains(needle) }
    }
    val shownMatching = visible(matching).sortedBy { it.title.lowercase(Locale.ROOT) }
    val shownOthers = visible(others).sortedBy { it.title.lowercase(Locale.ROOT) }

    PageList {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Elegir credencial", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = extended.textPrimary)
                if (webDomain != null) Text("Sitio: $webDomain", style = MaterialTheme.typography.bodyMedium, color = extended.textSecondary)
                Text("App: $requester", style = MaterialTheme.typography.bodySmall, color = extended.textSecondary)
            }
        }
        item { SearchField(query, placeholder = "Buscar credenciales", onValue = onQuery) }
        if (logins.isEmpty()) {
            item {
                EmptyState(
                    "Sin credenciales", "La bóveda no tiene inicios de sesión que se puedan rellenar.", icon = Icons.Outlined.Key,
                    action = EmptyStateAction("Cerrar", Icons.Outlined.Close, primary = true, onClick = onCancel),
                )
            }
        }
        if (shownMatching.isNotEmpty()) {
            item { SectionTitle("Sugeridas para ${webDomain ?: requester}") }
        }
        items(shownMatching, key = { "m-" + it.id }) { EntryRow(it, onPick) }
        if (shownOthers.isNotEmpty()) {
            item { SectionTitle(if (shownMatching.isEmpty()) "Todas las credenciales" else "Otras credenciales") }
        }
        items(shownOthers, key = { "o-" + it.id }) { EntryRow(it, onPick) }
    }
}

@Composable
private fun EntryRow(entry: LocalVaultEntry, onPick: (LocalVaultEntry) -> Unit) {
    val extended = LocalKryptoColors.current
    KryptoRowCard(onClick = { onPick(entry) }) {
        Icon(Icons.Outlined.Key, null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(entry.title.ifBlank { "Sin título" }, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
                color = extended.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val detail = entry.username.ifEmpty { entry.urls.firstOrNull().orEmpty() }
            if (detail.isNotEmpty()) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = extended.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
