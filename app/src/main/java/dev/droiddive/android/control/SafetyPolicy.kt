package dev.droiddive.android.control

import dev.droiddive.android.data.AskFirst
import java.util.Locale

/**
 * Pure-Kotlin safety policy for DroidDive (no Android imports).
 *
 * Decisions are enforced in code, independent of the model prompt. [strict] mode enables the
 * package blocklist and payment-card detection; password-field protection, text length limits
 * and tool-call budgets apply in both modes.
 *
 * Package matching is intentionally segment-aware so ordinary apps are not false-positived:
 * - explicit known package prefixes (system settings/permissions/installer/SystemUI/Play Store,
 *   Google Pay India, Google Wallet, Cash App, Samsung Pay, etc.) match exactly or with a dot;
 * - a few multi-segment tokens (`crypto.com`, `cash.app`, `square.cash`) match dot-bounded;
 * - single-segment tokens match a dot-separated package segment (exact, or prefix for tokens
 *   longer than 3 characters). Short/ambiguous tokens (`pay`, `ing`, `upi`, `n26`, `crypto`)
 *   match only a whole package segment.
 *
 * GMS decision: `com.google.android.gms` is NOT blanket-blocked because it is a shared Play
 * services surface used by many ordinary apps (sign-in, location, notifications, etc.). Known
 * payment/wallet subpackages (for example `com.google.android.gms.wallet` or
 * `com.google.android.gms.pay`) are still blocked via the token rules, while Google Pay India
 * and Google Wallet have explicit package blocks. `com.android.vending` (Play Store) is blocked.
 */
class SafetyPolicy(val strict: Boolean = true, val ask: AskFirst = AskFirst.ALWAYS) {

    sealed interface Decision {
        data object Allow : Decision
        data class Deny(val reason: String) : Decision

        /** Allowed only after the user approved this one action. Independent of [strict]. */
        data class Confirm(val reason: String) : Decision

        /** Involves a secret, so only the user may do it. */
        data class DoItYourself(val reason: String) : Decision
    }

    /**
     * Returns true when [packageName] belongs to a blocked banking/payment/crypto/password-manager/
     * authenticator or system-security surface. Null, blank, and non-strict checks return false.
     */
    fun isBlockedPackage(packageName: String?): Boolean {
        if (!strict) return false
        val normalized = normalizePackage(packageName) ?: return false

        if (BLOCKED_PACKAGE_PREFIXES.any { prefix -> normalized == prefix || normalized.startsWith("$prefix.") }) {
            return true
        }
        if (DOT_SEQUENCE_TOKENS.any { token -> matchesDotSequence(normalized, token) }) {
            return true
        }

        val segments = normalized.split('.')
        return segments.any { segment ->
            if (segment.isEmpty()) {
                false
            } else {
                BLOCKED_SEGMENT_TOKENS.any { token ->
                    if (token in EXACT_SEGMENT_TOKENS) {
                        segment == token
                    } else {
                        segment == token || segment.startsWith(token)
                    }
                }
            }
        }
    }

    /** Allows or denies [action] in [packageName]. Unknown actions are allowed at this layer. */
    fun checkAction(packageName: String?, action: String): Decision {
        if (isBlockedPackage(packageName)) {
            return Decision.Deny(
                "DroidDive won't use $action inside $packageName because it looks like a banking, " +
                    "payment, password, or system-security app. Please do that step yourself.",
            )
        }
        return Decision.Allow
    }

    /**
     * Allows or denies [action] for what is really in front. Both the window taking input and the
     * app below it must pass, so neither a banking app under the notification shade nor the shade
     * over a normal app can be operated. In strict mode an unknown foreground is denied.
     */
    fun checkForeground(foreground: ForegroundState, action: String): Decision {
        if (strict && foreground.surfacePackage.isNullOrBlank()) {
            return Decision.Deny(
                "DroidDive couldn't verify which app is on screen, so it won't $action. " +
                    "Bring the app to the foreground and try again.",
            )
        }
        for (pkg in foreground.packages) {
            val decision = checkAction(pkg, action)
            if (decision is Decision.Deny) return decision
        }
        return Decision.Allow
    }

    /**
     * Like [checkForeground] for system keys. Back and Home are always allowed: they enter
     * nothing, and without them the agent could not leave a protected screen.
     */
    fun checkKey(foreground: ForegroundState, key: String): Decision =
        if (key in ALWAYS_ALLOWED_KEYS) Decision.Allow else checkForeground(foreground, "pressKey")

    /**
     * Checks text added to a field that already holds [existing], so a card number cannot be
     * entered in pieces. A number the user already had in the field does not count.
     */
    fun checkCombinedText(existing: String, combined: String): Decision =
        if (strict && containsPaymentCardNumber(combined) && !containsPaymentCardNumber(existing)) {
            Decision.Deny("That looks like a payment card number. DroidDive won't type card numbers.")
        } else {
            Decision.Allow
        }

    /** Allows or denies typing [text] inside [packageName]. */
    fun checkTextInput(packageName: String?, text: String, isPasswordField: Boolean): Decision {
        // Password fields are NEVER typed into, regardless of strict mode or package.
        if (isPasswordField) {
            return Decision.Deny("DroidDive won't type into password fields. Please enter it yourself.")
        }
        if (isBlockedPackage(packageName)) {
            return Decision.Deny(
                "DroidDive won't type inside $packageName because it looks like a banking, payment, " +
                    "password, or system-security app. Please do that step yourself.",
            )
        }
        if (strict && containsPaymentCardNumber(text)) {
            return Decision.Deny("That looks like a payment card number. DroidDive won't type card numbers.")
        }
        if (text.length > MAX_TEXT_LENGTH) {
            return Decision.Deny(
                "Text is too long. DroidDive can type at most $MAX_TEXT_LENGTH characters at once.",
            )
        }
        return Decision.Allow
    }

    /**
     * Whether tapping [target] needs approval, by its label, view id and app. Null means that no
     * control is known at that place. [written]: text that could be sent stands in a field, or was just
     * typed. Call after the deny rules; this one never denies.
     */
    fun checkTap(target: TapSubject?, packageName: String?, written: Boolean = true): Decision {
        // An icon without a name can only send what somebody wrote.
        val messaging = ActionRisk.isMessagingApp(packageName) && (ask == AskFirst.ALWAYS || written)
        if (target == null) return if (messaging) Decision.Confirm(ActionRisk.UNLABELLED) else Decision.Allow
        if (target.editable) return Decision.Allow
        if (messaging && target.keyboard && ActionRisk.isEnterKey(target.label)) {
            return Decision.Confirm(ActionRisk.MESSAGE_ENTER)
        }
        tapRisk(target, written)?.let { return Decision.Confirm(it) }
        if (messaging && target.label.isNullOrBlank()) return Decision.Confirm(ActionRisk.UNLABELLED)
        return Decision.Allow
    }

    /** Why tapping [target] needs a question, or null. */
    fun tapRisk(target: TapSubject, written: Boolean = true): String? =
        if (ask == AskFirst.ALWAYS) ActionRisk.reason(target) else ActionRisk.importantReason(target, written)

    /** Enter usually sends in a messaging app. */
    fun checkEnter(packageName: String?): Decision =
        if (ActionRisk.isMessagingApp(packageName)) Decision.Confirm(ActionRisk.MESSAGE_ENTER) else Decision.Allow

    /** An address can carry data out, so only addresses the user named open without approval. */
    fun checkUrl(url: String, userText: String): Decision =
        if (ActionRisk.isMentioned(url, userText)) {
            Decision.Allow
        } else {
            Decision.Confirm(ActionRisk.UNKNOWN_ADDRESS)
        }

    /**
     * Like [checkUrl] for Enter in a field: a browser opens an address typed there. Any app counts,
     * because no list of browsers is complete.
     */
    fun checkSubmittedText(fieldText: String?, viewId: String?, userText: String): Decision =
        if (fieldText != null && ActionRisk.looksLikeAddress(fieldText, viewId)) checkUrl(fieldText, userText) else Decision.Allow

    /** Secrets are never typed by DroidDive, whatever the field claims to be. */
    fun checkSecretField(label: String?, viewId: String?, isPassword: Boolean): Decision =
        if (isPassword || ActionRisk.isSecretField(label, viewId)) {
            Decision.DoItYourself("This field asks for a password or code. Please fill it in yourself.")
        } else {
            Decision.Allow
        }

    /** Caps tool calls per user turn: 24 in strict mode, 40 otherwise (the limit itself is allowed). */
    fun checkToolCallCount(countInTurn: Int): Decision {
        val limit = if (strict) STRICT_TOOL_CALL_LIMIT else RELAXED_TOOL_CALL_LIMIT
        return if (countInTurn > limit) {
            Decision.Deny("Tool call limit reached for this turn. Stop and tell the user what you completed.")
        } else {
            Decision.Allow
        }
    }

    /**
     * Detects a payment-card-like digit run (13-19 digits with optional spaces or hyphens that
     * passes the Luhn check). Digit runs longer than 19 digits are not matched as substrings.
     */
    fun containsPaymentCardNumber(text: String): Boolean {
        if (text.isEmpty()) return false
        val digits = StringBuilder()
        for (c in text) {
            when {
                c in '0'..'9' -> digits.append(c)
                c == ' ' || c == '\t' || c == '\u00A0' || c == '-' -> Unit
                else -> {
                    if (isCardCandidate(digits)) return true
                    digits.clear()
                }
            }
        }
        return isCardCandidate(digits)
    }

    private fun normalizePackage(packageName: String?): String? {
        val normalized = packageName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return normalized.ifEmpty { null }
    }

    private fun matchesDotSequence(packageName: String, sequence: String): Boolean {
        return packageName == sequence ||
            packageName.startsWith("$sequence.") ||
            packageName.endsWith(".$sequence") ||
            packageName.contains(".$sequence.")
    }

    private fun isCardCandidate(digits: CharSequence): Boolean {
        if (digits.length !in MIN_CARD_DIGITS..MAX_CARD_DIGITS) return false
        return passesLuhn(digits)
    }

    private fun passesLuhn(digits: CharSequence): Boolean {
        var sum = 0
        var doubleDigit = false
        for (i in digits.length - 1 downTo 0) {
            var value = digits[i] - '0'
            if (doubleDigit) {
                value *= 2
                if (value > 9) value -= 9
            }
            sum += value
            doubleDigit = !doubleDigit
        }
        return sum % 10 == 0
    }

    companion object {
        const val MAX_TEXT_LENGTH = 4000
        const val STRICT_TOOL_CALL_LIMIT = 24
        const val RELAXED_TOOL_CALL_LIMIT = 40

        private val ALWAYS_ALLOWED_KEYS = setOf("back", "home")

        private const val MIN_CARD_DIGITS = 13
        private const val MAX_CARD_DIGITS = 19

        /** System-security surfaces plus known payment/wallet packages lacking a blocked token. */
        private val BLOCKED_PACKAGE_PREFIXES = listOf(
            // System security surfaces
            "com.android.settings",
            "com.google.android.settings",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.systemui",
            "com.android.vending",
            // Known payment/wallet/authenticator packages (exact or dotted subpackages)
            "com.google.android.apps.nbu.paisa", // Google Pay India (...paisa.user, ...paisa.merchant)
            "com.google.android.apps.walletnfcrel", // Google Wallet
            "com.google.android.apps.authenticator2", // Google Authenticator
            "com.microsoft.authenticator", // Microsoft Authenticator
            "com.squareup.cash", // Cash App
            "com.cash.app",
            "com.samsung.android.spay", // Samsung Pay / Wallet
            "com.infonow.bofa", // Bank of America (legacy package)
            "com.citi.citimobile", // Citi
            "com.transferwise.android", // Wise
        )

        /** Multi-segment tokens matched on dot boundaries. */
        private val DOT_SEQUENCE_TOKENS = listOf(
            "crypto.com",
            "cash.app",
            "square.cash",
        )

        /** Single-segment tokens matched case-insensitively against dot-separated package segments. */
        private val BLOCKED_SEGMENT_TOKENS = listOf(
            // Banking / payments / crypto wallets
            "bank",
            "banking",
            "chase",
            "wellsfargo",
            "bankofamerica",
            "citibank",
            "capitalone",
            "hsbc",
            "barclays",
            "santander",
            "revolut",
            "monzo",
            "n26",
            "ing",
            "paypal",
            "venmo",
            "cashapp",
            "zelle",
            "wise",
            "coinbase",
            "binance",
            "kraken",
            "metamask",
            "trustwallet",
            "phantom",
            "robinhood",
            "crypto", // reverse-DNS alias for crypto.com packages
            "wallet",
            "upi",
            "phonepe",
            "paytm",
            "gpay",
            "googlepay",
            "androidpay",
            "pay",
            // Password managers / authenticators
            "onepassword",
            "lastpass",
            "bitwarden",
            "dashlane",
            "keeper",
            "nordpass",
            "authenticator",
            "authy",
        )

        /**
         * Short/ambiguous tokens that must match a whole dot-separated segment (no prefix match),
         * avoiding false positives such as "ing" in "painting" or "pay" in arbitrary labels.
         */
        private val EXACT_SEGMENT_TOKENS = setOf(
            "pay",
            "ing",
            "upi",
            "n26",
            "crypto",
        )
    }
}
