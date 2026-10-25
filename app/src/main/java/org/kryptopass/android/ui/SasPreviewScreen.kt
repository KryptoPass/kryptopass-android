package org.kryptopass.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.kryptopass.core.protocol.MatrixSasCatalog

private enum class SasPreviewSequence(val label: String, val indices: List<Int>) {
    VARIED("Variada", listOf(0, 14, 27, 31, 46, 54, 63)),
    LONG_NAMES("Nombres largos", listOf(36, 41, 61, 53, 49, 6, 37)),
    REPEATED("Repetidos", listOf(1, 1, 46, 46, 1, 46, 1)),
}

/** Local presentation state only: no pairing session, decisions or trust are sent to a backend. */
@Composable
fun SasPreviewScreen() {
    val extended = LocalKryptoColors.current
    var selectedSequence by rememberSaveable { mutableIntStateOf(0) }
    var rotation by rememberSaveable { mutableIntStateOf(0) }
    var showDialog by rememberSaveable { mutableStateOf(true) }
    var lastDecision by rememberSaveable { mutableStateOf<String?>(null) }
    var animateReveal by rememberSaveable { mutableStateOf(true) }
    val sequence = SasPreviewSequence.entries[selectedSequence]
    val choices = remember(selectedSequence, rotation) {
        sequence.indices.map { MatrixSasCatalog.at((it + rotation) % MatrixSasCatalog.entries.size) }
    }

    PageBody {
        InfoCard("Simulador local · Sin vincular dispositivos.")
        SectionTitle("Secuencia de ejemplo")
        ToggleRow(
            title = "Animar al abrir",
            checked = animateReveal,
            subtitle = "Respeta la escala de animaciones del sistema.",
            onChecked = { animateReveal = it },
        )
        KryptoCard {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(
                    choices.joinToString(" ") { it.emoji },
                    fontSize = 28.sp,
                    modifier = Modifier.fillMaxWidth(),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SasPreviewSequence.entries.forEachIndexed { index, example ->
                        ChoiceRow(example.label, selectedSequence == index) {
                            selectedSequence = index
                            rotation = 0
                            lastDecision = null
                        }
                    }
                }
                OutlinedButton(
                    onClick = {
                        rotation = (rotation + 7) % MatrixSasCatalog.entries.size
                        lastDecision = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Cambiar emojis")
                }
            }
        }
        Button(
            onClick = { showDialog = true; lastDecision = null },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Outlined.EmojiEmotions, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text("Abrir verificación")
        }
        lastDecision?.let { decision ->
            KryptoCard {
                Text("Resultado de prueba", fontWeight = FontWeight.SemiBold, color = extended.textPrimary)
                Spacer(Modifier.height(8.dp))
                Text(
                    when (DeviceSasDecision.valueOf(decision)) {
                        DeviceSasDecision.ACCEPT -> "Has confirmado que los siete emojis coinciden."
                        DeviceSasDecision.REJECT -> "Has indicado que los emojis no coinciden."
                        DeviceSasDecision.CANCEL -> "Has cancelado la verificación."
                    },
                    color = extended.textSecondary,
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (showDialog) {
        SasVerificationDialog(choices, animateReveal = animateReveal) { decision ->
            lastDecision = decision.name
            showDialog = false
        }
    }
}
