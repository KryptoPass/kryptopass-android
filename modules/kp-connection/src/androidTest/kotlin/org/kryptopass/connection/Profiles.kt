package org.kryptopass.connection

import android.content.Context

/** Deletes the identity of a test and everything around it. The one of the phone is not a test one, so it is refused. */
internal fun resetProfile(context: Context, profile: ProfileId): Boolean =
    profile.value.startsWith(IdentityStore.TEST_PROFILE_PREFIX) &&
        RecoveryMetadataStore(context, profile.value).clear() &&
        HostedRoomStore(context, profile.value).clear() &&
        DeviceNotes(context, profile).forget(null) &&
        IdentityStore(context).reset(profile) is SecurityResult.Success &&
        runCatching { TrustStore.reset(context, profile) }.isSuccess
