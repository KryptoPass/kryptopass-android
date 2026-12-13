package org.kryptopass.peers

import com.squareup.wire.Message
import org.kryptopass.protocol.v1.ApprovalCancel
import org.kryptopass.protocol.v1.ApprovalRequest
import org.kryptopass.protocol.v1.ApprovalResponse
import org.kryptopass.protocol.v1.KeyTransferAbort
import org.kryptopass.protocol.v1.KeyTransferChunk
import org.kryptopass.protocol.v1.KeyTransferComplete
import org.kryptopass.protocol.v1.KeyTransferOffer
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.NoiseHandshake
import org.kryptopass.protocol.v1.PairingAbort
import org.kryptopass.protocol.v1.PairingComplete
import org.kryptopass.protocol.v1.PairingConfirmation
import org.kryptopass.protocol.v1.PairingHello
import org.kryptopass.protocol.v1.PairingIdentity
import org.kryptopass.protocol.v1.SessionClose
import org.kryptopass.protocol.v1.SessionHello
import org.kryptopass.protocol.v1.SessionPing
import org.kryptopass.protocol.v1.SessionPong
import org.kryptopass.protocol.v1.SyncAck
import org.kryptopass.protocol.v1.SyncChunk
import org.kryptopass.protocol.v1.SyncCommit
import org.kryptopass.protocol.v1.SyncHello
import org.kryptopass.protocol.v1.SyncManifest
import org.kryptopass.protocol.v1.SyncRequest
import org.kryptopass.protocol.v1.SyntheticKeyAbort
import org.kryptopass.protocol.v1.SyntheticKeyChunk
import org.kryptopass.protocol.v1.SyntheticKeyComplete
import org.kryptopass.protocol.v1.SyntheticKeyDecision
import org.kryptopass.protocol.v1.SyntheticKeyOffer
import org.kryptopass.protocol.v1.SyntheticKeyReceipt
import org.kryptopass.protocol.v1.VaultKeys
import org.kryptopass.protocol.v1.RouteAnnouncement

/**
 * Turns the payload bytes the shared core already validated into the app's generated Wire message.
 * The core checks every field; this only picks the Wire class for the message type.
 */
internal object WirePayloads {
    fun decode(type: MessageType, payload: ByteArray): Message<*, *> = when (type) {
        MessageType.MESSAGE_TYPE_PAIRING_HELLO -> PairingHello.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_NOISE_HANDSHAKE -> NoiseHandshake.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_PAIRING_IDENTITY -> PairingIdentity.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_PAIRING_CONFIRMATION -> PairingConfirmation.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_PAIRING_COMPLETE -> PairingComplete.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_PAIRING_ABORT -> PairingAbort.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_SYNC_HELLO -> SyncHello.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_SYNC_MANIFEST -> SyncManifest.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_SYNC_REQUEST -> SyncRequest.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_SYNC_CHUNK -> SyncChunk.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_SYNC_COMMIT -> SyncCommit.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_SYNC_ACK -> SyncAck.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_KEY_TRANSFER_OFFER -> KeyTransferOffer.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_KEY_TRANSFER_CHUNK -> KeyTransferChunk.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_KEY_TRANSFER_COMPLETE -> KeyTransferComplete.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_KEY_TRANSFER_ABORT -> KeyTransferAbort.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_OFFER -> SyntheticKeyOffer.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_DECISION -> SyntheticKeyDecision.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK -> SyntheticKeyChunk.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_COMPLETE -> SyntheticKeyComplete.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_RECEIPT -> SyntheticKeyReceipt.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT -> SyntheticKeyAbort.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_SESSION_HELLO -> SessionHello.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_SESSION_PING -> SessionPing.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_SESSION_PONG -> SessionPong.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_SESSION_CLOSE -> SessionClose.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_VAULT_KEYS -> VaultKeys.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_APPROVAL_REQUEST -> ApprovalRequest.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_APPROVAL_RESPONSE -> ApprovalResponse.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_APPROVAL_CANCEL -> ApprovalCancel.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_ROUTE_ANNOUNCEMENT -> RouteAnnouncement.ADAPTER.decode(payload)
        MessageType.MESSAGE_TYPE_PAIRING_INVITE,
        MessageType.MESSAGE_TYPE_UNSPECIFIED,
        -> throw PairingException(PairingErrorCode.PROTOCOL)
    }
}
