package org.kryptopass.android.autofill

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.InlinePresentation
import android.service.autofill.SaveCallback
import android.service.autofill.SaveRequest
import android.util.Log
import android.view.autofill.AutofillId
import android.view.inputmethod.InlineSuggestionsRequest
import android.widget.RemoteViews
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.v1.InlineSuggestionUi
import java.util.UUID
import org.kryptopass.android.KryptoPassApplication
import org.kryptopass.android.MainActivity
import org.kryptopass.android.R
import org.kryptopass.android.platform.textOf
import org.kryptopass.android.start.Start
import org.kryptopass.autofill.LoginForm
import org.kryptopass.keystore.KeyList
import org.kryptopass.screens.R as Screens

/**
 * Offers KryptoPass in the login fields of other apps. What it hands to Android never has a secret, neither with the vault
 * open: each suggestion opens [AutofillActivity], and it is there that it is read.
 */
class FillService : AutofillService() {
    override fun onFillRequest(request: FillRequest, cancellation: CancellationSignal, callback: FillCallback) {
        val answer = try { answer(request) } catch (failure: Exception) {
            // The screen of another app can bring anything.
            Log.w(TAG, "Request ${request.id} not understood error=${failure.javaClass.simpleName}")
            null
        }
        callback.onSuccess(answer)
    }

    private fun answer(request: FillRequest): FillResponse? {
        val structure = request.fillContexts.lastOrNull()?.structure ?: return null
        val name = structure.activityComponent.packageName
        if (name == packageName) return null
        val form = when (val found = LoginForm.find(FormReader.nodes(structure), FormReader.caller(this, name))) {
            is LoginForm.Found.Form -> found.form
            // Not where: it is what the person visits.
            is LoginForm.Found.None -> { Log.i(TAG, "Request ${request.id} nothing reason=${found.reason}"); return null }
        }
        val services = (application as KryptoPassApplication).services
        val start = services.watch.state.value
        if (start != Start.Reading && start !is Start.Ready) { Log.i(TAG, "Request ${request.id} nothing reason=no_vault"); return null }
        if ((services.keystore.keys.value as? KeyList.Ready)?.keys?.isEmpty() == true) { Log.i(TAG, "Request ${request.id} nothing reason=no_vault"); return null }
        val content = services.repository.content.value
        val fitting = content?.logins()?.fitting(form.asker).orEmpty().take(MAX)
        Log.i(TAG, "Request ${request.id} open=${content != null} fitting=${fitting.size} inline=${request.inlineSuggestionsRequest != null} $form")
        val rows = fitting.map { Row(it.entry.name, listOfNotNull(it.entry.user, it.address).joinToString(", "), it.entry.id) } +
            if (content == null) Row("KryptoPass", textOf(Screens.string.ui_open_vault), null) else Row("KryptoPass", textOf(R.string.app_fill_search), null)
        val response = FillResponse.Builder()
        rows.forEachIndexed { index, row -> response.addDataset(dataset(request, form, row, index, rows.size)) }
        return response.build()
    }

    private class Row(val title: String, val detail: String, val item: UUID?)

    // The newer way needs Android 13.
    @Suppress("DEPRECATION")
    private fun dataset(request: FillRequest, form: LoginForm<AutofillId>, row: Row, index: Int, count: Int): Dataset {
        val sender = PendingIntent.getActivity(
            this, request.id * (MAX + 1) + index, AutofillActivity.intent(this, form, row.item),
            // Android adds the screen to it, so it cannot be immutable. It says which Activity, and nobody else can open it.
            PendingIntent.FLAG_CANCEL_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0,
        ).intentSender
        val shown = row(this, row.title, row.detail)
        val inline = request.inlineSuggestionsRequest?.let { chip(it, row, index, count) }
        val dataset = Dataset.Builder(shown).setAuthentication(sender)
        form.all.forEach { id -> if (inline == null) dataset.setValue(id, null, shown) else dataset.setValue(id, null, shown, inline) }
        return dataset.build()
    }

    /** The suggestion over the keyboard, if it admits them. The last one always goes, to be able to search. */
    // `slice` is how androidx.autofill says that it is done, and lint takes it for private.
    @SuppressLint("RestrictedApi")
    private fun chip(request: InlineSuggestionsRequest, row: Row, index: Int, count: Int): InlinePresentation? {
        if (request.maxSuggestionCount < 1 || index >= request.maxSuggestionCount - 1 && index != count - 1) return null
        val spec = request.inlinePresentationSpecs.let { it.getOrNull(index) ?: it.lastOrNull() } ?: return null
        if (UiVersions.INLINE_UI_VERSION_1 !in UiVersions.getVersions(spec.style)) return null
        val whose = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val content = InlineSuggestionUi.newContentBuilder(whose).setTitle(row.title).setStartIcon(Icon.createWithResource(this, R.drawable.ic_launcher))
        if (row.detail.isNotEmpty()) content.setSubtitle(row.detail)
        return InlinePresentation(content.build().slice, spec, false)
    }

    /** It never says that there is something to save, so Android does not ask. */
    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) = callback.onFailure(textOf(R.string.app_fill_no_saving))

    override fun onConnected() { Log.i(TAG, "Connected") }
    override fun onDisconnected() { Log.i(TAG, "Disconnected") }

    companion object {
        private const val TAG = "KryptoPassAutofill"
        /** More do not fit, and for them there is the search. */
        private const val MAX = 5

        internal fun row(context: android.content.Context, title: String, detail: String) = RemoteViews(context.packageName, R.layout.autofill_item).apply {
            setTextViewText(R.id.autofill_title, title)
            setTextViewText(R.id.autofill_subtitle, detail)
        }
    }
}
