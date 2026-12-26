# Additional Ascent scheduling and persistence ports

This change adds direct Kotlin ports of:

- `AheadFetches.smali` → `AscentAheadFetches.kt`
- `PageTranslation.Languages.smali` → `AscentLanguages.kt`
- `PageTranslation.Turns.smali` → `AscentTurns.kt`
- `RetryAllowance.smali` and `RetryAllowance$Failing.smali` → `AscentRetryAllowance.kt`
- `KeptPages.smali` → `AscentKeptPages.kt`

The only host data interface is `AscentPageHost`: cache folder, install stamp and incognito state. The persistent cache algorithm (SHA-1 key, atomic .part write, 3-day expiry, 64 MiB trim, background directory swap/delete) comes from Ascent KeptPages.

`AscentTurns` keeps Ascent's non-fair ReentrantLock, Condition, FIFO waiting collection with dynamic priority callbacks, 250 ms condition waits, lowest numeric priority wins, and explicit leave() release.

`AscentRetryAllowance` preserves the exact retry state model: per-key linear delay capped at maxDelayMs, a shared scheduling budget, pending timer rescheduling only when an earlier deadline is found, due() horizon, and worthWaiting() age check.

`AscentAheadFetches` ports all five selection helpers. These are not a replacement of the full PageTranslation asynchronous lifecycle; the latter still requires the reader host's AheadFetches/ReaderPage arrival callbacks and a complete PageTranslator implementation.

Source evidence:
- `AheadFetches.smali`
- `KeptPages.smali`
- `KeptPages$trim$$inlined$sortedBy$1.smali`
- `PageTranslation$Turns.smali`
- `PageTranslation$Languages.smali`
- `RetryAllowance.smali`
- `RetryAllowance$Failing.smali`

No cloud translation request or provider code is modified.
