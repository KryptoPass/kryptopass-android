# pairing-lab

Experimental Kotlin/JVM Noise XX pairing adapter for the debug-only Android
integration with the Rust Desktop interop host. This module is not a production
backend and does not persist private keys or trust records.

The public API is in `org.kryptopass.pairinglab`. Calls to
`PairingLabClient.pair` and `reconnect` are synchronous and must run off the UI
thread. The caller supplies a bounded framed transport, local approval flow,
cancellation token, and profile-bound `TrustRepository`. `EstablishedSession`
retains ownership of the open transport and Noise channel until `close()`.

`LabIdentity` private bytes exist only in memory. `exportRecord()` produces the
Desktop-compatible `KPID` record; callers must store it only through an
explicit encrypted profile-storage mechanism and wipe the returned copy after
use. This module deliberately provides no plaintext storage fallback.

Pairing is committed only after both authenticated `PairingComplete` readiness
messages. That exchange does not attest that the peer's separate database has
committed. Reconnect never creates or repairs trust and requires exact Ed25519
and X25519 key matches. Abort delivery is best-effort; a dropped or closed link
may expose only transport closure to the other endpoint.

The module uses Torann's Noise XX backend and Bouncy Castle's Ed25519
implementation. It is experimental; key zeroization is best-effort across JVM
and library copies. No sync or private OpenPGP key transfer is implemented.
