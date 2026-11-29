# Translation progress tracker

Working file for filling the **143 untranslated strings** in `euc-soh-android`.
All 28 full locales are now done; only the 13 deliberately-baselined low-resource
locales remain (see *Handoff* at the bottom). Delete this file when everything is done.

## Why 143?

`values/strings.xml` (base, English) has **238** strings. The 13 low-resource
locale directories under `euc-soh-android/src/main/res/` still have only **95**
of them, so each is missing the same **143** strings (the newer feature set: `info_*`,
`onboarding_*`, `import_*`, `darknessbot_*`, `files_open_with`,
`analyze_button_mock`, `offline_claim*`).

Exception: `values-pt-rBR/` holds only 29 override strings and inherits the rest
from `values-pt/`. Lint does **not** require it to be complete.

## Locale status

Legend: ✅ done · ⬜ to do · 🚫 intentionally left baselined

| locale | language | status |
|---|---|---|
| `es` | Spanish | ✅ 238/238 |
| `it` | Italian | ✅ 238/238 |
| `pt` | Portuguese (pt-PT conventions) | ✅ 238/238 |
| `ru` | Russian | ✅ 238/238 |
| `pl` | Polish | ✅ 238/238 |
| `uk` | Ukrainian | ✅ 238/238 |
| `cs` | Czech | ✅ 238/238 |
| `el` | Greek | ✅ 238/238 |
| `sv` | Swedish | ✅ 238/238 |
| `da` | Danish | ✅ 238/238 |
| `no` | Norwegian | ✅ 238/238 |
| `fi` | Finnish | ✅ 238/238 |
| `hu` | Hungarian | ✅ 238/238 |
| `ro` | Romanian | ✅ 238/238 |
| `bg` | Bulgarian | ✅ 238/238 |
| `lt` | Lithuanian | ✅ 238/238 |
| `mk` | Macedonian | ✅ 238/238 |
| `is` | Icelandic | ✅ 238/238 |
| `ja` | Japanese | ✅ 238/238 |
| `zh-rCN` | Chinese (Simplified) | ✅ 238/238 |
| `th` | Thai | ✅ 238/238 |
| `ar` | Arabic | ✅ 238/238 |
| `ms` | Malay | ✅ 238/238 |
| `gsw` | Alemannic German | ✅ 238/238 |
| `et` | Estonian | ✅ 238/238 |
| `sw` | Swahili | ✅ 238/238 |
| `am` `br` `co` `eu` `ga` `gd` `ha` `hy` `mg` `oc` `pcd` `qu` `wo` | minority / low-resource | 🚫 stay baselined |

## Tooling

Scripts live in `/tmp` (recreate if lost — see below).

- `/tmp/missing.json` — the 143 `name -> english text` pairs. Regenerate with
  `/tmp/gen_missing.py` logic: diff base `values/strings.xml` against
  `values-es/strings.xml` key sets... actually diff base against **any** 95-string
  locale, e.g. `values-de/`.
- `/tmp/apply_tr.py <lang> <file>` — appends translations to
  `values-<lang>/strings.xml`. Input format: one `name|||translation` per line.
  Refuses to write on: unknown key, duplicate key, missing key, placeholder
  mismatch (`%1$s`, `%1$d`), unescaped apostrophe, or invalid XML.
- `/tmp/sync_baseline.py` — rewrites the `message` (and `line`) of the 143
  `MissingTranslation` entries in `lint-baseline.xml` from
  `euc-soh-android/build/reports/lint-results-debug.xml`. Matches entries by the
  quoted string name inside the message, **not** by line number.
- `/tmp/cycle.sh` — lint → sync baseline → lint.

## Procedure per locale

```sh
# 1. write translations to /tmp/tr_<lang>.txt as  name|||text   (4 chunks of ~40)
python3 /tmp/apply_tr.py <lang> /tmp/tr_<lang>.txt

# 1b. Latin-script locales: keep the percent literal out of lint's printf parser
sed -i 's|<string name="offline_claim_text">|<string name="offline_claim_text" formatted="false">|' \
  euc-soh-android/src/main/res/values-<lang>/strings.xml

# 2. resource compile check (catches Android escaping bugs fast)
./gradlew :euc-soh-android:processDebugResources --no-daemon

# 3. lint -> baseline messages are now stale -> 143 errors
./gradlew :euc-soh-android:lintDebug --no-daemon
python3 /tmp/sync_baseline.py

# 4. lint again -> must be green
./gradlew :euc-soh-android:lintDebug --no-daemon
```

`apply_tr.py` needs **all 143 keys** in the file, so keep the four chunks and
`cat` them together before applying. Apostrophes must be pre-escaped as `\'`.

Lint caches analysis. For a CI-equivalent check, delete the intermediates first:

```sh
rm -rf euc-soh-android/build/intermediates/*lint*
./gradlew :euc-soh-android:lintDebug --no-daemon
```

Target: `Lint found 7 warnings (and 162 errors, 40 warnings and 2 hints filtered
by baseline lint-baseline.xml)` / `BUILD SUCCESSFUL`.

## Pitfalls already hit

1. **`100 %` breaks the build.** A literal `%` followed by a space is parsed as a
   format specifier → `StringFormatInvalid`. Write `100%` (as English does) or
   escape as `%%`. This bit Spanish and Italian.
2. **Baseline messages enumerate locales.** Translating a locale changes the text
   of all 143 `MissingTranslation` messages, so the baseline must be re-synced
   after every batch or lint reports 143 "new" errors.
3. **Baseline line numbers had drifted** ~10 lines from the current `strings.xml`,
   which is why `sync_baseline.py` matches on the string name.
4. **`translatable="false"` is a base-string property**, it cannot exempt only some
   locales. Not usable here.
5. **Never run the baseline writer against a stale/empty report** — it will blank
   every message. It now aborts when nothing matches.
6. **Preserve placeholders exactly**: `%1$s`, `%1$d`. Keep `\n` / `\n\n` escapes and
   `&gt;` / `&lt;` entities where the English source has them.
7. **Apostrophes and other Android escapes** (`'`, `"`, `?`, `@`, `&`) must be
   escaped; `apply_tr.py` handles `'` and validates the rest.
8. `third_party_licenses.md` gets touched by the build — `git checkout` it before
   committing so it stays out of the diff.
9. **`lintDebug` can be UP-TO-DATE** and silently reuse the previous report, so a
   "green" run may prove nothing. Delete `build/intermediates/*lint*` (i.e. use
   `/tmp/cleanlint.sh`) whenever you need a real verdict.
10. **`StringFormatCount` on `offline_claim_text`.** The English text
    `EUC SoH works 100% offline` contains `%` + space + `o`, which lint parses as
    the printf conversion `% o` → the base string is read as having **1** format
    argument. Any locale whose wording leaves `%` followed by a non-Latin letter
    (Ukrainian `офлайн`, Greek `εκτός`, and later `bg`, `mk`, `th`, `ja`, `zh`,
    `ar`, `hy`…) has **0** arguments and gets flagged. Fixed at the root by marking
    the base string `formatted="false"` (it is never passed to `String.format` —
    `InfoScreen.kt` uses it as a plain `stringResource`). Do **not** "fix" it with
    `%%`: that only renders correctly through `String.format`.

## Known accepted warnings

`Lint found 7 warnings`: the 2 extra vs. the original 5 are `Typos` false
positives in `values-pt` — `quilómetro` (correct pt-PT spelling, the checker wants
Brazilian `quilômetro`) and `gas` inside the identifier `R_gas`.

## Handoff — what is left

**Nothing to translate.** All 25 requested locales are at 238/238. The only
remaining `MissingTranslation` entries in `lint-baseline.xml` (143 of them, one per
string name) belong to the 13 low-resource locales that were deliberately left
baselined: `am` `br` `co` `eu` `ga` `gd` `ha` `hy` `mg` `oc` `pcd` `qu` `wo`.

They stay baselined because they are community/low-resource variants that fall back
to English; translating them is optional and out of scope. If one is ever filled in,
run `/tmp/cycle.sh` afterwards — the baseline messages enumerate the locales that
are still missing each string, so they must be re-synced.

To finish a locale for good (including the low-resource ones), delete the 143
`MissingTranslation` `<issue>` blocks from `lint-baseline.xml` instead of re-syncing
them, then run `/tmp/cleanlint.sh`. When that is done this file can be deleted.

## Caveat

All translations are machine-generated. They are strictly better than falling back
to English, but the safety-relevant strings (`info_req_proxy_note`, the alarm
guidance in `info_s2_*`, `darknessbot_warning_body`) need a native-speaker review
before release.
