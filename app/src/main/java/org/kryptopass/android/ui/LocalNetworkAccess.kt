package org.kryptopass.android.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.kryptopass.android.R
import org.kryptopass.android.pairing.LocalNetworkPermission

/** Asks for the local network, wherever it is about to be used, and says how it went. */
internal class LocalNetworkAccess(private val context: Context) {
    var granted by mutableStateOf(LocalNetworkPermission.granted(context))
        private set
    internal var launch: (String) -> Unit = {}
    private var pending: ((Boolean) -> Unit)? = null
    private val preferences = context.getSharedPreferences("kryptopass-local-network", Context.MODE_PRIVATE)

    /** Android was asked at least once, from any screen. */
    val asked: Boolean get() = preferences.getBoolean(KEY_ASKED, false)

    /** The person said no once and Android would still show the question. */
    private val refusedOnce: Boolean
        get() = LocalNetworkPermission.required()?.let {
            ActivityCompat.shouldShowRequestPermissionRationale(context.fragmentActivity() ?: return false, it)
        } ?: false

    /** Android no longer shows the question: only its settings can change the answer. */
    val blocked: Boolean get() = !granted && asked && !refusedOnce

    fun refresh() { granted = LocalNetworkPermission.granted(context) }

    /**
     * Calls [then] with the answer, asking first if needed. With another route available
     * ([optional]) a person who already said no is not asked again.
     */
    fun request(origin: String, optional: Boolean = false, then: (Boolean) -> Unit) {
        refresh()
        val permission = LocalNetworkPermission.required()
        if (granted || permission == null) { then(true); return }
        if (optional && asked) { then(false); return }
        if (pending != null) return
        Log.i(LOG_TAG, "Local network permission requested origin=$origin optional=$optional asked_before=$asked")
        pending = then
        preferences.edit().putBoolean(KEY_ASKED, true).apply()
        launch(permission)
    }

    internal fun onResult() {
        refresh()
        Log.i(LOG_TAG, "Local network permission result granted=$granted blocked=$blocked")
        val then = pending
        pending = null
        then?.invoke(granted)
    }

    fun openSettings() {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
        )
    }

    private companion object {
        const val KEY_ASKED = "asked"
        const val LOG_TAG = "KryptoPassLan"
    }
}

@Composable
internal fun rememberLocalNetworkAccess(): LocalNetworkAccess {
    val context = LocalContext.current
    val access = remember(context) { LocalNetworkAccess(context) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { access.onResult() }
    access.launch = launcher::launch
    // The answer can also change in Android's settings.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, access) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) access.refresh() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return access
}

/**
 * Asks once, on any screen, when linked devices exist and nothing asked before: they reconnect by
 * themselves, so no button would ever lead to the question.
 */
@Composable
internal fun LocalNetworkFirstRequest(backend: DeviceBackendBridge?, ready: Boolean) {
    if (backend == null || LocalNetworkPermission.required() == null) return
    val access = rememberLocalNetworkAccess()
    var linked by remember { mutableStateOf(false) }
    DisposableEffect(backend) {
        val subscription = backend.observeDevices { linked = it?.devices?.isNotEmpty() == true }
        onDispose { subscription.close() }
    }
    LaunchedEffect(linked, ready) {
        if (linked && ready && !access.granted && !access.asked) {
            access.request("linked_devices", optional = true) { granted -> if (granted) backend.resumeConnections() }
        }
    }
}

/** Shown only while Android blocks the local network. */
@Composable
internal fun LocalNetworkPermissionRow(backend: DeviceBackendBridge?) {
    val access = rememberLocalNetworkAccess()
    if (access.granted) return
    ActionRow(
        stringResource(R.string.local_network_allow),
        Icons.Outlined.Lan,
        stringResource(R.string.local_network_missing),
    ) {
        if (access.blocked) access.openSettings()
        else access.request("settings") { granted -> if (granted) backend?.resumeConnections() }
    }
}
