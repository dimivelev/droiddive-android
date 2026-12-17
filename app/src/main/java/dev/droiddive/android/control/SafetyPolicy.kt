package dev.droiddive.android.control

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
class SafetyPolicy(val strict: Boolean = true) {

    sealed interface Decision {
        data object Allow : Decision
        data class Deny(val reason: String) : Decision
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
