package com.opendroid.ai.core.actions

import android.content.Context
import android.content.Intent
import java.util.Locale

data class InstalledAppCandidate(
    val packageName: String,
    val label: String,
    val isLauncherApp: Boolean = true
)

sealed interface AppResolutionOutcome {
    data class Resolved(
        val candidate: InstalledAppCandidate,
        val matchKind: String
    ) : AppResolutionOutcome

    data class Ambiguous(
        val query: String,
        val candidates: List<InstalledAppCandidate>
    ) : AppResolutionOutcome

    data class NotFound(
        val query: String
    ) : AppResolutionOutcome
}

/**
 * Deterministic installed-app resolver that prioritizes exact label / package matches
 * (e.g., `"WhatsApp"` -> `com.whatsapp` over `"WhatsApp Business"` `com.whatsapp.w4b`)
 * and flags true ambiguity instead of picking an arbitrary package blindly.
 */
object InstalledAppResolver {

    fun queryInstalledApps(context: Context): List<InstalledAppCandidate> {
        val pm = context.packageManager
        val byPackage = LinkedHashMap<String, InstalledAppCandidate>()
        runCatching {
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolveInfos = pm.queryIntentActivities(mainIntent, 0)
            for (info in resolveInfos) {
                val pkg = info.activityInfo?.packageName?.trim().orEmpty()
                if (pkg.isEmpty()) continue
                val label = info.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
                if (!byPackage.containsKey(pkg)) {
                    byPackage[pkg] = InstalledAppCandidate(packageName = pkg, label = label, isLauncherApp = true)
                }
            }
        }
        return byPackage.values.toList()
    }

    fun resolve(
        query: String,
        installedApps: List<InstalledAppCandidate>,
        preferredPackageName: String? = null
    ): AppResolutionOutcome {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty() || installedApps.isEmpty()) {
            return AppResolutionOutcome.NotFound(cleanQuery)
        }

        val explicitPkg = preferredPackageName?.trim()?.takeIf { it.isNotEmpty() }
        if (explicitPkg != null) {
            installedApps.firstOrNull { it.packageName.equals(explicitPkg, ignoreCase = true) }?.let {
                return AppResolutionOutcome.Resolved(it, "explicit_package")
            }
        }

        val normQuery = normalize(cleanQuery)

        // Tier 1: Exact package name match
        installedApps.firstOrNull { it.packageName.equals(cleanQuery, ignoreCase = true) }?.let {
            return AppResolutionOutcome.Resolved(it, "exact_package")
        }

        // Tier 2: Exact normalized label match ("whatsapp" -> "WhatsApp" over "WhatsApp Business")
        val exactLabels = installedApps.filter { normalize(it.label) == normQuery }
        if (exactLabels.size == 1) {
            return AppResolutionOutcome.Resolved(exactLabels.first(), "exact_label")
        }
        if (exactLabels.size > 1) {
            val launcherExact = exactLabels.filter { it.isLauncherApp }
            return if (launcherExact.size == 1) {
                AppResolutionOutcome.Resolved(launcherExact.first(), "exact_launcher_label")
            } else {
                AppResolutionOutcome.Ambiguous(cleanQuery, exactLabels.take(4))
            }
        }

        // Tier 3: Token/prefix/alias match
        val prefixOrToken = installedApps.mapNotNull { candidate ->
            val normLabel = normalize(candidate.label)
            val labelTokens = tokenize(candidate.label)
            val score = when {
                normLabel.startsWith("$normQuery ") -> 92
                labelTokens.firstOrNull() == normQuery -> 90
                labelTokens.contains(normQuery) -> 84
                normLabel.contains(normQuery) -> 76
                candidate.packageName.lowercase(Locale.ROOT).endsWith(".$normQuery") -> 74
                else -> 0
            }
            if (score > 0) candidate to score else null
        }.sortedWith(
            compareByDescending<Pair<InstalledAppCandidate, Int>> { it.second }
                .thenByDescending { it.first.isLauncherApp }
                .thenBy { it.first.label.length }
        )

        if (prefixOrToken.isNotEmpty()) {
            val bestScore = prefixOrToken.first().second
            val tied = prefixOrToken.filter { it.second >= bestScore - 4 }.map { it.first }
            // Well-known distinct consumer-first disambiguator for bare "Chrome" vs "Samsung Internet"
            // or "WhatsApp" (exact matched above): if only 1 candidate leads clearly, resolve it;
            // if multiple apps share the same top tier, ask user cleanly.
            return if (tied.size == 1 || (prefixOrToken.size > 1 && prefixOrToken[0].second - prefixOrToken[1].second >= 10)) {
                AppResolutionOutcome.Resolved(prefixOrToken.first().first, "token_match")
            } else {
                AppResolutionOutcome.Ambiguous(cleanQuery, tied.take(4))
            }
        }

        // Tier 4: Fuzzy edit-distance recovery (<= 2 edits for ASR typos like "whatsap", "chrom")
        if (normQuery.length >= 4) {
            val fuzzy = installedApps.mapNotNull { candidate ->
                val normLabel = normalize(candidate.label)
                val dist = levenshtein(normQuery, normLabel)
                val maxDist = if (normQuery.length >= 7) 2 else 1
                if (dist <= maxDist) candidate to dist else null
            }.sortedBy { it.second }
            if (fuzzy.isNotEmpty()) {
                val bestDist = fuzzy.first().second
                val tied = fuzzy.filter { it.second == bestDist }.map { it.first }
                return if (tied.size == 1) {
                    AppResolutionOutcome.Resolved(tied.first(), "fuzzy_label_dist_$bestDist")
                } else {
                    AppResolutionOutcome.Ambiguous(cleanQuery, tied.take(4))
                }
            }
        }

        return AppResolutionOutcome.NotFound(cleanQuery)
    }

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9\s]"""), " ").replace(Regex("""\s+"""), " ").trim()

    private fun tokenize(value: String): List<String> =
        normalize(value).split(' ').filter { it.isNotBlank() }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            System.arraycopy(curr, 0, prev, 0, prev.size)
        }
        return prev[b.length]
    }
}
