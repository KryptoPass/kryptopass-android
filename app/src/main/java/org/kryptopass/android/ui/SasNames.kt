package org.kryptopass.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringArrayResource
import org.kryptopass.android.R
import org.kryptopass.core.protocol.SasEmoji

/** The name of a comparison emoji in the app's language; the catalog's own name if it is unknown. */
@Composable
internal fun sasName(item: SasEmoji): String = stringArrayResource(R.array.sas_names).getOrNull(item.index) ?: item.name
