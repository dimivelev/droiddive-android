package dev.droiddive.android.control

import dev.droiddive.android.control.SafetyPolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for [SafetyPolicy]: package blocklist matching and false positives, strict vs
 * non-strict behavior, password-field denial, Luhn card detection, text length, and tool-call
 * budgets. No Android dependencies.
 */
class SafetyPolicyTest {
    private val strict = SafetyPolicy(strict = true)
    private val relaxed = SafetyPolicy(strict = false)

    private val passwordReason = "DroidDive won't type into password fields. Please enter it yourself."
    private val cardReason = "That looks like a payment card number. DroidDive won't type card numbers."
    private val limitReason =
        "Tool call limit reached for this turn. Stop and tell the user what you completed."

    private fun assertBlocked(pkg: String) {
        assertTrue("expected blocked: $pkg", strict.isBlockedPackage(pkg))
    }

    private fun assertAllowed(pkg: String) {
        assertFalse("expected allowed: $pkg", strict.isBlockedPackage(pkg))
    }

    private fun assertDenied(decision: Decision, expectedReason: String) {
        assertEquals(Decision.Deny(expectedReason), decision)
    }

    @Test
    fun constructorExposesStrictFlag() {
        assertTrue(strict.strict)
        assertFalse(relaxed.strict)
    }

    @Test
    fun blocksSystemSecuritySurfaces() {
        val packages = listOf(
            "com.android.settings",
            "com.google.android.settings",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.systemui",
            "com.android.vending",
        )
        packages.forEach { assertBlocked(it) }
        assertBlocked("com.android.settings.intelligence")
        assertBlocked("com.android.vending.licensing")
        assertBlocked("COM.ANDROID.SETTINGS")
        assertBlocked("  com.android.permissioncontroller  ")
    }

    @Test
    fun blocksBankingAndPaymentApps() {
        val packages = listOf(
            "com.paypal",
            "com.paypal.android.p2pmobile",
            "com.chase.sig.android",
            "com.wellsfargo.mobile",
            "com.bankofamerica.mobile",
            "com.citibank.mobile",
            "com.capitalone.mobile",
            "uk.co.hsbc.hsbcukmobilebanking",
            "com.barclays.android.barclaysmobilebanking",
            "com.santander.app",
            "com.revolut.revolut",
            "com.monzo.android",
            "de.n26.n26",
            "nl.ing.lovessecurity",
            "com.google.android.apps.nbu.paisa.user",
            "com.google.android.apps.walletnfcrel",
            "com.venmo",
            "com.squareup.cash",
            "com.square.cash",
            "com.cash.app",
            "com.zelle.app",
            "com.wise.app",
            "com.transferwise.android",
            "com.phonepe.app",
            "net.one97.paytm",
            "com.example.gpay",
            "com.google.android.apps.googlepay",
            "com.example.androidpay",
            "com.example.app.pay",
            "com.example.wallet",
            "com.example.upi",
            "com.example.bank",
            "com.example.banking",
            "com.samsung.android.spay",
            "com.citi.citimobile",
            "com.infonow.bofa",
        )
        packages.forEach { assertBlocked(it) }
    }

    @Test
    fun blocksCryptoWalletApps() {
        val packages = listOf(
            "com.coinbase.android",
            "com.binance.dev",
            "com.kraken.invest.app",
            "com.crypto.wallet",
            "com.crypto.android",
            "com.crypto.com",
            "io.metamask",
            "com.wallet.crypto.trustapp",
            "app.phantom",
            "com.robinhood.android",
        )
        packages.forEach { assertBlocked(it) }
    }

    @Test
    fun blocksPasswordManagersAndAuthenticators() {
        val packages = listOf(
            "com.onepassword.android",
            "com.agilebits.onepassword",
            "com.lastpass.ilockclient",
            "com.x8bit.bitwarden",
            "com.dashlane",
            "com.callpod.android_apps.keeper",
            "com.keepersecurity.passwordmanager",
            "com.nordpass.android.app.passwordmanager",
            "com.authy.authy",
            "com.microsoft.authenticator",
            "com.google.android.apps.authenticator2",
            "com.example.authenticator",
        )
        packages.forEach { assertBlocked(it) }
    }

    @Test
    fun gmsCoreAllowedButGmsPaymentSubpackagesBlocked() {
        assertAllowed("com.google.android.gms")
        assertAllowed("com.google.android.gms.location")
        assertBlocked("com.google.android.gms.wallet")
        assertBlocked("com.google.android.gms.pay")
    }

    @Test
    fun allowsOrdinaryAppsWithoutFalsePositives() {
        val packages = listOf(
            "com.spotify.music",
            "com.whatsapp",
            "com.android.chrome",
            "com.google.android.youtube",
            "com.example.painting",
            "com.example.display",
            "com.android.deskclock",
            "com.google.android.apps.photos",
            "dev.droiddive.android",
        )
        packages.forEach { assertAllowed(it) }
    }

    @Test
    fun nullAndBlankPackagesAreAllowedInStrictMode() {
        assertFalse(strict.isBlockedPackage(null))
        assertFalse(strict.isBlockedPackage(""))
        assertFalse(strict.isBlockedPackage("   "))
        assertEquals(Decision.Allow, strict.checkAction(null, "tap"))
        assertEquals(Decision.Allow, strict.checkAction("", "tap"))
        assertEquals(Decision.Allow, strict.checkTextInput(null, "hello", false))
        assertEquals(Decision.Allow, strict.checkTextInput("   ", "hello", false))
    }

    @Test
    fun nonStrictModeDisablesBlocklistAndAllowsActionsAndTyping() {
        assertFalse(relaxed.isBlockedPackage("com.android.settings"))
        assertFalse(relaxed.isBlockedPackage("com.paypal.android.p2pmobile"))
        assertEquals(Decision.Allow, relaxed.checkAction("com.android.settings", "tap"))
        assertEquals(Decision.Allow, relaxed.checkAction("com.paypal.android.p2pmobile", "tap"))
        assertEquals(Decision.Allow, relaxed.checkTextInput("com.android.settings", "hello", false))
        assertEquals(Decision.Allow, relaxed.checkTextInput("com.google.android.youtube", "4111 1111 1111 1111", false))
    }

    @Test
    fun checkActionDeniesBlockedPackageWithUserFacingReason() {
        assertDenied(
            strict.checkAction("com.android.settings", "tap"),
            "DroidDive won't use tap inside com.android.settings because it looks like a banking, " +
                "payment, password, or system-security app. Please do that step yourself.",
        )
        assertDenied(
            strict.checkAction("com.paypal.android.p2pmobile", "type_text"),
            "DroidDive won't use type_text inside com.paypal.android.p2pmobile because it looks like " +
                "a banking, payment, password, or system-security app. Please do that step yourself.",
        )
    }

    @Test
    fun checkActionAllowsUnblockedPackagesAndUnknownActions() {
        assertEquals(Decision.Allow, strict.checkAction("com.android.chrome", "tap"))
        assertEquals(Decision.Allow, strict.checkAction("com.whatsapp", "unknown_future_action"))
        assertEquals(Decision.Allow, strict.checkTextInput("com.whatsapp", "", false))
        assertEquals(Decision.Allow, strict.checkTextInput("com.whatsapp", "hello", false))
    }

    @Test
    fun passwordFieldsAreAlwaysDeniedEvenInNonStrictMode() {
        assertDenied(strict.checkTextInput("com.android.chrome", "hunter2", true), passwordReason)
        assertDenied(relaxed.checkTextInput("com.android.chrome", "hunter2", true), passwordReason)
        assertDenied(strict.checkTextInput(null, "", true), passwordReason)
        assertDenied(relaxed.checkTextInput(null, "1234", true), passwordReason)
        assertDenied(strict.checkTextInput("com.android.settings", "hunter2", true), passwordReason)
    }

    @Test
    fun checkTextInputDeniesBlockedPackageInStrictMode() {
        val decision = strict.checkTextInput("com.android.settings", "hello", false)
        assertTrue(decision is Decision.Deny)
        assertEquals(
            "DroidDive won't type inside com.android.settings because it looks like a banking, " +
                "payment, password, or system-security app. Please do that step yourself.",
            (decision as Decision.Deny).reason,
        )
        assertTrue(strict.checkTextInput("com.paypal.android.p2pmobile", "hello", false) is Decision.Deny)
    }

    @Test
    fun luhnValidCardNumbersAreDetectedAndDenied() {
        val cards = listOf(
            "4111111111111111",
            "4111 1111 1111 1111",
            "4111-1111-1111-1111",
            "My card is 4111 1111 1111 1111.",
            "3782 822463 10005",
            "4222222222222",
            "6011-1111-1111-1117",
            "5555 5555 5555 4444",
        )
        cards.forEach { text ->
            assertTrue("expected card detection: $text", strict.containsPaymentCardNumber(text))
            assertDenied(strict.checkTextInput("com.google.android.youtube", text, false), cardReason)
        }
    }

    @Test
    fun invalidLuhnNumbersAreNotTreatedAsCards() {
        assertFalse(strict.containsPaymentCardNumber("4111111111111112"))
        assertEquals(
            Decision.Allow,
            strict.checkTextInput("com.whatsapp", "4111111111111112", false),
        )
        assertFalse(strict.containsPaymentCardNumber("1234567890123456"))
        assertEquals(
            Decision.Allow,
            strict.checkTextInput("com.whatsapp", "Order 1234 5678 9012 3456", false),
        )
        assertFalse(strict.containsPaymentCardNumber("12345678901234567890"))
        assertEquals(
            Decision.Allow,
            strict.checkTextInput("com.whatsapp", "12345678901234567890", false),
        )
    }

    @Test
    fun phoneNumbersOtpsAndOrderNumbersAreAllowed() {
        assertFalse(strict.containsPaymentCardNumber("+1 (415) 555-2671"))
        assertEquals(
            Decision.Allow,
            strict.checkTextInput("com.whatsapp", "Call 415-555-2671", false),
        )
        assertFalse(strict.containsPaymentCardNumber("4155552671"))
        assertFalse(strict.containsPaymentCardNumber("123456"))
        assertEquals(
            Decision.Allow,
            strict.checkTextInput("com.whatsapp", "Your OTP is 482913", false),
        )
        assertFalse(strict.containsPaymentCardNumber("Order #123456789012"))
        assertEquals(
            Decision.Allow,
            strict.checkTextInput("com.whatsapp", "Order #123456789012", false),
        )
    }

    @Test
    fun textLengthLimitAppliesInBothModes() {
        val atLimit = "a".repeat(4000)
        val overLimit = "a".repeat(4001)
        assertEquals(Decision.Allow, strict.checkTextInput("com.whatsapp", atLimit, false))
        assertEquals(Decision.Allow, relaxed.checkTextInput("com.whatsapp", atLimit, false))
        val strictDecision = strict.checkTextInput("com.whatsapp", overLimit, false)
        assertTrue(strictDecision is Decision.Deny)
        assertTrue((strictDecision as Decision.Deny).reason.startsWith("Text is too long"))
        val relaxedDecision = relaxed.checkTextInput("com.whatsapp", overLimit, false)
        assertTrue(relaxedDecision is Decision.Deny)
        assertTrue((relaxedDecision as Decision.Deny).reason.startsWith("Text is too long"))
    }

    @Test
    fun strictToolCallLimitAllows24AndDenies25() {
        assertEquals(Decision.Allow, strict.checkToolCallCount(-5))
        assertEquals(Decision.Allow, strict.checkToolCallCount(0))
        assertEquals(Decision.Allow, strict.checkToolCallCount(23))
        assertEquals(Decision.Allow, strict.checkToolCallCount(24))
        assertDenied(strict.checkToolCallCount(25), limitReason)
        assertDenied(strict.checkToolCallCount(100), limitReason)
    }

    @Test
    fun nonStrictToolCallLimitAllows40AndDenies41() {
        assertEquals(Decision.Allow, relaxed.checkToolCallCount(-1))
        assertEquals(Decision.Allow, relaxed.checkToolCallCount(24))
        assertEquals(Decision.Allow, relaxed.checkToolCallCount(40))
        assertDenied(relaxed.checkToolCallCount(41), limitReason)
        assertDenied(relaxed.checkToolCallCount(100), limitReason)
    }
}
