package org.kryptopass.android.services

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE
import android.view.autofill.AutofillManager
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.kryptopass.android.R
import org.kryptopass.android.platform.Windows
import org.kryptopass.android.platform.textOf
import org.kryptopass.screens.api.Outcome
import org.kryptopass.screens.api.done

/** Whether KryptoPass fills in other apps is for Android to say. */
internal class AutofillSwitch(private val context: Context) {
    private val manager get() = context.getSystemService(AutofillManager::class.java)
    private val mutable = MutableStateFlow(filling())
    val on: StateFlow<Boolean> = mutable.asStateFlow()

    suspend fun set(on: Boolean): Outcome<Unit> {
        val manager = manager
        if (manager == null || !manager.isAutofillSupported) return Outcome.Failed(textOf(R.string.app_no_autofill))
        if (on && !filling()) Windows.ask(ActivityResultContracts.StartActivityForResult(), Intent(ACTION_REQUEST_SET_AUTOFILL_SERVICE, Uri.fromParts("package", context.packageName, null)))
        if (!on && filling()) manager.disableAutofillServices()
        refresh()
        return if (filling() == on) done else Outcome.Cancelled
    }

    /** It can also change in the settings of Android. */
    fun refresh() { mutable.value = filling() }

    private fun filling() = manager?.hasEnabledAutofillServices() == true
}
