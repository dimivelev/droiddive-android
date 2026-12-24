package dev.droiddive.android.control

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.CancellationException
import java.util.Locale

/**
 * A resolved installed app that can be launched from a user/model supplied query.
 * [intent] already carries FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_RESET_TASK_IF_NEEDED.
 */
data class AppMatch(
    val label: String,
    val packageName: String,
    val intent: Intent,
)

/** Outcome of launching an app or opening a URL. Never thrown; always returned. */
data class AppLaunchOutcome(
    val ok: Boolean,
    val message: String,
    val packageName: String? = null,
) {
    companion object {
        fun success(message: String, packageName: String? = null): AppLaunchOutcome =
            AppLaunchOutcome(ok = true, message = message, packageName = packageName)

        fun failure(message: String, packageName: String? = null): AppLaunchOutcome =
            AppLaunchOutcome(ok = false, message = message, packageName = packageName)
    }
}

/**
 * W08: resolves launch intents for installed apps and opens apps / http(s) URLs.
 *
 * Decisions:
 * - Query matching order: exact package name (must look like a package and be installed),
 *   then exact launcher label (case-insensitive), then label prefix, then label contains.
 *   Ties are broken by shorter label, then alphabetically, then package name for determinism.
 * - Labels and queries have whitespace trimmed/collapsed so "You Tube" matches "YouTube"
 *   only by contains, while "Google  Maps" still matches "Google Maps".
 * - URLs are restricted to http/https with a non-blank host; every other scheme is rejected.
 * - All PackageManager/startActivity failures are caught and reported as failed outcomes.
 *
 * Risk / dependency: Android 11+ package visibility requires <queries> entries in the manifest
 * (launcher ACTION_MAIN/CATEGORY_LAUNCHER and http/https VIEW) owned by W02.
 */
class AppLauncher(context: Context) {
    private val appContext: Context = context.applicationContext ?: context
    private val packageManager: PackageManager = appContext.packageManager

    /**
     * Resolves [query] to a launchable Intent, or null when nothing matches.
     * The returned Intent includes NEW_TASK | RESET_TASK_IF_NEEDED.
     */
    fun resolveLaunchIntent(query: String): Intent? =
        try {
            resolveApp(query)?.intent
        } catch (_: Throwable) {
            null
        }

    /** Full resolution result including display label and package name. */
    fun resolveApp(query: String): AppMatch? {
        val cleaned = normalizeWhitespace(query)
        if (cleaned.isEmpty()) return null

        if (PACKAGE_NAME_REGEX.matches(cleaned) && isPackageInstalled(cleaned)) {
            val launchIntent = try {
                packageManager.getLaunchIntentForPackage(cleaned)
            } catch (_: Throwable) {
                null
            } ?: return null
            launchIntent.addFlags(LAUNCH_FLAGS)
            val label = appLabel(cleaned) ?: cleaned
            return AppMatch(label = label, packageName = cleaned, intent = launchIntent)
        }

        val queryLower = cleaned.lowercase(Locale.ROOT)
        val best = launcherActivities()
            .asSequence()
            .mapNotNull { info ->
                val activity = info.activityInfo ?: return@mapNotNull null
                val pkg = activity.packageName ?: return@mapNotNull null
                val activityName = activity.name ?: return@mapNotNull null
                val label = labelOf(info) ?: return@mapNotNull null
                Candidate(
                    label = label,
                    packageName = pkg,
                    activityName = activityName,
                    labelLower = label.lowercase(Locale.ROOT),
                )
            }
            .mapNotNull { candidate ->
                val rank = matchRank(candidate.labelLower, queryLower) ?: return@mapNotNull null
                rank to candidate
            }
            .sortedWith(
                compareBy<Pair<Int, Candidate>> { it.first }
                    .thenBy { it.second.labelLower.length }
                    .thenBy { it.second.labelLower }
                    .thenBy { it.second.packageName }
            )
            .firstOrNull()
            ?.second
            ?: return null

        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(best.packageName, best.activityName)
            .addFlags(LAUNCH_FLAGS)
        return AppMatch(label = best.label, packageName = best.packageName, intent = intent)
    }

    /** Opens the installed app matching [query]. [send] may refuse by throwing. */
    fun openApp(query: String, send: EffectSender): AppLaunchOutcome {
        val cleaned = normalizeWhitespace(query)
        if (cleaned.isEmpty()) {
            return AppLaunchOutcome.failure("No app name was provided.")
        }
        val match = try {
            resolveApp(cleaned)
        } catch (_: Throwable) {
            null
        } ?: return AppLaunchOutcome.failure("No installed app matches \"$cleaned\".")

        return try {
            send { appContext.startActivity(match.intent) }
            AppLaunchOutcome.success("Opened ${match.label}.", match.packageName)
        } catch (c: CancellationException) {
            throw c
        } catch (_: ActivityNotFoundException) {
            AppLaunchOutcome.failure(
                "Could not open ${match.label}: no launchable activity was found.",
                match.packageName,
            )
        } catch (_: SecurityException) {
            AppLaunchOutcome.failure(
                "Could not open ${match.label}: permission denied.",
                match.packageName,
            )
        } catch (t: Throwable) {
            AppLaunchOutcome.failure(
                "Could not open ${match.label}: ${t.message ?: t.javaClass.simpleName}.",
                match.packageName,
            )
        }
    }

    /** Opens an http/https [url] with ACTION_VIEW. Other schemes are rejected. */
    fun openUrl(url: String, send: EffectSender): AppLaunchOutcome {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) {
            return AppLaunchOutcome.failure("No URL was provided.")
        }
        if (trimmed.any { it.isWhitespace() || Character.isISOControl(it) }) {
            return AppLaunchOutcome.failure("URL is malformed: it contains whitespace or control characters.")
        }
        val uri = try {
            Uri.parse(trimmed)
        } catch (_: Throwable) {
            return AppLaunchOutcome.failure("URL is malformed.")
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") {
            return AppLaunchOutcome.failure("Only http and https URLs are allowed.")
        }
        if (uri.host.isNullOrBlank()) {
            return AppLaunchOutcome.failure("URL is malformed: missing host.")
        }

        val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            send { appContext.startActivity(intent) }
            val handlerPackage = try {
                @Suppress("DEPRECATION")
                intent.resolveActivity(packageManager)?.packageName
            } catch (_: Throwable) {
                null
            }
            AppLaunchOutcome.success("Opened URL.", handlerPackage)
        } catch (c: CancellationException) {
            throw c
        } catch (_: ActivityNotFoundException) {
            AppLaunchOutcome.failure("No app is available to open this URL.")
        } catch (_: SecurityException) {
            AppLaunchOutcome.failure("Could not open URL: permission denied.")
        } catch (t: Throwable) {
            AppLaunchOutcome.failure("Could not open URL: ${t.message ?: t.javaClass.simpleName}.")
        }
    }

    /** Distinct launcher labels for prompt/help hints, sorted case-insensitively. */
    fun installedAppLabels(limit: Int = 200): List<String> {
        if (limit <= 0) return emptyList()
        return try {
            launcherActivities()
                .mapNotNull { labelOf(it) }
                .map { normalizeWhitespace(it) }
                .filter { it.isNotEmpty() }
                .distinct()
                .sortedWith(compareBy<String> { it.lowercase(Locale.ROOT) }.thenBy { it })
                .take(limit)
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private data class Candidate(
        val label: String,
        val packageName: String,
        val activityName: String,
        val labelLower: String,
    )

    private fun matchRank(labelLower: String, queryLower: String): Int? = when {
        labelLower == queryLower -> 0
        labelLower.startsWith(queryLower) -> 1
        labelLower.contains(queryLower) -> 2
        else -> null
    }

    private fun launcherActivities(): List<ResolveInfo> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                packageManager.queryIntentActivities(intent, 0)
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun labelOf(info: ResolveInfo): String? {
        val raw = try {
            info.loadLabel(packageManager)?.toString()
        } catch (_: Throwable) {
            null
        }
        val normalized = raw?.let { normalizeWhitespace(it) }.orEmpty()
        return normalized.ifEmpty { info.activityInfo?.packageName }
    }

    private fun appLabel(packageName: String): String? = try {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getApplicationInfo(packageName, 0)
        }
        normalizeWhitespace(info.loadLabel(packageManager).toString()).ifEmpty { null }
    } catch (_: Throwable) {
        null
    }

    private fun isPackageInstalled(packageName: String): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        }
        true
    } catch (_: Throwable) {
        false
    }

    companion object {
        private val LAUNCH_FLAGS =
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED

        // Looks like a dotted Android package name (no spaces, at least one dot).
        private val PACKAGE_NAME_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
        private val WHITESPACE_REGEX = Regex("\\s+")

        internal fun normalizeWhitespace(value: String): String =
            value.trim().replace(WHITESPACE_REGEX, " ")
    }
}
