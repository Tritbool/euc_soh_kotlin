# Translation progress tracker

Working file for filling the untranslated strings in `euc-soh-android`.
**Every locale is now at 241/241 except `hy` (Armenian), which is still
baselined.** The German and French files were also re-aligned with English —
they had silently lost whole paragraphs and every `\n\n` paragraph break. See
*Structural parity*. Delete this file when everything is done.

## Why 146?

`values/strings.xml` (base, English) has **241** strings. `values-hy/` still has
only **95** of them, so it is missing the same **146** strings (the newer feature
set: `info_*`, `onboarding_*`, `import_*`, `darknessbot_*`, `files_open_with`,
`analyze_button_mock`, `offline_claim*`).

Exception: `values-pt-rBR/` holds only 29 override strings and inherits the rest
from `values-pt/`. Lint does **not** require it to be complete.

## Locale status

Legend: ✅ done · 🚫 intentionally left baselined

| locale | language | status |
|---|---|---|
| `es` | Spanish | ✅ 241/241 |
| `it` | Italian | ✅ 241/241 |
| `pt` | Portuguese (pt-PT conventions) | ✅ 241/241 |
| `ru` | Russian | ✅ 241/241 |
| `pl` | Polish | ✅ 241/241 |
| `uk` | Ukrainian | ✅ 241/241 |
| `cs` | Czech | ✅ 241/241 |
| `el` | Greek | ✅ 241/241 |
| `sv` | Swedish | ✅ 241/241 |
| `da` | Danish | ✅ 241/241 |
| `no` | Norwegian | ✅ 241/241 |
| `fi` | Finnish | ✅ 241/241 |
| `hu` | Hungarian | ✅ 241/241 |
| `ro` | Romanian | ✅ 241/241 |
| `bg` | Bulgarian | ✅ 241/241 |
| `lt` | Lithuanian | ✅ 241/241 |
| `mk` | Macedonian | ✅ 241/241 |
| `is` | Icelandic | ✅ 241/241 |
| `ja` | Japanese | ✅ 241/241 |
| `zh-rCN` | Chinese (Simplified) | ✅ 241/241 |
| `th` | Thai | ✅ 241/241 |
| `ar` | Arabic | ✅ 241/241 |
| `ms` | Malay | ✅ 241/241 |
| `gsw` | Alemannic German | ✅ 241/241 |
| `et` | Estonian | ✅ 241/241 |
| `sw` | Swahili | ✅ 241/241 |
| `oc` | Occitan | ✅ 241/241 |
| `co` | Corsican | ✅ 241/241 |
| `pcd` | Picard | ✅ 241/241 |
| `br` | Breton | ✅ 241/241 |
| `gd` | Scottish Gaelic | ✅ 241/241 |
| `ga` | Irish | ✅ 241/241 |
| `eu` | Basque | ✅ 241/241 |
| `ha` | Hausa | ✅ 241/241 |
| `wo` | Wolof | ✅ 241/241 |
| `mg` | Malagasy | ✅ 241/241 |
| `qu` | Quechua | ✅ 241/241 |
| `am` | Amharic | ✅ 241/241 |
| `hy` | Armenian | 🚫 95/241 — baselined (see *Handoff*) |

## Structural parity (de / fr)

`de` and `fr` were complete by key count but **not** equivalent to English. Three
distinct defects, all now fixed:

1. **Wrong string entirely.** `fr/onboarding_import_body` held the translation of
   `onboarding_analyze_body`, so the French import screen told users to select a
   wheel and tap *Analyze*. Broken since `bd35019e`; German handled the pair
   correctly, which is what confirmed it was a copy/paste slip and not a
   deliberate rewrite.
2. **Flattened paragraph breaks.** English uses `\n\n` between paragraphs; the
   German and French versions merged them into a single run of prose (15 strings
   in `de`, 10 in `fr`). Content was there, structure was not.
3. **Dropped content.** Several strings were *summarised* rather than translated —
   whole sentences and formula blocks simply absent. Worst in `de`:
   `info_s6_i2int_body`, `info_m3_interp`, `info_m3_tech`, `info_s6_mosfet_tech`
   lost the trapezoid-rule explanation, the MOSFET failure signature and the
   formula legends. In `fr`: `info_m8_interp`, `info_s6_req_body`,
   `info_m1_desc`, `info_s6_vidle_body`.

All 26 strings were retranslated to full English parity, preserving `\n` counts,
`&gt;` / `&lt;`, the `−` (U+2212) minus in formulas and the metric identifiers.
`fr/onboarding_analyze_body` also lost a stray `"  ` quote wrapper that left two
leading spaces on screen.

`/tmp/validate.py` now reports **0 problems** across all 42 locales.

## Three strings nobody had translated

`import_error_unsupported_version`, `import_error_unexpected_entry` and
`unknown_wheel` were added in `3bf43e96` and never translated — they were missing
from all 28 established locales (the 12 low-resource locales added later picked
them up automatically). They are user-visible import errors shown by
`MainScreen.kt` and `ArchiveImportService.kt`. Now filled in all 28.

## Tooling

Scripts live in `/tmp` (recreate if lost).

- `/tmp/missing.json` — the `name -> english text` pairs still missing from a
  95-string locale. Regenerate by diffing base `values/strings.xml` against any
  95-string locale (e.g. `values-hy/`).
- `/tmp/apply_tr.py <lang> <file>` — appends translations to
  `values-<lang>/strings.xml`. Input: one `name|||translation` per line. Refuses
  to write on unknown / duplicate / missing key, placeholder mismatch (`%1$s`,
  `%1$d`), or invalid XML. Auto-escapes `&`, `<`, `>`, `'`, `"`. Rejects the
  literal token `delays`, and for `hy`/`am` requires ≥30 % of the letters in long
  strings to be in the target script.
- `/tmp/apply_fix.py <file>` — overwrites existing values. Input:
  `locale|||key|||newtext`.
- `/tmp/append_new.py <file>` — appends keys that do not exist yet in the target
  locale (same `locale|||key|||newtext` format, same escaping). Refuses a key that
  is already present and refuses to write invalid XML. This is what filled the
  three never-translated `import_*` / `unknown_wheel` strings.
- `/tmp/validate.py` — full sweep over every `values-*/strings.xml`: XML
  well-formedness, orphan keys, placeholder parity, `\n` parity, unescaped
  apostrophes, `\|` artifacts, CJK leakage, script coverage.
- `/tmp/sync_baseline.py <report.xml>` — replaces the `MissingTranslation` entries
  in `lint-baseline.xml` with those in the given report, leaving every other
  baseline entry alone. The report **must contain all current `MissingTranslation`
  issues**, so generate it with the baseline temporarily moved aside:

  ```sh
  mv euc-soh-android/lint-baseline.xml /tmp/baseline.disabled
  bash /tmp/cleanlint.sh                       # fails, but writes the full report
  cp euc-soh-android/build/reports/lint-results-debug.xml /tmp/full_report.xml
  mv /tmp/baseline.disabled euc-soh-android/lint-baseline.xml
  python3 /tmp/sync_baseline.py /tmp/full_report.xml
  bash /tmp/cleanlint.sh                       # must end BUILD SUCCESSFUL
  ```

  Running it against a report produced *with* the baseline in place is the classic
  mistake: that report only holds the not-yet-baselined issues, so the whole block
  gets replaced by a handful of entries and every baselined issue comes back as a
  fresh error. Afterwards check `grep -c '<issue' lint-baseline.xml` is still in the
  low hundreds — if `lintDebug` ever regenerates the file from scratch it will have
  baselined the entire project.
- `/tmp/cleanlint.sh` — wipes `build/intermediates/*lint*` then runs `lintDebug`,
  so the verdict is real rather than an UP-TO-DATE cache hit.

## Procedure per locale

```sh
# 1. write translations to /tmp/tr_<lang>.txt as  name|||text   (chunks < 6 KB)
python3 /tmp/apply_tr.py <lang> /tmp/tr_<lang>.txt

# 2. resource compile check (catches Android escaping bugs fast)
./gradlew :euc-soh-android:processDebugResources --no-daemon

# 3. lint: baseline MissingTranslation messages are now stale -> errors
./gradlew :euc-soh-android:lintDebug --no-daemon
cp euc-soh-android/build/reports/lint-results-debug.xml /tmp/report.xml

# 4. re-sync the baseline messages, then verify clean
python3 /tmp/sync_baseline.py /tmp/report.xml
/tmp/cleanlint.sh        # expect: Lint found 7 warnings / BUILD SUCCESSFUL
```


## Pitfalls already hit

1. **`100 %` breaks the build.** A literal `%` followed by a space is parsed as a
   format specifier → `StringFormatCount`. Write `100%` (as English does) or mark
   the string `formatted="false"`. This bit Spanish, Italian and Basque.
2. **Baseline messages enumerate locales.** Translating a locale changes the text
   of every `MissingTranslation` message, so the baseline must be re-synced after
   every batch or lint reports them all as "new" errors.
3. **Deleting the baseline to get a clean report backfires** — `lintDebug`
   recreates it with every issue baselined. Restore from a backup and re-sync
   against a report produced *with* the baseline in place.
4. **`translatable="false"` is a base-string property**, it cannot exempt only some
   locales. Not usable here.
5. **Preserve placeholders exactly**: `%1$s`, `%1$d`. Keep `\n` / `\n\n` escapes and
   `&gt;` / `&lt;` entities where the English source has them.
6. **Apostrophes and other Android escapes** (`'`, `"`, `?`, `@`, `&`) must be
   escaped; `apply_tr.py` handles `'` and `"` automatically.
7. `third_party_licenses.md` gets touched by the build — `git checkout` it before
   committing so it stays out of the diff.
8. **`lintDebug` can be UP-TO-DATE** and silently reuse the previous report, so a
   "green" run may prove nothing. Use `/tmp/cleanlint.sh`.
9. **`StringFormatCount` on `offline_claim_text`.** The English text
   `EUC SoH works 100% offline` contains `%` + space + `o`, which lint parses as
   the printf conversion `% o`. Fixed at the root by marking the base string
   `formatted="false"` (it is never passed to `String.format` — `InfoScreen.kt`
   uses it as a plain `stringResource`). Do **not** "fix" it with `%%`.
10. **Do not translate from a truncated dump.** `info_m1_name`, `info_m1_desc` and
    `info_s3_detail` were initially mistranslated because the console dump of the
    English source was middle-truncated. Always re-print a string in full
    (`python3 -c "import json; print(json.load(open('/tmp/missing.json'))['KEY'])"`)
    before translating it, and run `/tmp/validate.py` afterwards — its `\n`-parity
    check is what caught this.
11. **Non-Latin scripts may not generate reliably.** Amharic came out fine; Armenian
    collapsed into placeholder tokens mid-word. `apply_tr.py` now rejects both the
    token and low script coverage rather than writing garbage.

## Known accepted warnings

`Lint found 7 warnings`: includes `Typos` false positives in `values-pt` —
`quilómetro` (correct pt-PT spelling, the checker wants Brazilian `quilômetro`)
and `gas` inside the identifier `R_gas`.

## Pre-existing issues found, not fixed

None outstanding. The `de` / `fr` `\n`-parity and dropped-content problems listed
here previously are fixed — see *Structural parity*.

Two `Typos` warnings remain and are accepted as false positives (see *Known
accepted warnings*); everything else lint raises is baselined and unrelated to
translations.

## Handoff — what is left

**`hy` (Armenian) only.** 146 `MissingTranslation` `<issue>` blocks remain in
`lint-baseline.xml`, each now listing just `"hy" (Armenian)`.

Armenian was attempted and abandoned: the model generating the translations could
not emit Armenian words reliably (output collapsed into placeholder tokens), so the
locale was left at its original 95 strings rather than committed with garbage.
A human translator or a proper MT service should fill `values-hy/strings.xml`,
then run the procedure above.

Once `hy` is done, delete the remaining `MissingTranslation` blocks from
`lint-baseline.xml` and run `/tmp/cleanlint.sh`. Then this file can be deleted.

## Caveat

All translations are machine-generated. They are strictly better than falling back
to English, but the safety-relevant strings (`info_req_proxy_note`, the alarm
guidance in `info_s2_*`, `darknessbot_warning_body`) need a native-speaker review
before release. This applies with extra force to the low-resource locales added in
this pass (`oc` `co` `pcd` `br` `gd` `ga` `eu` `ha` `wo` `mg` `qu` `am`), where
training data is thin and idiomatic accuracy is lower than for, say, Spanish.
