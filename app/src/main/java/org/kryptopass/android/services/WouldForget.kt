package org.kryptopass.android.services

import org.kryptopass.android.R
import org.kryptopass.android.platform.textOf
import org.kryptopass.screens.api.Outcome

/**
 * Another vault is not begun: the devices that lost their permission are not known and would come in again. The only way on
 * is to erase the data of the app, and the person has to know what goes with it.
 */
internal fun wouldForget(thereIsAVault: Boolean) = Outcome.Failed(textOf(if (thereIsAVault) R.string.app_would_forget_vault else R.string.app_would_forget))
