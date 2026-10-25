package org.kryptopass.android.pairing


import android.app.AlertDialog
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.InputFilter
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.concurrent.CompletableFuture
import org.kryptopass.android.R
import org.kryptopass.core.protocol.SasEmoji
import org.kryptopass.pairinglab.LocalDecision

/** Explicit debug entry point; no vault keys or production identities are available here. */
class PairingLabActivity : AppCompatActivity() {
    private var controller: DebugConnectionOwner? = null
    private var uiLease: DebugUiLease? = null
    private lateinit var status: TextView
    private lateinit var sas: TextView
    private lateinit var code: EditText
    private lateinit var lanHost: EditText
    private lateinit var discoveryStatus: TextView
    private var discovery: DebugLanDiscovery? = null
    private var discoveryDialog: AlertDialog? = null
    private var discoveredEndpoints = emptyList<LanPeerEndpoint>()
    private var discoveryGeneration = 0L
    private var networkBusy = false
    private var pendingNetworkAction: (() -> Unit)? = null
    private val localNetworkPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pendingNetworkAction
        pendingNetworkAction = null
        if (active) {
            if (granted) action?.invoke()
            else status.text = "Se necesita permiso de red local para conectar con Desktop. Puedes volver a intentarlo."
        }
    }
    private val buttons = mutableMapOf<Int, Button>()
    private var decision: CompletableFuture<LocalDecision>? = null
    private var dialog: AlertDialog? = null
    private var profileLoaded = false
    private var generation = 0L
    private var active = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT < 28) { finish(); return }
        title = "Vincular con Desktop · pruebas"
        val density = resources.displayMetrics.density
        val padding = (20 * density).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
        }
        fun label(text: String, size: Float = 16f): TextView = TextView(this).apply {
            this.text = text
            textSize = size
            setPadding(0, padding / 2, 0, padding / 2)
            column.addView(this, wrap())
        }
        label("Desktop y red local", 24f)
        label("Perfil de pruebas separado, cifrado con Android Keystore y sin biometría. No es una identidad de producción y no contiene claves GPG.")
        label("En Desktop: Ayuda → Vincular con Android (pruebas). Activa LAN, selecciona su dirección y crea un código de invitación o reconexión. Pégalo aquí.", 14f)
        status = label("Preparando perfil…").apply { id = R.id.pairing_status }
        fun button(id: Int, text: String, action: () -> Unit) {
            val view = Button(this).apply {
                this.id = id
                this.text = text
                isAllCaps = false
                setOnClickListener { action() }
            }
            buttons[id] = view
            column.addView(view, wrap())
        }
        button(R.id.pairing_create_profile, "Crear perfil de pruebas") { controller?.createProfile() }
        button(R.id.pairing_load_profile, "Cargar perfil existente") { controller?.loadProfile() }
        button(R.id.pairing_discover, "Buscar Desktop en la red") {
            if (discovery != null) stopDiscovery() else withLocalNetworkAccess { startDiscovery() }
        }
        discoveryStatus = label("La búsqueda es opcional. El código de Desktop ya incluye su dirección.", 14f)
            .apply { id = R.id.pairing_discovery_status }
        button(R.id.pairing_discovered, "Elegir Desktop encontrado") { chooseDiscoveredEndpoint() }
        lanHost = EditText(this).apply {
            id = R.id.pairing_lan_host
            hint = "Dirección IP local (opcional)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(45))
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        column.addView(lanHost, wrap())
        code = EditText(this).apply {
            id = R.id.pairing_bootstrap_input
            hint = "Código de invitación de Desktop"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            isSingleLine = false
            maxLines = 4
            filters = arrayOf(InputFilter.LengthFilter(4096))
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            contentDescription = "Código de invitación de Desktop"
        }
        column.addView(code, wrap())
        fun connect(reconnect: Boolean) {
            withLocalNetworkAccess {
                val bootstrap = code.text.toString()
                code.text.clear()
                sas.text = ""
                stopDiscovery()
                controller?.connect(bootstrap, reconnect, lanHost.text.toString())
            }
        }
        button(R.id.pairing_connect, "Vincular con Desktop") { connect(false) }
        button(R.id.pairing_reconnect, "Reconectar con Desktop verificado") { connect(true) }
        button(R.id.pairing_cancel, "Cancelar") {
            dismissSas()
            stopDiscovery()
            controller?.cancel()
        }
        button(R.id.pairing_disconnect, "Cerrar conexión") {
            dismissSas()
            stopDiscovery()
            pendingNetworkAction = null
            code.text.clear()
            sas.text = ""
            controller?.disconnect()
        }
        sas = label("", 21f).apply { id = R.id.pairing_sas }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(column, wrap())
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(scroll)
        update(PairingLabUiStatus.NO_PROFILE)
    }

    override fun onStart() {
        super.onStart()
        if (Build.VERSION.SDK_INT < 33) {
            status.text = "Esta prueba de emparejamiento requiere Android 13 o posterior."
            buttons.values.forEach { it.isEnabled = false }
            return
        }
        active = true
        val epoch = ++generation
        val owner = try {
            DebugConnectionOwner.get(applicationContext)
        } catch (_: IllegalStateException) {
            status.text = "La conexión anterior sigue cerrándose. Vuelve a intentarlo o reinicia la app."
            buttons.values.forEach { it.isEnabled = false }
            return
        }
        controller = owner
        uiLease = owner.attachUi(object : DebugConnectionUi {
            override fun onStatus(status: PairingLabUiStatus) {
                runOnUiThread { if (active && generation == epoch) update(status) }
            }
            override fun requestSasApproval(choices: List<SasEmoji>): CompletableFuture<LocalDecision> {
                val future = CompletableFuture<LocalDecision>()
                future.whenComplete { _, _ ->
                    runOnUiThread {
                        if (decision === future) {
                            dialog?.dismiss()
                            dialog = null
                            decision = null
                        }
                    }
                }
                runOnUiThread {
                    if (future.isDone || !active || generation != epoch || isFinishing || isDestroyed) {
                        future.complete(LocalDecision.CANCEL)
                    } else {
                        showSas(choices, future)
                    }
                }
                return future
            }
        })
    }

    override fun onStop() {
        active = false
        generation++
        pendingNetworkAction = null
        stopDiscovery()
        dismissSas()
        uiLease?.close()
        uiLease = null
        controller = null
        code.text.clear()
        lanHost.text.clear()
        sas.text = ""
        super.onStop()
    }

    private fun withLocalNetworkAccess(action: () -> Unit) {
        if (!active || networkBusy) return
        val permission = when {
            Build.VERSION.SDK_INT >= 37 -> "android.permission.ACCESS_LOCAL_NETWORK"
            Build.VERSION.SDK_INT == 36 -> "android.permission.NEARBY_WIFI_DEVICES"
            else -> null
        }
        if (permission == null || ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED) {
            action()
        } else if (pendingNetworkAction == null) {
            pendingNetworkAction = action
            status.text = "Autoriza la red local para buscar o conectar con Desktop."
            localNetworkPermission.launch(permission)
        }
    }

    private fun startDiscovery() {
        stopDiscovery()
        val epoch = ++discoveryGeneration
        discoveryStatus.text = "Buscando servicios de Desktop…"
        discovery = DebugLanDiscovery(applicationContext, object : DebugLanDiscovery.Listener {
            override fun onEndpointsChanged(endpoints: List<LanPeerEndpoint>) {
                if (!active || discoveryGeneration != epoch) return
                discoveredEndpoints = endpoints
                buttons[R.id.pairing_discovered]?.isEnabled = !networkBusy && endpoints.isNotEmpty()
                discoveryStatus.text = if (endpoints.isEmpty()) "Buscando Desktop. Si no aparece, pega su código directamente."
                    else "Encontrados: ${endpoints.size}. Elegir una dirección no autoriza un dispositivo."
            }
            override fun onError() {
                if (!active || discoveryGeneration != epoch) return
                stopDiscovery()
                discoveryStatus.text = "No se pudo usar el descubrimiento. Pega el código o introduce la dirección IP de Desktop."
            }
        }).also { it.start() }
        buttons[R.id.pairing_discover]?.text = "Detener búsqueda"
    }

    private fun stopDiscovery() {
        discoveryGeneration++
        discoveryDialog?.dismiss()
        discoveryDialog = null
        val previous = discovery
        discovery = null
        previous?.close()
        discoveredEndpoints = emptyList()
        buttons[R.id.pairing_discovered]?.isEnabled = false
        buttons[R.id.pairing_discover]?.text = "Buscar Desktop en la red"
        if (::discoveryStatus.isInitialized) discoveryStatus.text = "Puedes conectar pegando el código de Desktop."
    }

    private fun chooseDiscoveredEndpoint() {
        val endpoints = discoveredEndpoints.toList()
        if (endpoints.isEmpty() || networkBusy) return
        discoveryDialog?.dismiss()
        discoveryDialog = AlertDialog.Builder(this)
            .setTitle("Direcciones encontradas en la red")
            .setItems(endpoints.map { "${it.serviceName} · ${it.host}:${it.port}" }.toTypedArray()) { _, index ->
                endpoints.getOrNull(index)?.let { lanHost.setText(it.host) }
            }
            .setNegativeButton("Cancelar", null)
            .create().also { it.show() }
    }

    private fun showSas(items: List<SasEmoji>, future: CompletableFuture<LocalDecision>) {
        dismissSas()
        if (items.size != 7) {
            future.complete(LocalDecision.REJECT)
            return
        }
        decision = future
        val display = items.mapIndexed { index, item -> "${index + 1}. ${item.emoji}  ${item.name}" }.joinToString("\n")
        sas.text = display
        dialog = AlertDialog.Builder(this)
            .setTitle("Compara los siete emojis")
            .setMessage("Deben coincidir los siete y su orden con la pantalla de Desktop. Confirma también allí.\n\n$display")
            .setNegativeButton("No coinciden") { _, _ -> future.complete(LocalDecision.REJECT) }
            .setNeutralButton("Cancelar") { _, _ -> future.complete(LocalDecision.CANCEL) }
            .setPositiveButton("Los siete coinciden") { _, _ -> future.complete(LocalDecision.ACCEPT) }
            .setOnCancelListener { future.complete(LocalDecision.CANCEL) }
            .create().also { prompt ->
                prompt.setOnDismissListener {
                    if (!future.isDone) future.complete(LocalDecision.CANCEL)
                    if (decision === future) decision = null
                }
                prompt.show()
                prompt.getButton(AlertDialog.BUTTON_POSITIVE).id = R.id.pairing_confirm
                prompt.getButton(AlertDialog.BUTTON_NEGATIVE).id = R.id.pairing_reject
            }
    }

    private fun dismissSas() {
        decision?.complete(LocalDecision.CANCEL)
        decision = null
        dialog?.dismiss()
        dialog = null
    }

    private fun update(value: PairingLabUiStatus) {
        if (value in setOf(PairingLabUiStatus.PROFILE_READY, PairingLabUiStatus.TRUSTED, PairingLabUiStatus.RECONNECTED)) profileLoaded = true
        if (value in setOf(PairingLabUiStatus.NO_PROFILE, PairingLabUiStatus.PROFILE_ERROR, PairingLabUiStatus.TRUST_ERROR)) profileLoaded = false
        if (value in setOf(PairingLabUiStatus.CLOSING, PairingLabUiStatus.CLOSED, PairingLabUiStatus.CANCELLED)) {
            dismissSas()
            code.text.clear()
            sas.text = ""
        }
        val running = value in setOf(PairingLabUiStatus.MAINTENANCE, PairingLabUiStatus.LOADING_PROFILE, PairingLabUiStatus.CONNECTING, PairingLabUiStatus.HANDSHAKE, PairingLabUiStatus.VERIFYING_IDENTITY, PairingLabUiStatus.AWAITING_SAS, PairingLabUiStatus.CONFIRMING, PairingLabUiStatus.SAVING_TRUST, PairingLabUiStatus.CLOSING)
        networkBusy = running
        code.isEnabled = !running
        lanHost.isEnabled = !running
        buttons.forEach { (id, button) ->
            button.isEnabled = when (id) {
                R.id.pairing_connect, R.id.pairing_reconnect -> !running && profileLoaded
                R.id.pairing_cancel -> running && value != PairingLabUiStatus.CLOSING
                R.id.pairing_disconnect -> true
                R.id.pairing_discovered -> !running && discoveredEndpoints.isNotEmpty()
                R.id.pairing_create_profile -> !running && value == PairingLabUiStatus.NO_PROFILE
                else -> !running
            }
        }
        status.text = when (value) {
            PairingLabUiStatus.NO_PROFILE -> "Crea el perfil de pruebas para empezar."
            PairingLabUiStatus.PROFILE_READY -> "Perfil cargado. Pega una invitación nueva de Desktop."
            PairingLabUiStatus.PROFILE_ERROR -> "El perfil falta o no es válido. No se generó un sustituto."
            PairingLabUiStatus.TRUST_ERROR -> "No se pudo abrir o guardar el registro de confianza de Android. No se completó el emparejamiento."
            PairingLabUiStatus.MAINTENANCE -> "Eliminando los datos del perfil de vinculación…"
            PairingLabUiStatus.LOADING_PROFILE -> "Abriendo el perfil y comprobando el registro de confianza…"
            PairingLabUiStatus.CONNECTING -> "Conectando con Desktop…"
            PairingLabUiStatus.HANDSHAKE -> "Estableciendo el canal Noise…"
            PairingLabUiStatus.VERIFYING_IDENTITY -> "Verificando identidades y firmas…"
            PairingLabUiStatus.AWAITING_SAS -> "Compara los siete emojis con Desktop."
            PairingLabUiStatus.CONFIRMING -> "Esperando confirmaciones autenticadas…"
            PairingLabUiStatus.SAVING_TRUST -> "Guardando el dispositivo verificado…"
            PairingLabUiStatus.TRUSTED -> "Desktop verificado y guardado en este perfil de pruebas."
            PairingLabUiStatus.RECONNECTED -> "Reconexión autenticada con el mismo Desktop."
            PairingLabUiStatus.REJECTED -> "Emparejamiento rechazado."
            PairingLabUiStatus.EXPIRED -> "La invitación caducó. Crea otra en Desktop."
            PairingLabUiStatus.CANCELLED -> "Emparejamiento cancelado."
            PairingLabUiStatus.TIMED_OUT -> "Se agotó el tiempo. Crea una invitación nueva."
            PairingLabUiStatus.INVALID_CODE -> "Código inválido. Copia el código completo o escanea su QR."
            PairingLabUiStatus.NEEDS_PAIRING -> "Desktop no está autorizado en este perfil. Usa una invitación de vinculación nueva y verifica los siete emojis."
            PairingLabUiStatus.WRONG_DEVICE -> "El código no corresponde al dispositivo seleccionado."
            PairingLabUiStatus.FAILED -> "No se pudo completar el emparejamiento. Comprueba el código y Desktop."
            PairingLabUiStatus.TURN_UNAVAILABLE -> "TURN no está configurado o no pudo entregar credenciales. Revisa la configuración de retransmisión."
            PairingLabUiStatus.CONNECTION_ERROR -> "No se pudo abrir el canal con Desktop. Crea un código nuevo en Desktop y vuelve a pegarlo aquí. El perfil se conserva."
            PairingLabUiStatus.CLOSING -> "Cerrando la conexión y cancelando el intento…"
            PairingLabUiStatus.CLOSED -> "Conexión cerrada. Puedes pegar una invitación nueva; los datos del perfil se conservan."
        }
    }

    private fun wrap() = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}
