package org.kryptopass.android.services

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.kryptopass.android.R
import org.kryptopass.core.ffi.CharacterClass
import org.kryptopass.core.ffi.ConflictOrigin
import org.kryptopass.core.ffi.ConflictRule
import org.kryptopass.core.ffi.GeneratorAnalysis
import org.kryptopass.core.ffi.GeneratorConflict
import org.kryptopass.core.ffi.GeneratorException
import org.kryptopass.core.ffi.GeneratorKind
import org.kryptopass.core.ffi.GeneratorPlan
import org.kryptopass.core.ffi.GeneratorProfile
import org.kryptopass.core.ffi.GeneratorRequest
import org.kryptopass.core.ffi.analyzeGenerator
import org.kryptopass.core.ffi.generatorProfiles
import org.kryptopass.screens.api.Made
import org.kryptopass.screens.api.Outcome
import org.kryptopass.screens.api.SecretKind
import org.kryptopass.screens.api.SecretLanguage
import org.kryptopass.screens.api.SecretRecipe
import org.kryptopass.screens.api.Strength

/** The generator of the core, with the types and the words of the screens. It decides nothing about what is safe. */
internal class AppGenerator(private val context: Context, private val memory: LanguageMemory, private val scope: CoroutineScope) {
    /** @param conflicts why it is not what was asked for. @param plan null when there is nothing that follows it all. */
    private class Found(val plan: GeneratorPlan?, val site: String?, val conflicts: List<GeneratorConflict>)

    /** What a site admits. @param why what keeps it from the usual sizes. */
    private class Limits(val site: String?, val sizes: IntRange, val why: List<GeneratorConflict> = emptyList())

    private val profiles by lazy { generatorProfiles() }
    /** Working out what a request gives takes longer than generating from it. */
    private val found = LruCache<GeneratorRequest, Found>(CACHED)

    /** Works out the usual ones before anybody asks for them. */
    fun start() { scope.launch(Dispatchers.Default) { SecretKind.entries.forEach { find(request(SecretRecipe(it), 0, null)) } } }

    /** The one for any site, that of the phone, and the rest by name. */
    fun languages(kind: SecretKind): List<SecretLanguage> {
        val own = phoneLanguages()
        fun place(profile: GeneratorProfile) = if (profile.language == null) -1 else own.indexOf(profile.language).let { if (it < 0) own.size else it }
        return of(kind).sortedWith(compareBy({ place(it) }, { it.shownName })).map { SecretLanguage(it.id, it.shownName) }
    }

    /** Each language by its own name, and `pt` by the one it has in Brazil, where most of those who speak it are. */
    private val GeneratorProfile.shownName get() = when (language) {
        null -> context.getString(R.string.generator_universal)
        "pt" -> context.getString(R.string.generator_brazilian)
        else -> name
    }

    /** Only what was chosen: the one that the phone suggested goes on following the phone. */
    fun used(recipe: SecretRecipe) {
        val chosen = recipe.language?.takeIf { id -> of(recipe.kind).any { it.id == id } } ?: return
        if (chosen != memory.of(recipe.kind.name)) scope.launch { if (!memory.used(recipe.kind.name, chosen)) Log.w(TAG, "Language not kept") }
    }

    suspend fun make(recipe: SecretRecipe, address: String?): Outcome<Made> = withContext(Dispatchers.Default) {
        val began = SystemClock.elapsedRealtimeNanos()
        val base = recipe.kind.sizes
        val site = address?.trim()?.takeIf { it.isNotEmpty() }
        val known = if (site == null) Limits(null, base) else limits(recipe, site)
        ensureActive()
        val follows = recipe.followSite && known.site != null
        val limits = if (follows) known else Limits(known.site, base)
        val result = find(request(recipe, limits.size(recipe), site.takeIf { follows }))
        ensureActive()
        val plan = result.plan ?: return@withContext Outcome.Failed(refusal(result, recipe))
        val bytes = try { plan.generate() } catch (failure: GeneratorException) {
            Log.w(TAG, "Not generated reason=${failure.javaClass.simpleName}")
            return@withContext Outcome.Failed(context.getString(R.string.generator_failed))
        }
        try {
            val size = plan.size().toInt()
            // The core warns when a site leaves a password too short. A phrase was cut here, to what fits. When it is short only
            // because the person said so there is no warning: how strong it is shows under it.
            val cut = recipe.kind == SecretKind.Phrase && size < (recipe.size ?: recipe.kind.usual).coerceAtMost(recipe.kind.usual)
            val why = if (cut) limits.why else result.conflicts
            Log.d(TAG, "Generated kind=${recipe.kind} size=$size site=$follows us=${(SystemClock.elapsedRealtimeNanos() - began) / 1000}")
            Outcome.Done(Made(
                String(bytes, Charsets.UTF_8), size, limits.sizes, profile(recipe).takeIf { recipe.kind != SecretKind.Pin },
                plan.strength.takeIf { recipe.kind != SecretKind.Pin }, known.site, why.takeIf { follows && it.isNotEmpty() }?.let { explain(it, known.site, recipe) },
            ))
        } finally {
            bytes.fill(0)
        }
    }

    // What is asked of the core

    private fun of(kind: SecretKind) = profiles.filter { it.kind == kind.core }

    private fun profile(recipe: SecretRecipe): String {
        val all = of(recipe.kind)
        fun known(id: String?) = all.firstOrNull { it.id == id }?.id
        // Letters of a language are not for every site, so a password only has them if the person wants. Words have to be of one.
        return known(recipe.language) ?: known(memory.of(recipe.kind.name)) ?: all.firstOrNull { it.language == null }?.id
            ?: (phoneLanguages() + "en").firstNotNullOf { language -> all.firstOrNull { it.language == language }?.id }
    }

    private fun phoneLanguages(): List<String> = context.resources.configuration.locales.let { all -> List(all.size()) { all[it].language } }.distinct()

    /** @param size 0 for the one of the profile, as much as the site admits. */
    private fun request(recipe: SecretRecipe, size: Int, address: String?): GeneratorRequest {
        val password = recipe.kind == SecretKind.Password
        return GeneratorRequest(profile(recipe), size.toUInt(), if (!password) emptyList() else buildList {
            if (!recipe.capitals) add(CharacterClass.UPPERCASE)
            if (!recipe.digits) add(CharacterClass.DIGITS)
            if (!recipe.symbols) add(CharacterClass.SYMBOLS)
        }, if (password) recipe.excluded else "", address)
    }

    private fun find(request: GeneratorRequest): Found = found[request] ?: when (val analysis = analyzeGenerator(request)) {
        is GeneratorAnalysis.Ready -> Found(analysis.plan, analysis.site, emptyList())
        is GeneratorAnalysis.Reduced -> Found(analysis.plan, analysis.site, analysis.reasons)
        is GeneratorAnalysis.Impossible -> Found(null, analysis.site, analysis.conflicts)
        GeneratorAnalysis.TooComplex -> Found(null, null, emptyList())
    }.also { found.put(request, it) }

    /** The core says the limits of a site only when something goes over them, so it is asked for the ends. */
    private fun limits(recipe: SecretRecipe, address: String): Limits {
        // What the person took out changes no length.
        val plain = SecretRecipe(recipe.kind, language = recipe.language)
        val base = recipe.kind.sizes
        val most = find(request(plain, base.last, address))
        val site = most.site ?: return Limits(null, base)
        if (recipe.kind == SecretKind.Phrase) {
            // The limit is in characters, and each word has its own.
            val fits = base.reversed().firstOrNull { find(request(plain, it, address)).plan != null } ?: return Limits(site, base)
            return Limits(site, base.first..fits, if (fits < base.last) most.conflicts else emptyList())
        }
        val conflicts = most.conflicts + find(request(plain, base.first, address)).conflicts
        val lengths = conflicts.map { it.rule }.filterIsInstance<ConflictRule.LengthRange>()
        val last = lengths.mapNotNull { it.max?.toInt() }.minOrNull()?.coerceIn(1, base.last) ?: base.last
        val first = lengths.mapNotNull { it.min?.toInt() }.maxOrNull()?.coerceAtLeast(base.first) ?: base.first
        return Limits(site, first.coerceAtMost(last)..last, conflicts)
    }

    /** The size to ask for. Where the site does not reach what is advised, the core is left to say so. */
    private fun Limits.size(recipe: SecretRecipe): Int {
        if (recipe.kind == SecretKind.Phrase) return (recipe.size ?: recipe.kind.usual).coerceIn(sizes)
        val asked = recipe.size ?: return 0
        return if (recipe.kind == SecretKind.Password && asked > sizes.last && sizes.last < ADVISED) 0 else asked.coerceIn(sizes)
    }

    // How it is said

    private val GeneratorPlan.strength get() = entropyBits().let { if (it < 50) Strength.Weak else if (it < 70) Strength.Fair else if (it < 100) Strength.Strong else Strength.VeryStrong }

    private fun refusal(found: Found, recipe: SecretRecipe): String = when {
        found.conflicts.isEmpty() -> context.getString(R.string.generator_too_complex)
        found.site == null && recipe.excluded.isNotEmpty() -> context.getString(R.string.generator_nothing_left)
        else -> explain(found.conflicts, found.site, recipe)
    }

    /** That a phrase does not fit says less than why, so that goes the last. */
    private fun explain(conflicts: List<GeneratorConflict>, site: String?, recipe: SecretRecipe): String =
        conflicts.sortedBy { it.rule is ConflictRule.KindMismatch }.firstNotNullOfOrNull { explain(it, site, recipe) }
            ?: if (site == null) context.getString(R.string.generator_more_kinds) else context.getString(R.string.generator_site_others, site)

    private fun explain(conflict: GeneratorConflict, site: String?, recipe: SecretRecipe): String? {
        val rule = conflict.rule
        if (rule is ConflictRule.QuotasExceedLength) return context.resources.getQuantityString(R.plurals.generator_needed, rule.needed.toInt(), rule.needed.toInt())
        if (site == null) return null
        if (conflict.origin == ConflictOrigin.SITE) return context.getString(R.string.generator_site_contradicts, site)
        return when (rule) {
            is ConflictRule.LengthRange -> {
                val (min, max) = rule.min?.toInt() to rule.max?.toInt()
                val short = recipe.kind != SecretKind.Phrase && min != null && (recipe.size ?: recipe.kind.usual) < min
                if (short) context.resources.getQuantityString(R.plurals.generator_site_least, min, site, min)
                else max?.let { context.resources.getQuantityString(R.plurals.generator_site_most, it, site, it) }
            }
            is ConflictRule.KindMismatch -> context.getString(if (recipe.kind == SecretKind.Pin) R.string.generator_site_no_pin else R.string.generator_site_no_phrase, site)
            else -> null
        }
    }

    private val SecretKind.core get() = when (this) { SecretKind.Password -> GeneratorKind.PASSWORD; SecretKind.Phrase -> GeneratorKind.PASSPHRASE; SecretKind.Pin -> GeneratorKind.PIN }
    private val SecretKind.sizes get() = when (this) { SecretKind.Password -> 8..64; SecretKind.Phrase -> 3..10; SecretKind.Pin -> 4..12 }
    /** The one that the profiles give by themselves. */
    private val SecretKind.usual get() = if (this == SecretKind.Password) 20 else 6

    private companion object {
        const val TAG = "KryptoPassTools"
        const val CACHED = 128
        /** Under this the profiles of the core ask for a warning. */
        const val ADVISED = 16
    }
}
