package org.kryptopass.android.autofill

import android.app.assist.AssistStructure
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState.DOMAIN_STATE_VERIFIED
import android.os.Build
import android.view.View
import android.view.autofill.AutofillId
import java.security.MessageDigest
import org.kryptopass.autofill.Caller
import org.kryptopass.autofill.FormNode

/** What Android says of the screen of another app, for :kp-autofill to understand it. */
internal object FormReader {
    fun nodes(structure: AssistStructure): List<FormNode<AutofillId>> = (0 until structure.windowNodeCount).map { node(structure.getWindowNodeAt(it).rootViewNode, 0) }

    private fun node(view: AssistStructure.ViewNode, depth: Int): FormNode<AutofillId> {
        val asks = view.importantForAutofill
        val hidden = asks == View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        val html = view.htmlInfo
        return FormNode(
            id = view.autofillId.takeIf { !hidden && asks != View.IMPORTANT_FOR_AUTOFILL_NO && view.autofillType == View.AUTOFILL_TYPE_TEXT && view.visibility == View.VISIBLE },
            children = if (hidden || depth > MAX_DEPTH) emptyList() else (0 until view.childCount).map { node(view.getChildAt(it), depth + 1) },
            focused = view.isFocused, hints = view.autofillHints.orEmpty().filterNotNull(), inputType = view.inputType, className = view.className.orEmpty(),
            label = listOfNotNull(view.hint, view.contentDescription).joinToString(" "), entry = view.idEntry.orEmpty(), entryPackage = view.idPackage.orEmpty(),
            tag = html?.tag?.lowercase(), attributes = html?.attributes.orEmpty().filter { it.first?.lowercase() in ATTRIBUTES }.associate { it.first.lowercase() to it.second.orEmpty().lowercase() },
            domain = view.webDomain, scheme = view.webScheme, written = { view.text?.toString() },
        )
    }

    /** An app that Android does not let see has no certificates nor sites, and then it is not trusted for anything. */
    fun caller(context: Context, name: String): Caller {
        val certificates = try {
            context.packageManager.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners.orEmpty()
                .map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).toHexString() }.toSet()
        } catch (_: PackageManager.NameNotFoundException) { emptySet() }
        return Caller(name, certificates, hosts(context, name))
    }

    /** The sites that said of themselves that they are of this app. Android checks it with each site when it is installed. */
    private fun hosts(context: Context, name: String): Set<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return emptySet()
        val state = try { context.getSystemService(DomainVerificationManager::class.java)?.getDomainVerificationUserState(name) } catch (_: PackageManager.NameNotFoundException) { null }
        return state?.hostToStateMap.orEmpty().filterValues { it == DOMAIN_STATE_VERIFIED }.keys.map { it.removePrefix("*.") }.toSet()
    }

    private val ATTRIBUTES = setOf("type", "name", "id", "autocomplete")
    private const val MAX_DEPTH = 200
}
