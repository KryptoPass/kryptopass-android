package org.kryptopass.android.approval

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import org.kryptopass.android.KryptoPassApplication
import org.kryptopass.android.R
import org.kryptopass.android.platform.Finger
import org.kryptopass.android.platform.Questions
import org.kryptopass.android.platform.guard
import org.kryptopass.android.platform.textOf
import org.kryptopass.screens.KryptoPassTheme
import org.kryptopass.screens.R as Screens

/** The requests of the linked computers, one by one. It closes when none is left, whether or not they were answered. */
class ApprovalActivity : ComponentActivity() {
    private var chosen by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        guard()
        chosen = intent.getStringExtra(ID)
        val services = (application as KryptoPassApplication).services
        val desk = services.approvals.desk
        setContent {
            KryptoPassTheme(services.settings, onDark = { dark ->
                val bars = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(bars, bars)
            }) {
                val open by desk.requests.collectAsState()
                val request = open.firstOrNull { it.id == chosen } ?: open.firstOrNull()
                if (request == null) LaunchedEffect(Unit) { finish() }
                // Nothing of one goes on to the next.
                else key(request.id) { ApprovalPage(request, open.size - 1, services::keyOwner, { allow(desk, request) }, { type(desk, request) }, { desk.answer(request.id, Decision.Denied) }, ::finish) }
                Questions.Host(this)
            }
        }
    }

    /** @return what the person has to know, if it was not sent. */
    private suspend fun allow(desk: ApprovalDesk, request: Request): String? =
        if (Finger.show(textOf(R.string.app_approval_allow_in, request.computer), textOf(R.string.app_approval_confirm), null) !is Finger.Said.Yes) textOf(R.string.app_approval_not_confirmed)
        else if (desk.answer(request.id, Decision.Approved)) null else GONE

    private suspend fun type(desk: ApprovalDesk, request: Request): String? =
        when (desk.typed(request.id) { Questions.password(textOf(R.string.app_approval_send_to, request.computer), textOf(Screens.string.ui_key_password), false, request.keyInfo.ifEmpty { null }) }) {
            Typed.Sent, Typed.Cancelled -> null
            Typed.Gone -> GONE
            Typed.Unfit -> textOf(R.string.app_approval_too_long)
        }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val desk = (application as KryptoPassApplication).services.approvals.desk
        // A new one does not take the place of the one being answered, unless the person asks for it.
        if (intent.getBooleanExtra(CHOSEN, false) || chosen?.let(desk::isOpen) != true) chosen = intent.getStringExtra(ID)
    }

    companion object {
        private const val ID = "org.kryptopass.approval.ID"
        private const val CHOSEN = "org.kryptopass.approval.CHOSEN"
        private val GONE get() = textOf(R.string.app_approval_gone)

        /** @param chosen the person touched its notification. */
        internal fun intent(context: Context, id: String, chosen: Boolean): Intent =
            Intent(context, ApprovalActivity::class.java).putExtra(ID, id).putExtra(CHOSEN, chosen).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
