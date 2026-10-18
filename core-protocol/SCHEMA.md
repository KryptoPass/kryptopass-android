# Shared protocol schema

`src/main/proto/protocol.proto` is copied byte-for-byte from the desktop Rust crate at `crates/kp-protocol/proto/protocol.proto`. Its SHA-256 is recorded in `protocol-schema.sha256`, and Gradle's `verifyProtocolSchema` task checks the local copy without requiring the desktop checkout. The task is part of `check`.

The Kotlin module generates its message types from this file with Square Wire. A schema change is deliberate and shared: update the Rust and Kotlin copies together, refresh each recorded hash, then review both generated-wire integrations and implementations against the same contract. Do not edit either copy independently or change only the recorded digest.
