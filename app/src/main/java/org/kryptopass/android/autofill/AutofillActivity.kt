package org.kryptopass.android.autofill

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.service.autofill.Dataset
import android.util.Log
import android.view.View
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import android.view.autofill.AutofillValue
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import java.util.UUID
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.kryptopass.android.KryptoPassApplication
import org.kryptopass.android.R
import org.kryptopass.android.platform.Questions
import org.kryptopass.android.platform.guard
import org.kryptopass.android.platform.textOf
import org.kryptopass.android.services.AppServices
import org.kryptopass.android.start.Start
import org.kryptopass.android.services.outcome
import org.kryptopass.autofill.Asker
import org.kryptopass.autofill.LoginForm
import org.kryptopass.keystore.KeyList
import org.kryptopass.screens.KryptoPassTheme
import org.kryptopass.screens.api.Outcome
import org.kryptopass.vault.VaultEntry

/**
 * Opens over the app that asked, when the person touches a suggestion. If the vault is closed it asks for it to be opened,
 * for the whole app as always. With the account already chosen nothing else is seen. Leaving it is giving up.
 */
class AutofillActivity : ComponentActivity() {
    internal sealed interface Stage {
        data object Working : Stage
        data class Choosing(val fitting: List<Fitting>, val others: List<VaultEntry>) : Stage
        data class Problem(val text: String) : Stage
    }

    private val services: AppServices get() = (application as KryptoPassApplication).services
    private lateinit var asker: Asker
    private lateinit var users: List<AutofillId>
    private lateinit var passwords: List<AutofillId>
    private lateinit var codes: List<AutofillId>
    private var stage by mutableStateOf<Stage>(Stage.Working)
    private var working: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        guard()
        setResult(RESULT_CANCELED)
        // If it asked to be filled in itself, it would cancel what it is answering.
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        val who = intent.getStringArrayExtra(ASKER)?.let(Asker::unpack)
        users = ids(USERS); passwords = ids(PASSWORDS); codes = ids(CODES)
        if (who == null || (users + passwords + codes).isEmpty()) { Log.w(TAG, "Opened without a form"); finish(); return }
        asker = who
        val item = intent.getStringExtra(ITEM)?.let(UUID::fromString)
        setContent {
            KryptoPassTheme(services.settings, onDark = { dark ->
                val bars = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(bars, bars)
            }) {
                AutofillPage(stage, name(), services.icons, ::finish, ::pick)
                Questions.Host(this)
            }
        }
        work { open(item) }
        lifecycleScope.launch {
            // Locked while it was choosing: nothing of the vault stays in sight.
            services.repository.content.filterNotNull().first()
            services.repository.content.first { it == null }
            finish()
        }
    }

    private fun ids(name: String) = IntentCompat.getParcelableArrayListExtra(intent, name, AutofillId::class.java).orEmpty()

    /** One thing at a time: two touches do not answer twice. */
    private fun work(what: suspend () -> Unit) {
        if (working?.isActive == true) return
        working = lifecycleScope.launch { what() }
    }

    private suspend fun open(item: UUID?) {
        val keystore = services.keystore
        val start = services.watch.state.first { it != Start.Reading }
        if (start is Start.Empty) { stage = Stage.Problem(textOf(R.string.app_fill_no_vault)); return }
        val key = (keystore.load() as? KeyList.Ready)?.keys?.find { it.fingerprint == services.watch.vaultKey.value }
        if (start !is Start.Ready || key == null) { stage = Stage.Problem(textOf(R.string.app_fill_trouble)); return }
        when (val opened = keystore.unlock(key).outcome()) {
            is Outcome.Done -> services.refreshFinger()
            is Outcome.Failed -> { stage = Stage.Problem(opened.reason); return }
            Outcome.Cancelled -> { Log.i(TAG, "Not opened"); finish(); return }
        }
        val content = withTimeoutOrNull(READING) { services.repository.content.filterNotNull().first() }
        if (content == null) { stage = Stage.Problem(textOf(R.string.app_vault_not_read)); return }
        val logins = content.logins()
        val fitting = logins.fitting(asker)
        // It has to go on being of whom it was offered to.
        val chosen = item?.let { id -> fitting.firstOrNull { it.entry.id == id } }
        if (chosen != null) fill(chosen.entry)
        else stage = Stage.Choosing(fitting, logins - fitting.map { it.entry }.toSet())
    }

    private fun pick(entry: VaultEntry) = work { fill(entry) }

    private suspend fun fill(entry: VaultEntry) {
        val values = when (val read = services.repository.values(entry, users.isNotEmpty(), passwords.isNotEmpty(), codes.isNotEmpty()).outcome()) {
            is Outcome.Done -> read.value
            is Outcome.Failed -> { stage = Stage.Problem(read.reason); return }
            Outcome.Cancelled -> { finish(); return }
        }
        if (values.isEmpty) { stage = Stage.Problem(textOf(R.string.app_fill_nothing)); return }
        // The newer way needs Android 13.
        @Suppress("DEPRECATION") val dataset = Dataset.Builder(FillService.row(this, entry.name, entry.user.orEmpty()))
        for ((fields, value) in listOf(users to values.user, passwords to values.password, codes to values.code)) {
            @Suppress("DEPRECATION") if (!value.isNullOrEmpty()) fields.forEach { dataset.setValue(it, AutofillValue.forText(value)) }
        }
        Log.i(TAG, "Filled user=${!values.user.isNullOrEmpty()} password=${!values.password.isNullOrEmpty()} code=${!values.code.isNullOrEmpty()}")
        setResult(RESULT_OK, Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, dataset.build())
            // Android uses it once and keeps nothing: the next time it is asked for here again.
            .putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT_EPHEMERAL_DATASET, true))
        finish()
    }

    private fun name(): String = when (val who = asker) {
        is Asker.Site -> who.page.address
        is Asker.App -> runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(who.packageName, 0)).toString() }.getOrDefault(who.packageName)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !isFinishing) finish()
    }

    companion object {
        private const val TAG = "KryptoPassAutofill"
        private const val ASKER = "org.kryptopass.autofill.ASKER"
        private const val USERS = "org.kryptopass.autofill.USERS"
        private const val PASSWORDS = "org.kryptopass.autofill.PASSWORDS"
        private const val CODES = "org.kryptopass.autofill.CODES"
        private const val ITEM = "org.kryptopass.autofill.ITEM"
        private val READING = 20.seconds

        internal fun intent(context: Context, form: LoginForm<AutofillId>, item: UUID?): Intent = Intent(context, AutofillActivity::class.java)
            .putExtra(ASKER, form.asker.pack())
            .putParcelableArrayListExtra(USERS, ArrayList(form.users)).putParcelableArrayListExtra(PASSWORDS, ArrayList(form.passwords))
            .putParcelableArrayListExtra(CODES, ArrayList(form.codes)).putExtra(ITEM, item?.toString())
    }
}
