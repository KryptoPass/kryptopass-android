package org.kryptopass.android.autofill

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.SaveCallback
import android.service.autofill.SaveRequest
import android.util.Log
import android.service.autofill.InlinePresentation
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.v1.InlineSuggestionUi
import org.kryptopass.android.MainActivity
import android.widget.RemoteViews
import org.kryptopass.android.BuildConfig
import org.kryptopass.android.R

/**
 * Offers "KryptoPass" on login fields of other apps and browsers. The service never opens the
 * vault: its only answer is an authentication step that starts [AutofillActivity], where the
 * person unlocks with passphrase and biometrics and picks the entry. Nothing decrypted lives here.
 */
class KryptoAutofillService : AutofillService() {
    override fun onFillRequest(request: FillRequest, cancellationSignal: CancellationSignal, callback: FillCallback) {
        val structure = request.fillContexts.lastOrNull()?.structure
        if (structure == null) {
            Log.i(TAG, "Fill request without structure")
            callback.onSuccess(null)
            return
        }
        if (BuildConfig.DEBUG) Log.d(TAG, "Fill tree (no values)\n" + AutofillForm.describe(structure))
        val form = try { AutofillForm.parse(structure) } catch (error: Exception) {
            Log.w(TAG, "Fill request could not be parsed", error)
            null
        }
        if (form == null) {
            Log.i(TAG, "Fill request id=${request.id} compat=${request.flags and FillRequest.FLAG_COMPATIBILITY_MODE_REQUEST != 0} package=${structure.activityComponent.packageName} reason=no_login_fields")
            callback.onSuccess(null)
            return
        }
        if (form.packageName == packageName) {
            Log.i(TAG, "Fill request id=${request.id} reason=own_app")
            callback.onSuccess(null)
            return
        }
        Log.i(TAG, "Fill request id=${request.id} compat=${request.flags and FillRequest.FLAG_COMPATIBILITY_MODE_REQUEST != 0} $form")

        val intent = AutofillActivity.intent(this, form)
        var flags = PendingIntent.FLAG_CANCEL_CURRENT
        // The system adds the assist structure to this intent, so it must stay mutable.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) flags = flags or PendingIntent.FLAG_MUTABLE
        val sender = PendingIntent.getActivity(this, request.id, intent, flags).intentSender

        val presentation = RemoteViews(packageName, R.layout.autofill_unlock_item).apply {
            setTextViewText(R.id.autofill_title, getString(R.string.autofill_unlock_title))
            setTextViewText(R.id.autofill_subtitle, form.webDomain ?: getString(R.string.autofill_unlock_subtitle))
        }
        val builder = FillResponse.Builder()
        val inline = inlinePresentation(request, form)
        if (inline != null) {
            Log.i(TAG, "Fill request id=${request.id} inline=offered")
            builder.setAuthentication(form.allIds.toTypedArray(), sender, presentation, inline)
        } else {
            Log.i(TAG, "Fill request id=${request.id} inline=none")
            @Suppress("DEPRECATION")
            builder.setAuthentication(form.allIds.toTypedArray(), sender, presentation)
        }
        callback.onSuccess(builder.build())
    }

    /**
     * The chip shown in the keyboard's suggestion strip when the keyboard asked for inline
     * suggestions; null when it did not or cannot show one. Tapping it runs the same
     * authentication step as the dropdown, so nothing is filled without unlocking.
     */
    // getSlice() is how androidx.autofill documents building an InlinePresentation; lint marks
    // it LIBRARY_GROUP by mistake, and the library offers no other way to get the Slice.
    @android.annotation.SuppressLint("RestrictedApi")
    private fun inlinePresentation(request: FillRequest, form: AutofillForm): InlinePresentation? {
        val inlineRequest = request.inlineSuggestionsRequest ?: return null
        if (inlineRequest.maxSuggestionCount < 1) return null
        val spec = inlineRequest.inlinePresentationSpecs.firstOrNull() ?: return null
        if (!UiVersions.getVersions(spec.style).contains(UiVersions.INLINE_UI_VERSION_1)) return null
        // The attribution intent lets the system show which service made the chip; it opens the app.
        val attribution = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val content = InlineSuggestionUi.newContentBuilder(attribution)
            .setTitle(getString(R.string.autofill_unlock_title))
            .setSubtitle(form.webDomain ?: getString(R.string.autofill_unlock_subtitle))
            .setStartIcon(Icon.createWithResource(this, R.drawable.ic_launcher))
            .build()
        return InlinePresentation(content.slice, spec, false)
    }

    /** Saving new logins from other apps is not offered yet; no request declares SaveInfo. */
    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
        callback.onFailure(getString(R.string.autofill_save_unsupported))
    }

    override fun onConnected() { Log.i(TAG, "Autofill service connected") }

    override fun onDisconnected() { Log.i(TAG, "Autofill service disconnected") }

    private companion object { const val TAG = "KryptoPassAutofill" }
}
