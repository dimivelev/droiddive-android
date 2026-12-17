# DroidDive Safety Rules

DroidDive can see and operate your phone through Accessibility. These rules are enforced in code
(`control/SafetyPolicy.kt`), not just the model prompt. Strict mode is on by default.

## What strict mode blocks

`SafetyPolicy(strict = true)` blocks actions and text input in packages matching these categories
(case-insensitive, dot-separated package segments):

- **System security surfaces:** Settings (`com.android.settings`, `com.google.android.settings`),
  permission controllers, package installers, `com.android.systemui`, and Play Store
  (`com.android.vending`, including purchases).
- **Banking and payments:** banks (bank/banking, chase, wellsfargo, bankofamerica, citibank,
  capitalone, hsbc, barclays, santander, revolut, monzo, n26, ing, wise), payment/wallet apps
  (paypal, venmo, cashapp, zelle, wallet, upi, phonepe, paytm, gpay, googlepay, androidpay, `pay`
  as a whole segment), and explicit known packages such as Google Pay India
  (`com.google.android.apps.nbu.paisa.*`), Google Wallet (`com.google.android.apps.walletnfcrel`),
  Cash App (`com.squareup.cash`), and Samsung Pay (`com.samsung.android.spay`).
- **Crypto wallets:** coinbase, binance, kraken, crypto, metamask, trustwallet, phantom, robinhood,
  `crypto.com`.
- **Password managers and authenticators:** onepassword, lastpass, bitwarden, dashlane, keeper,
  nordpass, authenticator, authy.

Segment-aware matching keeps ordinary apps (Spotify, WhatsApp, Chrome, YouTube,
`com.example.painting`) allowed. Web banking inside a browser is not blocked.

**GMS decision:** `com.google.android.gms` is not blanket-blocked because many benign apps rely on
Play services (sign-in, location, notifications). Payment/wallet subpackages such as
`com.google.android.gms.wallet` or `.pay` are still blocked by token rules. `com.android.vending`
is blocked.

## Limits and protections (always on)

- **Password fields are never typed into**, even with strict mode off. Secrets must not enter
  model context; enter passwords yourself.
- Text longer than **4,000 characters** is denied.
- Tool calls are capped per user turn: **24** in strict mode, **40** with strict off. The
  24th/40th call is allowed; the next is denied.
- Strict mode also refuses payment-card-like text (13–19 digits, optional spaces/hyphens, passing
  the Luhn check). Phone numbers (10 digits), OTPs, and typical order numbers are not flagged.

## Disabling strict mode

Turn off **Strict safety** in DroidDive Settings (`AppSettings.strictSafety = false`, constructing
`SafetyPolicy(strict = false)`). This disables only the package blocklist and card detection;
password-field denial, the 4,000-character limit, and the 40-call cap remain. Not recommended for
everyday use.

## Implementer rules

- Call `isBlockedPackage` / `checkAction` before any action targeting a package (`tap`,
  `tap_text`, `open_app`, etc.) and `checkTextInput` for `type_text` with the focused field's
  password flag.
- Enforce `checkToolCallCount` on every tool call in a turn. Treat `Deny` as final; return
  `BLOCKED_SURFACE`, `PASSWORD_FIELD`, or `BUDGET_EXCEEDED` as appropriate.
- Null or blank package names are allowed at the policy layer; executors still validate arguments.
  Never log typed text or secrets.

## Residual risks

The blocklist is heuristic, not exhaustive: renamed/new banking apps, web banking in browsers, and
prompt injection can still cause unintended actions. Luhn detection can miss non-standard card
formats and may flag a 13–19 digit order number that happens to pass Luhn. Password-field
detection relies on Android's accessibility password flag. Screen capture and spoken output are
separate privacy risks; see `docs/security/THREAT_MODEL.md`.
