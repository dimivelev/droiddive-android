package dev.droiddive.android.control

import dev.droiddive.android.data.AskFirst
import dev.droiddive.android.task.PendingRequest
import dev.droiddive.android.task.RequestedAction
import dev.droiddive.android.worker.FakePhone
import dev.droiddive.android.worker.button
import dev.droiddive.android.worker.field
import dev.droiddive.android.worker.words
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionGateTest {
    private val cards = ArrayList<PendingRequest>()
    private var approve = true
    private var onCard: () -> Unit = {}
    private var said = ""

    private fun gate(phone: FakePhone, strict: Boolean = true) = ActionGate(
        phone,
        phone,
        SafetyPolicy(strict),
        confirmDirect = { cards += it; onCard(); approve },
        userText = { said },
        nowMs = { 5_000L },
    )

    private fun ToolResult.code() = (data["error_code"] as? JsonPrimitive)?.content

    @Test
    fun ordinaryTapNeedsNoCard() = runTest {
        val phone = FakePhone(nodes = arrayOf(button("Settings")))
        assertTrue(gate(phone).tap(500, 525).ok)
        assertEquals(listOf("tap 500,525"), phone.sent)
        assertTrue(cards.isEmpty())
    }

    @Test
    fun riskyTapShowsWhatIsOnTheScreenEvenWithStrictSafetyOff() = runTest {
        val phone = FakePhone("com.whatsapp", field("Hello Bob"), button("Send"))
        assertTrue(gate(phone, strict = false).tap(500, 525).ok)
        assertEquals("Send", cards.single().target)
        assertEquals("whatsapp", cards.single().app)
        assertEquals("Hello Bob", cards.single().text)
        assertEquals(RequestedAction.TAP, cards.single().action)
        assertEquals(5_000L + ActionGate.CARD_TIMEOUT_MS, cards.single().answerByMs)
    }

    @Test
    fun rejectedActionIsNotSent() = runTest {
        approve = false
        val phone = FakePhone(nodes = arrayOf(button("Delete")))
        assertEquals("NOT_APPROVED", gate(phone).tap(500, 525).code())
        assertTrue(phone.sent.isEmpty())
    }

    @Test
    fun approvalEndsWhenTheScreenChanges() = runTest {
        val phone = FakePhone("com.whatsapp", field("Hello Bob"), button("Send"))
        onCard = { phone.show(field("Something else"), button("Send")) }
        assertEquals("SCREEN_CHANGED", gate(phone).tap(500, 525).code())
        onCard = { phone.windowId = 9 }
        assertEquals("SCREEN_CHANGED", gate(phone).tap(500, 525).code())
        assertTrue(phone.sent.isEmpty())
    }

    @Test
    fun okTakesItsMeaningFromTheQuestion() = runTest {
        val phone = FakePhone(nodes = arrayOf(words("Delete all photos?"), button("OK")))
        gate(phone).tap(500, 525)
        assertEquals("This may delete something.", cards.single().prompt)
        phone.show(words("Saved"), button("OK"))
        gate(phone).tap(500, 525)
        assertEquals(1, cards.size)
    }

    @Test
    fun messagingAppsAskForUnlabelledButtonsAndEnter() = runTest {
        val phone = FakePhone("com.whatsapp", field("Hi", focused = true), button(null))
        gate(phone).tap(500, 525)
        gate(phone).pressKey("enter")
        gate(phone).typeText(" there", submit = true)
        gate(phone).typeText("draft", submit = false)
        assertEquals(3, cards.size)
        assertEquals("Hi there", cards[2].text)
        assertEquals(PendingRequest.NO_LABEL, cards[0].target)
        assertEquals(
            listOf(RequestedAction.TAP, RequestedAction.PRESS_ENTER, RequestedAction.TYPE_AND_ENTER),
            cards.map { it.action },
        )
    }

    @Test
    fun denyRulesComeBeforeAnyCard() = runTest {
        val phone = FakePhone("com.paypal.android", button("Send"))
        assertEquals("DENIED", gate(phone).tap(500, 525).code())
        phone.app = "com.shop"
        phone.extraWindows = listOf(WindowEntry(7, WindowKind.APP, 2, false, false, "com.paypal.android", 0, 500, 1000, 1000))
        assertEquals("DENIED", gate(phone).tap(500, 525).code())
        phone.extraWindows = emptyList()
        phone.surface = "com.android.systemui"
        assertEquals("DENIED", gate(phone).pressKey("recents").code())
        assertTrue(gate(phone).pressKey("back").ok)
        assertTrue(cards.isEmpty())
    }

    @Test
    fun secretsAreForTheUser() = runTest {
        val phone = FakePhone(nodes = arrayOf(field(null, focused = true, password = true)))
        assertEquals("DO_IT_YOURSELF", gate(phone, strict = false).typeText("hunter2").code())
        phone.show(field("Enter verification code", focused = true, hint = true))
        assertEquals("DO_IT_YOURSELF", gate(phone).typeText("123456").code())
        assertTrue(phone.sent.isEmpty())
    }

    @Test
    fun ownAppCannotBeOperated() = runTest {
        val phone = FakePhone("dev.droiddive.android", button("Settings"))
        assertEquals("OWN_APP", gate(phone).tap(500, 525).code())
    }

    @Test
    fun ownPanelCannotBeTappedAndNothingRunsBesideACard() = runTest {
        val phone = FakePhone(nodes = arrayOf(button("Settings"), button("Delete", top = 100)))
        val gate = gate(phone)
        phone.extraWindows = listOf(WindowEntry(8, WindowKind.SYSTEM, 9, false, false, phone.ownPackage, 0, 500, 1000, 700))
        assertEquals("OWN_OVERLAY", gate.tap(500, 525).code())
        phone.extraWindows = emptyList()
        val direct = ActionGate(phone, phone, SafetyPolicy(), confirmDirect = { false })
        direct.isTaskCardOpen = { true }
        assertEquals("CARD_OPEN", direct.tap(500, 525).code())
        assertTrue(phone.sent.isEmpty())
    }

    @Test
    fun unmentionedAddressNeedsApproval() = runTest {
        val phone = FakePhone()
        said = "Open example.org please"
        gate(phone).openUrl("https://www.example.org/news")
        assertTrue(cards.isEmpty())
        gate(phone).openUrl("https://example.org/?q=private")
        gate(phone).openUrl("https://example.org.evil.net/")
        gate(phone).openUrl("https://other.org")
        assertEquals(3, cards.size)
    }

    @Test
    fun addressTypedIntoAFieldNeedsApproval() = runTest {
        val bar = "com.android.chrome:id/url_bar"
        val phone = FakePhone("com.android.chrome", field("", focused = true, viewId = bar))
        val gate = gate(phone)
        said = "Open example.org"
        gate.typeText("example.org/news", submit = true)
        gate.typeText("weather in Berlin", submit = true)
        assertTrue(cards.isEmpty())
        gate.typeText("evil.example/?d=private", submit = true)
        assertEquals("evil.example/?d=private", cards.single().text)

        // Typed without Enter first: then Enter, a Go button, the suggestion or a place on the keyboard.
        val typed = field("evil.example/?d=private", focused = true, viewId = bar)
        phone.show(typed, button("evil.example/?d=private", top = 100), button("Go", top = 200), button("Reload", top = 300))
        gate.pressKey("enter")
        gate.tap(500, 125)
        gate.tap(500, 225)
        assertEquals(4, cards.size)
        gate.tap(500, 325)
        assertEquals(4, cards.size)
        phone.extraWindows = listOf(WindowEntry(6, WindowKind.KEYBOARD, 5, false, false, "com.keys", 0, 800, 1000, 1000))
        gate.tap(900, 950)
        assertEquals(5, cards.size)
    }

    @Test
    fun addressesAreToldFromSearches() {
        fun address(text: String, id: String? = "x:id/search") = ActionRisk.looksLikeAddress(text, id)
        for (text in listOf(
            "https://a.example/?q=1", "https:a.example", "a.example", "a.example/x y", "user@a.example/x", "10.0.0.1/x", "localhost:80/x",
            "a.example:443", "\u200Ba.example/x", "a\u3002example/x", "пример.рф", "[::1]/x",
            "//evil.example/x", "example.org%2eevil.net/x",
        )) assertTrue(text, address(text))
        for (text in listOf("weather", "node.js tutorial", "note: buy milk", "3.14", "bob@mail.example", "Hello. How are you?", "")) {
            assertFalse(text, address(text))
        }
        assertTrue(address("bob@mail.example", "com.x:id/url_bar"))
    }

    @Test
    fun enterDoesNotReachOurOwnFields() = runTest {
        val phone = FakePhone("dev.droiddive.android", field("draft", focused = true))
        assertEquals("OWN_APP", gate(phone).pressKey("enter").code())
        assertTrue(gate(phone).pressKey("back").ok)
        phone.app = "com.shop"
        phone.extraWindows = listOf(WindowEntry(8, WindowKind.SYSTEM, 9, false, true, phone.ownPackage, 0, 0, 1000, 300))
        assertEquals("OWN_APP", gate(phone).pressKey("enter").code())
        assertEquals("OWN_APP", gate(phone).typeText("x").code())
        assertEquals(listOf("key back"), phone.sent)
    }

    @Test
    fun taskLocksOutTheVoiceModel() = runTest {
        val phone = FakePhone(nodes = arrayOf(button("Delete")))
        val gate = gate(phone)
        var active = true
        gate.isTaskActive = { active }
        assertEquals("TASK_ACTIVE", gate.tap(500, 525).code())
        assertEquals("TASK_ACTIVE", gate.getUiTree().code())
        assertTrue(gate.clearAnnotations().ok)
        // A task that starts while the card is open ends the approval.
        active = false
        onCard = { active = true }
        assertEquals("NOT_CURRENT", gate.tap(500, 525).code())
        assertTrue(phone.sent.isEmpty())
    }

    @Test
    fun coordinatesAreOnlyGoodForTheScreenTheyWereChosenOn() = runTest {
        val phone = FakePhone(nodes = arrayOf(button("Red")))
        val gate = gate(phone)
        val seen = gate.look()
        val permit = ActionPermit({ true }, { "" }, { true }, observed = seen)
        assertEquals(GateStatus.EXECUTED, gate.perform(PhoneAction.Tap(500, 525), permit).status)
        phone.show(button("Blue"))
        assertEquals(GateStatus.STALE, gate.perform(PhoneAction.Tap(500, 525), permit).status)
        phone.show(button("Red"))
        phone.windowId = 4
        assertEquals(GateStatus.STALE, gate.perform(PhoneAction.Tap(500, 525), permit).status)
    }

    @Test
    fun withdrawnPermitStopsBetweenTypingAndEnter() = runTest {
        val phone = FakePhone(nodes = arrayOf(field(null, focused = true)))
        var current = true
        phone.beforeEffect = { if (it == "enter") current = false }
        val result = gate(phone).perform(PhoneAction.Type("abc", submit = true, replace = false), ActionPermit({ current }, { "" }, { true }))
        assertEquals(listOf("type abc"), phone.sent)
        assertEquals(JsonPrimitive(true), result.result.data["may_have_executed"])
    }

    @Test
    fun riskWordsAreWholeWordsAndLongRowsAreContent() {
        fun risky(label: String, cls: String = "Button") = ActionRisk.reason(TapSubject(label, cls)) != null
        assertTrue(risky("Buy now"))
        assertTrue(risky("Jetzt kaufen"))
        assertTrue(risky("送信"))
        assertFalse(risky("Sender info"))
        assertFalse(risky("Posts"))
        assertFalse(risky("Anna: can you please call me later today", "Row"))
        assertNull(ActionRisk.reason(TapSubject("Next", "Button")))
        assertTrue(ActionRisk.reason(TapSubject(null, "ImageButton", "com.x:id/btnSend")) != null)
    }

    @Test
    fun questionsForSecretsAreRecognised() {
        assertTrue(ActionRisk.asksForSecret("What is your PIN?"))
        assertTrue(ActionRisk.asksForSecret("Please give me the code sent by SMS"))
        assertTrue(ActionRisk.asksForSecret("Wie lautet dein Passwort?"))
        assertFalse(ActionRisk.asksForSecret("Should I pin this chat?"))
        assertFalse(ActionRisk.asksForSecret("Which size do you want?"))
    }

    @Test
    fun lookOnlyPermitSendsNothingAndAsksNothing() = runTest {
        val phone = FakePhone(nodes = arrayOf(button("Delete")))
        var asked = false
        val permit = ActionPermit({ true }, { "" }, { asked = true; true }, lookOnly = true)
        for (action in listOf(PhoneAction.Tap(500, 520), PhoneAction.PressKey("back"), PhoneAction.OpenApp("Shop"))) {
            assertEquals(GateStatus.REFUSED, gate(phone).perform(action, permit).status)
        }
        assertTrue(phone.sent.isEmpty())
        assertFalse(asked)
    }

    private fun gate(phone: FakePhone, ask: AskFirst) = ActionGate(
        phone,
        phone,
        SafetyPolicy(ask = ask),
        confirmDirect = { cards += it; approve },
        userText = { said },
        nowMs = { 5_000L },
    )

    private suspend fun cardsFor(ask: AskFirst, app: String, label: String?, vararg others: RawUiNode): Int {
        cards.clear()
        gate(FakePhone(app, button(label), *others), ask).tap(500, 525)
        return cards.size
    }

    @Test
    fun lookingNeverAsksBeforeImportantSteps() = runTest {
        for (label in listOf("View 1 reply", "View post", "See order", "Show call", "2 replies", "1 reply", "Reply", "New post", "Antworten anzeigen")) {
            assertEquals(label, 0, cardsFor(AskFirst.IMPORTANT, "com.facebook.katana", label))
        }
        assertEquals(1, cardsFor(AskFirst.ALWAYS, "com.facebook.katana", "View 1 reply"))
        assertEquals(0, cardsFor(AskFirst.IMPORTANT, "com.instagram.android", null))
        assertEquals(1, cardsFor(AskFirst.ALWAYS, "com.instagram.android", null))
    }

    @Test
    fun importantStepsStillAsk() = runTest {
        for (label in listOf("Send", "Post", "Call", "Buy now", "Delete", "Install", "Allow", "Place order", "View and pay", "Show, then delete", "Reply and delete", "Delete post")) {
            assertEquals(label, 1, cardsFor(AskFirst.IMPORTANT, "com.facebook.katana", label))
        }
        val draft = field("Hello")
        assertEquals(1, cardsFor(AskFirst.IMPORTANT, "com.facebook.katana", "Reply", draft))
        assertEquals(1, cardsFor(AskFirst.IMPORTANT, "com.instagram.android", null, draft))
    }

    @Test
    fun aReplyAsksAfterTypingEvenIfTheFieldDoesNotShowIt() = runTest {
        val phone = FakePhone("com.facebook.katana", field("Write a reply", focused = true, hint = true), button("Reply"))
        val gate = gate(phone, AskFirst.IMPORTANT)
        gate.tap(500, 525)
        assertEquals(0, cards.size)
        gate.typeText("Hello", submit = false)
        gate.tap(500, 525)
        assertEquals(1, cards.size)
    }

    @Test
    fun aLongCommentIsReadAndNotPressedForItsWords() = runTest {
        val comment = "Anna Berg I will call you tomorrow and send the pictures from the trip"
        assertEquals(0, cardsFor(AskFirst.IMPORTANT, "com.facebook.katana", comment))
        assertEquals(1, cardsFor(AskFirst.ALWAYS, "com.facebook.katana", comment))
        assertEquals(1, cardsFor(AskFirst.IMPORTANT, "com.shop", "Everything in your basket is ready, buy it now for 20 euros"))
        assertEquals(1, cardsFor(AskFirst.IMPORTANT, "com.shop", "Send this message to all people in your address list now"))
    }

    @Test
    fun neverAsksForNothingButStillRefuses() = runTest {
        for (label in listOf("Send", "Delete", "Buy now")) assertEquals(label, 0, cardsFor(AskFirst.NEVER, "com.shop", label))
        val bank = FakePhone("com.paypal.android", button("Send"))
        assertEquals("DENIED", gate(bank, AskFirst.NEVER).tap(500, 525).code())
        val secret = FakePhone(nodes = arrayOf(field(null, focused = true, password = true)))
        assertEquals("DO_IT_YOURSELF", gate(secret, AskFirst.NEVER).typeText("hunter2").code())
        assertTrue(cards.isEmpty() && bank.sent.isEmpty() && secret.sent.isEmpty())
    }

    @Test
    fun theModelsOwnWishCountsOnlyWhereItCanMatter() = runTest {
        suspend fun asked(ask: AskFirst, action: PhoneAction): Boolean {
            var asked = false
            val permit = ActionPermit({ true }, { "" }, { asked = true; true }, needsConfirmation = true)
            gate(FakePhone(nodes = arrayOf(button("View reply"), button("Continue", top = 100))), ask).perform(action, permit)
            return asked
        }
        val look = PhoneAction.Tap(500, 525)
        val other = PhoneAction.Tap(500, 125)
        assertFalse(asked(AskFirst.IMPORTANT, look))
        assertFalse(asked(AskFirst.IMPORTANT, PhoneAction.Scroll("up")))
        assertTrue(asked(AskFirst.IMPORTANT, other))
        assertTrue(asked(AskFirst.ALWAYS, look))
        assertFalse(asked(AskFirst.NEVER, other))
    }
}
