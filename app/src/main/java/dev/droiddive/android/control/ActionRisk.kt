package dev.droiddive.android.control

import java.net.URI
import java.util.Locale

/** What a tap would hit. [context] is the text around it, for example the question of a dialog. */
data class TapSubject(
    val label: String?,
    val className: String? = null,
    val viewId: String? = null,
    val editable: Boolean = false,
    val keyboard: Boolean = false,
    val context: String? = null,
)

/**
 * Word lists behind the approval rules. They cover common words in some languages and will miss
 * icons and other languages, so they reduce risk but do not remove it.
 */
internal object ActionRisk {
    const val UNLABELLED = "DroidDive cannot tell what this button does, and it is in a messaging app."
    const val UNKNOWN_ADDRESS = "This opens a web address that you did not mention."
    const val MESSAGE_ENTER = "Enter may send the message."

    /** Reason to ask first, or null. */
    fun reason(target: TapSubject): String? {
        val label = target.label.orEmpty()
        val words = words(label)
        val isButton = target.className?.substringAfterLast('.')?.contains("Button") == true
        // In a long row, such as a mail in a list, a risky word is most likely just content.
        val scope = if (isButton || words.size <= SHORT_LABEL_WORDS) words else words.take(1)
        find(scope, label)?.let { return it }
        if (words.isEmpty() || isButton) find(idWords(target.viewId), "")?.let { return it }
        // "OK" means whatever the text around it asks.
        if (words.size in 1..SHORT_LABEL_WORDS && words.any { it in AFFIRMATIVE }) {
            val context = target.context.orEmpty()
            find(words(context), context)?.let { return it }
        }
        return null
    }

    /**
     * Like [reason], but only for steps that matter. Looking at something is free, "Reply" only opens an empty box
     * until something is [written], and in a long text, such as a whole comment that is one button, a word like
     * "call" is content.
     */
    fun importantReason(target: TapSubject, written: Boolean): String? {
        val words = words(target.label.orEmpty())
        if (isLooking(words)) return null
        if (!written && words.size in 1..SHORT_LABEL_WORDS && words.any { it in REPLY_WORDS } && find(words.filter { it !in REPLY_WORDS }, "") == null) {
            return null
        }
        // "New post" opens an empty page. "Post" alone still asks, because a picture can be posted without a word.
        if (!written && words.size in 2..SHORT_LABEL_WORDS && words.first() in COMPOSE_WORDS && find(words.filter { it !in POSTS }, "") == null) {
            return null
        }
        val reason = reason(target) ?: return null
        if (words.size <= LONG_TEXT_WORDS) return reason
        val start = target.copy(label = words.take(SHORT_LABEL_WORDS).joinToString(" "))
        val hard = words.filter { it !in CONTENT_WORDS }
        return reason(start) ?: RISKY.filter { it.first !in CONTENT_REASONS }.firstNotNullOfOrNull { (why, terms) ->
            val joined = " ${hard.joinToString(" ")} "
            why.takeIf { terms.any { if (isUnspaced(it)) it in target.label.orEmpty() else " $it " in joined } }
        }
    }

    /** "View 1 reply", "Show order", "1 reply", "Antworten anzeigen". Not "View and pay". */
    fun isLooking(label: String?): Boolean = isLooking(words(label.orEmpty()))

    private fun isLooking(words: List<String>): Boolean {
        if (words.isEmpty() || words.size > LOOK_LABEL_WORDS) return false
        val looks = words.first() in LOOK_WORDS || words.last() in LOOK_WORDS_LAST || (words.size <= 3 && words.first().all { it.isDigit() })
        // Only the names of things may be left: a second verb would do something.
        return looks && find(words.filter { it !in THINGS }, "") == null
    }

    fun isMessagingApp(packageName: String?): Boolean {
        val name = packageName?.lowercase(Locale.ROOT) ?: return false
        return MESSAGING_APPS.any { name == it || name.startsWith("$it.") } ||
            name.split('.').any { segment -> MESSAGING_SEGMENTS.any { segment.contains(it) } }
    }

    fun isEnterKey(label: String?): Boolean = label != null && label.trim().lowercase(Locale.ROOT) in ENTER_KEYS

    fun isSecretField(label: String?, viewId: String?): Boolean {
        val words = words(label.orEmpty())
        if (words.size <= SECRET_LABEL_WORDS && (words.any { it in SECRET_WORDS || it == "pin" } || namesCode(words))) return true
        val id = idWords(viewId)
        return id.any { it in SECRET_WORDS || it == "pin" } || namesCode(id)
    }

    /** True when a question to the user asks for a password, PIN, one-time code or card number. */
    fun asksForSecret(question: String): Boolean {
        val words = words(question)
        if (words.any { it in SECRET_WORDS } || namesCode(words)) return true
        if (UNSPACED_SECRETS.any { it in question }) return true
        if (Regex("\\bPIN\\b").containsMatchIn(question)) return true
        val text = " ${words.joinToString(" ")} "
        return SECRET_PHRASES.any { " $it " in text }
    }

    /**
     * True when a browser would open [text] instead of searching for it: it starts with a scheme,
     * or with a host name that is followed by a path or by nothing. A plain mail address counts
     * only in an address bar, since sign-in forms ask for one too.
     */
    fun looksLikeAddress(text: String, viewId: String?): Boolean {
        val typed = clean(text)
        if (SCHEME.containsMatchIn(typed)) return true
        if (MAIL.matches(typed) && idWords(viewId).none { it in ADDRESS_BAR_IDS }) return false
        val first = typed.takeWhile { !it.isWhitespace() }
        if (!HOST.containsMatchIn(first)) return false
        return first == typed || first.any { it in "/\\?#" }
    }

    /**
     * For a tap while the focused field holds an unknown address: true if it may open it, such as a
     * Go button or the suggestion that repeats the address.
     */
    fun mayOpenAddress(target: TapSubject?, address: String): Boolean {
        val label = target?.label?.trim()?.lowercase(Locale.ROOT)
        if (target != null && target.editable) return false
        if (label.isNullOrEmpty()) return true
        if (target.keyboard) return label.length > 1 && label !in HARMLESS_KEYS
        val bare = clean(address).lowercase(Locale.ROOT).replace(SCHEME, "").trimStart('/').removePrefix("www.")
        val host = bare.takeWhile { it !in "/\\?#:" }
        return host in label || words(label).any { it in OPEN_WORDS }
    }

    /** Browsers drop invisible characters around an address. */
    private fun clean(text: String): String = text.trim { it.isWhitespace() || it.isISOControl() || it.category == CharCategory.FORMAT }

    /**
     * True when the user named this exact address, or its host and the address adds no query,
     * fragment or login, which could carry data.
     */
    fun isMentioned(url: String, userText: String): Boolean {
        val address = clean(url)
        val said = userText.lowercase(Locale.ROOT)
        if (address.isEmpty()) return false
        if (containsWhole(said, address.lowercase(Locale.ROOT))) return true
        val uri = runCatching { URI(if (SCHEME.containsMatchIn(address)) address else "https://$address") }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return false
        if (uri.rawQuery != null || uri.rawFragment != null || uri.rawUserInfo != null) return false
        return containsWhole(said, host) || containsWhole(said, "www.$host")
    }

    /** The match must not be part of a longer name: "bank.com" is not in "mybank.com.example". */
    private fun containsWhole(text: String, part: String): Boolean {
        var from = text.indexOf(part)
        while (from >= 0) {
            val before = text.getOrNull(from - 1)
            val end = from + part.length
            val after = text.getOrNull(end)
            val next = text.getOrNull(end + 1)
            val startsClean = before == null || !(before.isLetterOrDigit() || before in ".-_@")
            // A full stop at the end of a sentence is fine, ".example" is not.
            val endsClean = after == null || !(after.isLetterOrDigit() || after in "-_") &&
                !(after == '.' && next != null && next.isLetterOrDigit())
            if (startsClean && endsClean) return true
            from = text.indexOf(part, from + 1)
        }
        return false
    }

    private fun find(words: List<String>, text: String): String? {
        if (words.isEmpty()) return null
        val joined = " ${words.joinToString(" ")} "
        val lower = text.lowercase(Locale.ROOT)
        for ((reason, terms) in RISKY) {
            if (terms.any { if (isUnspaced(it)) it in lower else " $it " in joined }) return reason
        }
        return null
    }

    private fun namesCode(words: List<String>): Boolean =
        words.any { it in CODE_WORDS } && words.any { it in CODE_QUALIFIERS }

    private fun words(text: String): List<String> =
        text.lowercase(Locale.ROOT).split(NOT_WORD).filter { it.isNotEmpty() }

    /** "com.app:id/btnSend" gives btn, send. */
    private fun idWords(viewId: String?): List<String> =
        words(viewId.orEmpty().substringAfterLast('/').replace(CAMEL, "$1 $2").replace('_', ' '))

    /** Chinese, Japanese and Korean labels have no spaces to split on. */
    private fun isUnspaced(term: String): Boolean = term.any { it.code in 0x3040..0x9FFF || it.code in 0xAC00..0xD7AF }

    private const val SHORT_LABEL_WORDS = 4
    private const val LOOK_LABEL_WORDS = 6
    private const val LONG_TEXT_WORDS = 8
    private const val SECRET_LABEL_WORDS = 6
    private val NOT_WORD = Regex("[^\\p{L}\\p{M}\\p{N}]+")
    private val CAMEL = Regex("(\\p{Ll})(\\p{Lu})")

    /** "https://x", also "https:x", which browsers repair. "note: x" is text. */
    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:(?=\\S)(?!\\d+(?:[/?#]|$))")
    private const val DOT = "(?:[.\u3002\uFF0E\uFF61]|%2e)"

    /** Optional login, then a name with a dot, an IPv4 or IPv6 address or localhost, then the end, a port or a path. */
    private val HOST = Regex(
        "^(?:[/\\\\]{2,})?(?:[^\\s/?#@]*@)?(?:(?:[\\p{L}\\p{N}_-]+$DOT)+(?:\\p{L}[\\p{L}\\p{N}-]+)$DOT?|\\d+(?:$DOT\\d+){3}|\\[[0-9A-Fa-f:.]+]|localhost)" +
            "(?::\\d*)?(?:[/\\\\?#]|$)",
        RegexOption.IGNORE_CASE,
    )
    private val MAIL = Regex("[^\\s/?#@:]+@[^\\s/?#@:]+")
    private val ADDRESS_BAR_IDS = setOf("url", "omnibox", "location", "address", "addressbar", "urlbar")
    private val HARMLESS_KEYS = setOf("space", "shift", "delete", "backspace", "leertaste", "löschen", "umschalttaste")
    private val OPEN_WORDS = setOf(
        "go", "open", "visit", "load", "enter", "search", "öffnen", "suchen", "los", "ir", "abrir", "buscar", "ouvrir", "aller",
        "rechercher", "apri", "vai", "cerca", "openen", "zoeken", "otwórz", "szukaj", "открыть", "перейти", "найти", "поиск",
        "отвори", "търси", "търсене", "aç", "git", "ara", "打开", "搜索", "開く", "検索", "열기", "검색",
    )

    private fun terms(vararg lines: String): List<String> = lines.flatMap { it.split(',') }.map { it.trim() }

    private val RISKY: List<Pair<String, List<String>>> = listOf(
        "This may send something." to terms(
            "send, resend, reply, submit, confirm, senden, abschicken, absenden, antworten, bestätigen",
            "enviar, responder, confirmar, envoyer, répondre, confirmer, invia, rispondi, conferma",
            "verzenden, verstuur, bevestigen, wyślij, potwierdź, отправить, подтвердить, надіслати",
            "изпрати, изпращане, потвърди, gönder, onayla, skicka, 发送, 發送, 提交, 送信, 보내기, 전송, إرسال, भेजें",
        ),
        "This may publish something." to terms(
            "post, publish, tweet, repost, retweet, go live, veröffentlichen, posten, publicar, publier",
            "pubblica, plaatsen, opublikuj, опубликовать, опублікувати, публикувай, paylaş, 发布, 發佈, 投稿, 게시, نشر",
        ),
        "This may start a call." to terms(
            "call, dial, redial, anrufen, llamar, ligar, appeler, chiama, bellen, zadzwoń, позвонить",
            "подзвонити, обади, обаждане, 拨打, 呼叫, 発信, 통화, اتصال",
        ),
        "This may cost money." to terms(
            "buy, purchase, pay, order, checkout, check out, subscribe, book, reserve, donate, transfer, bid",
            "kaufen, bestellen, bezahlen, zahlen, buchen, abonnieren, überweisen, comprar, pagar, suscribirse",
            "assinar, acheter, payer, commander, réserver, s abonner, acquista, compra, paga, ordina, abbonati",
            "kopen, betalen, kup, zapłać, zamów, купить, оплатить, заказать, купити, купи, плати, поръчай",
            "satın al, öde, köp, betala, 购买, 購買, 支付, 付款, 購入, 注文, 구매, 결제, شراء, ادفع, खरीदें",
        ),
        "This may delete something." to terms(
            "delete, remove, erase, uninstall, reset, clear data, clear all, empty trash, löschen, entfernen",
            "deinstallieren, zurücksetzen, eliminar, borrar, excluir, apagar, desinstalar, supprimer, effacer",
            "désinstaller, elimina, cancella, rimuovi, disinstalla, verwijderen, usuń, odinstaluj, удалить",
            "видалити, изтрий, изтриване, премахни, sil, kaldır, ta bort, 删除, 刪除, 卸载, 削除, 삭제, حذف, हटाएं",
        ),
        "This may install something." to terms(
            "install, installieren, instalar, installer, installa, installeren, zainstaluj, установить",
            "встановити, инсталирай, инсталиране, yükle, installera, 安装, 安裝, インストール, 설치, تثبيت",
        ),
        "This may accept terms or give a permission." to terms(
            "accept, agree, allow, consent, authorize, authorise, grant, akzeptieren, zustimmen, erlauben, zulassen",
            "aceptar, acepto, aceitar, permitir, autorizar, accepter, accepte, autoriser, accetta, accetto, consenti",
            "accepteren, akkoord, toestaan, akceptuję, akceptuj, zgadzam, zezwól, принять, принимаю, согласен",
            "разрешить, прийняти, дозволити, приемам, приеми, съгласен, разреши, kabul, izin ver, godkänn",
            "同意, 接受, 允许, 許可, 동의, 허용, موافق, सहमत",
        ),
        "This may change an account." to terms(
            "sign out, log out, logout, sign up, create account, close account, deactivate, change password",
            "change email, unsubscribe, abmelden, registrieren, kündigen, cerrar sesión, sair, déconnexion",
            "se déconnecter, disconnetti, esci, uitloggen, wyloguj, выйти, вийти, изход, çıkış, 退出登录, 注销, ログアウト, 로그아웃",
        ),
    )

    private val LOOK_WORDS = setOf(
        "view", "see", "show", "hide", "read", "ver", "mostrar", "voir", "afficher", "vedi", "mostra", "bekijk", "toon",
        "zobacz", "pokaż", "показать", "посмотреть", "показати", "переглянути", "виж", "вижте", "покажи", "преглед", "прочети", "скрий",
    )
    private val LOOK_WORDS_LAST = setOf("anzeigen", "ansehen", "ausblenden", "bekijken", "tonen", "gör", "göster", "görüntüle")

    /** Risky as a verb, harmless as the thing that is looked at. */
    private val THINGS = setOf("reply", "post", "call", "order", "tweet", "repost", "antworten", "posten")
    private val COMPOSE_WORDS = setOf("create", "new", "write", "add")
    private val POSTS = setOf("post", "tweet")
    private val REPLY_WORDS = setOf("reply", "antworten", "responder", "répondre", "rispondi")

    /** Money words that ordinary sentences are full of. */
    private val CONTENT_WORDS = setOf("order", "book", "reserve", "transfer", "bid", "remove", "accept", "allow", "agree", "reset", "grant")
    private val CONTENT_REASONS = setOf("This may send something.", "This may publish something.", "This may start a call.")

    private val AFFIRMATIVE = setOf(
        "ok", "okay", "yes", "continue", "proceed", "done", "next", "ja", "weiter", "sí", "si", "continuar", "sim",
        "oui", "continuer", "continua", "doorgaan", "tak", "dalej", "да", "ок", "продолжить", "так", "продължи", "evet", "devam",
    )

    private val ENTER_KEYS = setOf("enter", "return", "go", "done", "send", "eingabe", "eingabetaste", "intro", "entrée", "invio")

    private val MESSAGING_APPS = listOf(
        "com.whatsapp", "org.telegram", "org.thunderdog.challegram", "org.thoughtcrime.securesms", "com.facebook.orca",
        "com.facebook.mlite", "com.viber.voip", "com.discord", "com.slack", "com.skype", "com.microsoft.teams",
        "jp.naver.line.android", "com.kakao.talk", "com.tencent.mm", "com.tencent.mobileqq", "com.snapchat.android",
        "com.instagram.android", "com.android.mms", "com.google.android.gm", "com.google.android.talk", "com.google.android.apps.dynamite",
        "com.google.android.apps.tachyon", "com.microsoft.office.outlook", "ch.protonmail.android", "im.vector.app", "ch.threema.app",
        "com.zing.zalo", "com.imo.android.imoim", "com.linkedin.android",
    )
    private val MESSAGING_SEGMENTS = listOf("messaging", "messenger", "whatsapp", "telegram", "chat", "email", "mail")

    private val SECRET_WORDS = setOf(
        "password", "passwords", "passcode", "passphrase", "otp", "cvv", "cvc", "totp", "2fa", "passwort", "kennwort",
        "einmalcode", "contraseña", "clave", "senha", "wachtwoord", "hasło", "пароль", "парола", "паролата", "şifre", "parola",
        "lösenord", "adgangskode", "salasana",
    )
    private val UNSPACED_SECRETS = listOf("密码", "密碼", "验证码", "驗證碼", "パスワード", "暗証番号", "認証コード", "비밀번호", "인증번호")
    private val SECRET_PHRASES = listOf(
        "pin code", "your pin", "pin number", "card number", "credit card", "debit card", "seed phrase", "recovery phrase", "recovery key",
        "private key", "secret key", "api key", "mot de passe", "palavra passe", "numéro de carte", "número de tarjeta", "kartennummer",
    )
    private val CODE_WORDS = setOf("code", "codes", "código", "codice", "kod", "код", "кода", "tan")
    private val CODE_QUALIFIERS = setOf(
        "verification", "verify", "security", "login", "sms", "otp", "one", "time", "auth", "authentication", "authenticator",
        "confirmation", "digit", "sent", "received", "access", "backup", "recovery", "2fa", "mfa", "bestätigungscode", "sicherheits",
        "verificación", "seguridad", "verificação", "segurança", "vérification", "sécurité", "verifica", "sicurezza", "weryfikacyjny",
        "подтверждения", "потвърждение", "doğrulama",
    )
}
