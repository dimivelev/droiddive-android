package dev.droiddive.android.ui

import dev.droiddive.android.data.AppSettings
import dev.droiddive.android.data.SettingsValidation
import dev.droiddive.android.ui.design.Ground
import dev.droiddive.android.ui.design.Signal

/* What the first run says and does. SetupPage.kt draws it. */

/** The four things that DroidDive needs, in the order in which it asks for them. */
enum class Blank(val words: String) {
    KEY("my Gemini key"),
    MIC("the microphone"),
    ACCESSIBILITY("accessibility"),
    OVERLAY("over my apps"),
}

data class SetupFacts(
    val filled: Set<Blank> = emptySet(),
    /** Tasks go to a second AI, which then gets the screen in place of Gemini. */
    val taskModelReady: Boolean = false,
    /** From Android 13, the accessibility switch of an app from outside the Play Store can be blocked. */
    val canBeRestricted: Boolean = false,
) {
    val complete: Boolean get() = filled.size == Blank.entries.size

    fun next(): Blank? = Blank.entries.firstOrNull { it !in filled }
}

enum class SetupStage {
    INTRO,
    FILL,
    PAUSED,

    /** All four are there, and nothing was said yet. */
    FIRST_REQUEST,

    /** The first conversation is over. */
    DONE,

    /** The page is not needed. */
    CLOSED,
}

enum class SetupIssue {
    NOTHING_COPIED,
    WEB_ADDRESS,
    CUT_SHORT,

    /** One of Google's newer keys, which the app does not accept yet. */
    NEW_KIND,
    NOT_A_KEY,
    NOT_SAVED,

    /** Google refused the saved key when a session started. */
    DEAD,
    REFUSED,
    REFUSED_TWICE,
    LEFT_OFF,
    RESTRICTED,
    UNBLOCKED,
    NOT_SHARED,
    ENDED,
}

data class SetupState(
    val stage: SetupStage = SetupStage.CLOSED,
    val focus: Blank? = null,
    val issue: SetupIssue? = null,
    /** The user was on Google's page, so pasting comes first now. */
    val sawGoogle: Boolean = false,
    /** The user is on a screen of Android or Google to fill [focus]. */
    val away: Boolean = false,
    /** The user started DroidDive again, or something that was there is gone. */
    val cameBack: Boolean = false,
    val wasReady: Boolean = false,
    val refusals: Int = 0,
    val pick: Int = 0,
    /** Google refused the key that is saved, so only a new one ends this step. */
    val keyDead: Boolean = false,
) {
    val isOpen: Boolean get() = stage != SetupStage.CLOSED

    /** Goes to the next empty blank, or to the first request, or closes the page when that is over. */
    fun forward(facts: SetupFacts, firstRunDone: Boolean): SetupState {
        val next = facts.next()
        val stage =
            when {
                next != null -> SetupStage.FILL
                firstRunDone -> SetupStage.CLOSED
                else -> SetupStage.FIRST_REQUEST
            }
        return copy(stage = stage, focus = next, issue = null, away = false, cameBack = false, keyDead = false)
    }

    /** Goes to a blank that the user pressed. One that is filled has nothing to do. */
    fun choose(blank: Blank, facts: SetupFacts, firstRunDone: Boolean): SetupState =
        if (keyDead) copy(stage = SetupStage.FILL, focus = Blank.KEY) else if (blank in facts.filled) forward(facts, firstRunDone) else copy(stage = SetupStage.FILL, focus = blank, issue = null, away = false, cameBack = false)

    /** Looks at the phone again, after the user was somewhere else. */
    fun check(facts: SetupFacts, firstRunDone: Boolean): SetupState {
        val gone = facts.next() != null
        return when (stage) {
            SetupStage.CLOSED, SetupStage.INTRO, SetupStage.PAUSED, SetupStage.DONE -> this
            SetupStage.FIRST_REQUEST -> if (gone) forward(facts, firstRunDone).copy(cameBack = true, wasReady = true) else this
            SetupStage.FILL ->
                when {
                    keyDead -> copy(away = false, sawGoogle = sawGoogle || away, issue = if (away) SetupIssue.DEAD else issue)
                    focus == null || focus in facts.filled -> forward(facts, firstRunDone)
                    away -> returned(focus)
                    else -> this
                }
        }
    }

    private fun returned(blank: Blank): SetupState =
        when (blank) {
            Blank.KEY -> copy(away = false, sawGoogle = true, issue = null)
            Blank.MIC -> copy(away = false)
            Blank.ACCESSIBILITY ->
                copy(away = false, cameBack = false, issue = if (issue == SetupIssue.RESTRICTED) SetupIssue.UNBLOCKED else SetupIssue.LEFT_OFF)
            Blank.OVERLAY -> copy(away = false, cameBack = false, issue = SetupIssue.LEFT_OFF)
        }

    /**
     * Android said no to the microphone. It does not say if it will ask again, only if it wants a reason shown,
     * [reasonBefore] and [reasonAfter] the question. After two refusals it never asks again.
     */
    fun micRefused(reasonBefore: Boolean, reasonAfter: Boolean): SetupState {
        val final = !reasonAfter && (reasonBefore || refusals > 0)
        return copy(
            stage = SetupStage.FILL,
            focus = Blank.MIC,
            refusals = refusals + 1,
            issue = if (final) SetupIssue.REFUSED_TWICE else SetupIssue.REFUSED,
            cameBack = false,
        )
    }

    companion object {
        /** Google refused the saved key. */
        fun deadKey() = SetupState(SetupStage.FILL, Blank.KEY, SetupIssue.DEAD, keyDead = true)

        /** What to show when the app opens. */
        fun opening(facts: SetupFacts, started: Boolean, firstRunDone: Boolean): SetupState {
            val open = SetupState().forward(facts, firstRunDone)
            return when {
                facts.complete -> open
                firstRunDone -> open.copy(cameBack = true, wasReady = true)
                started -> open.copy(cameBack = true)
                else -> SetupState(SetupStage.INTRO)
            }
        }
    }
}

/** What the clipboard holds, or null when it can be saved as a key. */
fun keyIssue(pasted: String?): SetupIssue? {
    val text = pasted?.trim().orEmpty()
    return when {
        text.isEmpty() -> SetupIssue.NOTHING_COPIED
        text.startsWith("http", ignoreCase = true) || text.contains("://") -> SetupIssue.WEB_ADDRESS
        SettingsValidation.isValidApiKeyFormat(text) -> null
        text.startsWith("AQ.") && text.none { it.isWhitespace() } -> SetupIssue.NEW_KIND
        text.startsWith(AppSettings.API_KEY_PREFIX) && text.length < AppSettings.MIN_API_KEY_LENGTH -> SetupIssue.CUT_SHORT
        else -> SetupIssue.NOT_A_KEY
    }
}

enum class SetupAct {
    BEGIN,
    OPEN_GOOGLE,
    PASTE,
    ASK_MIC,
    OPEN_APP_INFO,
    OPEN_ACCESSIBILITY,
    SAY_BLOCKED,
    OPEN_OVERLAY,
    START,
    LATER,
    CLOSE,
    SETTINGS,
}

enum class ButtonRank { MAIN, SECOND, QUIET }

data class SetupButton(val label: String, val act: SetupAct, val rank: ButtonRank = ButtonRank.MAIN)

data class SetupPanel(
    val signal: Signal,
    val title: String,
    val lines: List<String>,
    val steps: List<String> = emptyList(),
    val picks: Boolean = false,
    val buttons: List<SetupButton>,
)

/** The first requests. All of them work with only the Gemini key. */
val FIRST_REQUESTS = listOf("Set a timer for five minutes", "What is on my screen?", "Show me how to add an alarm")

private val LATER = SetupButton("Finish later", SetupAct.LATER, ButtonRank.QUIET)

fun setupPanel(state: SetupState, facts: SetupFacts): SetupPanel =
    when (state.stage) {
        SetupStage.INTRO ->
            SetupPanel(
                Signal.LISTENING,
                "Say it, and your phone does it",
                listOf(
                    "DroidDive sees your screen, answers out loud and uses your apps for you. The sentence above is what it needs first: four blanks.",
                    "While you talk, your voice and your screen go to Google. DroidDive saves no record of what was said.",
                ),
                buttons = listOf(SetupButton("Fill the first blank", SetupAct.BEGIN)),
            )
        SetupStage.PAUSED ->
            SetupPanel(
                Signal.PAUSED,
                "You can stop here",
                listOf("What you filled in stays filled in. Open DroidDive any time to finish the rest."),
                buttons = listOf(SetupButton("Carry on", SetupAct.BEGIN), SetupButton("Settings", SetupAct.SETTINGS, ButtonRank.SECOND)),
            )
        SetupStage.DONE ->
            SetupPanel(
                Signal.DONE,
                "That was your first one",
                listOf(
                    "You asked, and DroidDive answered. Your screen is no longer shared.",
                    "Next time there is only one question to answer, about your screen. Android asks it every time.",
                ),
                buttons = listOf(SetupButton("Ask for something else", SetupAct.CLOSE)),
            )
        SetupStage.FIRST_REQUEST, SetupStage.CLOSED -> firstRequest(state.issue, facts)
        SetupStage.FILL ->
            when (state.focus) {
                Blank.KEY -> keyPanel(state, facts)
                Blank.MIC -> micPanel(state, facts)
                Blank.ACCESSIBILITY -> accessibilityPanel(state, facts)
                Blank.OVERLAY -> overlayPanel(state, facts)
                null -> firstRequest(state.issue, facts)
            }
    }

/** The title of a step, unless the user came back to it. */
private fun title(state: SetupState, facts: SetupFacts, gone: String, usual: String): String =
    when {
        !state.cameBack -> usual
        state.wasReady -> gone
        else ->
            when (val left = Blank.entries.size - facts.filled.size) {
                1 -> "Welcome back. One blank left"
                2 -> "Welcome back. Two blanks left"
                3 -> "Welcome back. Three blanks left"
                else -> if (left == 0) usual else "Welcome back"
            }
    }

private fun keyPanel(state: SetupState, facts: SetupFacts): SetupPanel {
    val google = SetupButton("Get a key from Google", SetupAct.OPEN_GOOGLE)
    val again = SetupButton("Paste again", SetupAct.PASTE)
    val page = SetupButton("Open Google’s page", SetupAct.OPEN_GOOGLE, ButtonRank.SECOND)
    fun trouble(signal: Signal, title: String, line: String, vararg buttons: SetupButton) =
        SetupPanel(signal, title, listOf(line), buttons = buttons.toList() + LATER)
    return when (state.issue) {
        SetupIssue.NOTHING_COPIED ->
            trouble(
                Signal.YOURSELF,
                "There is nothing to paste yet",
                "Copy the key on Google’s page first, then come back.",
                google,
                SetupButton("Paste my key", SetupAct.PASTE, ButtonRank.SECOND),
            )
        SetupIssue.WEB_ADDRESS ->
            trouble(Signal.FAILED, "That is a web address", "A key is one long run of letters and numbers. It starts with AIza.", again, page)
        SetupIssue.CUT_SHORT ->
            trouble(
                Signal.FAILED,
                "Part of the key is missing",
                "It starts the right way but stops too soon. Use the copy button on Google’s page instead of selecting it by hand.",
                again,
                page,
            )
        SetupIssue.NEW_KIND ->
            trouble(
                Signal.FAILED,
                "DroidDive can’t use this key yet",
                "It is one of Google’s newer keys, which start with AQ. So far DroidDive takes only keys that start with AIza.",
                SetupButton("Paste a different key", SetupAct.PASTE),
            )
        SetupIssue.NOT_A_KEY ->
            trouble(Signal.FAILED, "That is not a Gemini key", "A key is one long run of letters and numbers, without spaces. It starts with AIza.", again, page)
        SetupIssue.NOT_SAVED ->
            trouble(Signal.FAILED, "Your phone didn’t save the key", "Locking it away on this phone failed.", SetupButton("Save it again", SetupAct.PASTE))
        SetupIssue.DEAD ->
            trouble(
                Signal.FAILED,
                "Your key has stopped working",
                "Google refused it when you started. Everything else is still in place.",
                if (state.sawGoogle) SetupButton("Paste my key", SetupAct.PASTE) else SetupButton("Make a new key", SetupAct.OPEN_GOOGLE),
                if (state.sawGoogle) page else SetupButton("Paste a different key", SetupAct.PASTE, ButtonRank.SECOND),
            )
        else ->
            SetupPanel(
                Signal.YOURSELF,
                title(state, facts, "Your key is gone", "Get a key from Google"),
                listOf("It’s like a password that lets DroidDive use Google’s Gemini on your account. Google sets the limits and any cost."),
                steps = listOf("Sign in and press Create API key.", "Copy it, come back and paste."),
                buttons =
                    if (state.sawGoogle) {
                        listOf(SetupButton("Paste my key", SetupAct.PASTE), SetupButton("Open Google’s page again", SetupAct.OPEN_GOOGLE, ButtonRank.SECOND), LATER)
                    } else {
                        listOf(google, SetupButton("I have one. Paste it", SetupAct.PASTE, ButtonRank.SECOND), LATER)
                    },
            )
    }
}

private fun micPanel(state: SetupState, facts: SetupFacts): SetupPanel =
    when (state.issue) {
        SetupIssue.REFUSED ->
            SetupPanel(
                Signal.MUTED,
                "Then it cannot hear you",
                listOf("You said no, and that is fine. You can still change it: Android will ask one more time."),
                buttons = listOf(SetupButton("Ask me again", SetupAct.ASK_MIC), LATER),
            )
        SetupIssue.REFUSED_TWICE ->
            SetupPanel(
                Signal.MUTED,
                "Android won’t ask again",
                listOf("After two refusals it stops asking. You can still change it yourself:"),
                steps = listOf("Press Permissions, then Microphone.", "Choose Allow only while using the app."),
                buttons = listOf(SetupButton("Open app info", SetupAct.OPEN_APP_INFO), LATER),
            )
        else ->
            SetupPanel(
                Signal.ASKING,
                title(state, facts, "The microphone is off again", "Let it hear you"),
                listOf("The microphone turns on when you press Start and off when you end. You can mute it at any time."),
                buttons = listOf(SetupButton("Allow microphone", SetupAct.ASK_MIC), LATER),
            )
    }

private fun accessibilityPanel(state: SetupState, facts: SetupFacts): SetupPanel {
    val steps = listOf("Find DroidDive in the list.", "Switch it on and press Allow.")
    return when (state.issue) {
        SetupIssue.LEFT_OFF ->
            SetupPanel(
                Signal.OFF,
                "It is still switched off",
                listOf("DroidDive needs its switch turned on in Android’s list."),
                steps,
                buttons =
                    listOfNotNull(
                        SetupButton("Open accessibility again", SetupAct.OPEN_ACCESSIBILITY),
                        SetupButton("The switch is blocked", SetupAct.SAY_BLOCKED, ButtonRank.SECOND).takeIf { facts.canBeRestricted },
                        LATER,
                    ),
            )
        SetupIssue.RESTRICTED ->
            SetupPanel(
                Signal.OFF,
                "Android is blocking the switch",
                listOf("It does this to apps that were not installed from the Play Store. You can unblock it once:"),
                listOf("Press the three dots at the top.", "Press Allow restricted settings.", "Come back here."),
                buttons = listOf(SetupButton("Open app info", SetupAct.OPEN_APP_INFO), LATER),
            )
        SetupIssue.UNBLOCKED ->
            SetupPanel(
                Signal.YOURSELF,
                "Now try the switch again",
                listOf("It should turn on this time."),
                steps,
                buttons = listOf(SetupButton("Open accessibility", SetupAct.OPEN_ACCESSIBILITY), LATER),
            )
        else ->
            SetupPanel(
                Signal.YOURSELF,
                title(state, facts, "Accessibility is off again", "Let it tap for you"),
                listOf(
                    "Android calls this accessibility access. DroidDive will read what is on your screen, and tap, scroll and type in your apps. " +
                        "It does this only after you start it.",
                    if (facts.taskModelReady) {
                        "What it reads goes to Google and to the task model you chose. It stays out of banking and payment apps."
                    } else {
                        "What it reads goes to Google. It stays out of banking and payment apps."
                    },
                ),
                steps,
                buttons = listOf(SetupButton("Agree and open settings", SetupAct.OPEN_ACCESSIBILITY), LATER),
            )
    }
}

private fun overlayPanel(state: SetupState, facts: SetupFacts): SetupPanel =
    if (state.issue == SetupIssue.LEFT_OFF) {
        SetupPanel(
            Signal.OFF,
            "It is still switched off",
            listOf("Without it, you would have no bar to see or stop DroidDive while another app is open."),
            buttons = listOf(SetupButton("Open that setting again", SetupAct.OPEN_OVERLAY), LATER),
        )
    } else {
        SetupPanel(
            Signal.YOURSELF,
            title(state, facts, "Drawing over apps is off again", "Let it point"),
            listOf("DroidDive keeps a small bar on top of your other apps. It draws there to show you where to press, and the bar is where you stop it."),
            buttons = listOf(SetupButton("Open the setting", SetupAct.OPEN_OVERLAY), LATER),
        )
    }

private fun firstRequest(issue: SetupIssue?, facts: SetupFacts): SetupPanel {
    val start = SetupButton("Start and share my screen", SetupAct.START)
    return when (issue) {
        SetupIssue.NOT_SHARED ->
            SetupPanel(
                Signal.OFF,
                "Nothing was shared",
                listOf("DroidDive has to see your screen to help with it, so it did not start."),
                buttons = listOf(SetupButton("Ask me again", SetupAct.START)),
            )
        SetupIssue.ENDED ->
            SetupPanel(
                Signal.ASKING,
                "You ended it",
                listOf("Your screen is no longer shared. Choose something to say and start again when you like."),
                picks = true,
                buttons = listOf(start),
            )
        else ->
            SetupPanel(
                Signal.ASKING,
                "Choose what to say first",
                listOf(
                    if (facts.taskModelReady) {
                        "Android will ask about your screen. DroidDive looks at it only for tasks, but close what is private."
                    } else {
                        "Android will ask about your screen. Anything on it is shared until you end, so close what is private."
                    },
                ),
                picks = true,
                buttons = listOf(start),
            )
    }
}

/** The color of a blank in the sentence: the step's own color, blue when it is filled, or quiet. */
fun blankGround(blank: Blank, state: SetupState, facts: SetupFacts): Ground =
    when {
        state.stage == SetupStage.FILL && state.focus == blank -> setupPanel(state, facts).signal.ground
        blank in facts.filled -> Ground.BLUE
        else -> Ground.QUIET
    }

/** The second sentence, about the screen, which Android asks for every time. Null when it is not shown. */
fun screenGround(state: SetupState, facts: SetupFacts): Ground? =
    when (state.stage) {
        SetupStage.FIRST_REQUEST -> setupPanel(state, facts).signal.ground
        SetupStage.DONE -> Ground.QUIET
        else -> null
    }
