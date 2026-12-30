package org.kryptopass.devices

import java.io.File
import java.util.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.kryptopass.sealedfile.DisposableFile
import org.kryptopass.sealedfile.Kept

/**
 * The only owner of [file]. There can be only one for a file while its [scope] lives, and it starts to read at once.
 *
 * @param earlier what there is without a file. It is asked once.
 */
class FileDeviceCards(file: File, private val scope: CoroutineScope, earlier: () -> Cards) : DeviceCards {
    // Losing them protects nothing, so a damaged file is replaced and nobody is asked.
    private val disk = DisposableFile(
        file, scope, CardsCodec.FORMAT, empty = KeptCards(), show = ::shownAs,
        absent = {
            try {
                KeptCards(earlier())
            } catch (failure: Exception) {
                LOG.warning("Earlier cards not read error=${failure.javaClass.simpleName}")
                KeptCards()
            }
        },
    )
    override val state: StateFlow<CardsState> = disk.state

    override suspend fun change(edit: (Cards) -> Cards): Boolean = disk.change { it.copy(cards = edit(it.cards)) }

    override fun note(edit: (Cards) -> Cards) {
        // Undispatched: it takes its place in the queue before the next call can.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                if (!change(edit)) LOG.warning("Card not noted reason=not_saved")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                LOG.warning("Card not noted error=${failure.javaClass.simpleName}")
            }
        }
    }

    private companion object {
        // There is no Android here; on the phone this ends in the system log.
        val LOG: Logger = Logger.getLogger("KryptoPassDevices")
    }
}

private fun shownAs(kept: Kept<KeptCards>): CardsState = when (kept) {
    Kept.Loading -> CardsState.Loading
    is Kept.Known -> CardsState.Known(kept.value.cards, kept.startedOver)
    Kept.Unknown -> CardsState.Unknown
}
