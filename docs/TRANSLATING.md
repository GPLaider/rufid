# Translating Rufid

Rufid uses English as its canonical source language. Translations live in Android string resources and are stored offline in the app. There is no translation service or machine translation at runtime. Community contributors can send regular pull requests, and no third-party tool is required.

## Humanizer 4.0

Translate the meaning, not the words. Read every string on its Android screen before you send it, and trim anything that does not earn its place.

- Cut filler, literal calques, jargon, noun piles, forced contrasts, hype, padding, and artificial language.
- Prefer short, everyday wording that fits an Android button, label, or dialog.
- Keep numbers, sizes, units, technical constraints, and risks intact.
- Separate read-only actions clearly from writes, formats, and recovery.
- Keep every destructive warning explicit. A warning about erasing a drive must still say what is lost.
- Do not turn a guarded action into a casual suggestion or drop a condition such as a disk type restriction.

These rules apply to every language. Native copy should read as if it was written for that screen, not carried over word for word.

## What to Translate

Translate the user-facing Android resource files in `app/src/main/res/values`. These include

- `main_ui.xml`
- `controllers.xml`
- `backup.xml`
- `language.xml`
- `catalog.xml`
- any other translatable resource file, such as `sizes.xml` if present

Each locale lives in its own folder, such as `values-ko`. Keep key sets identical between `values` and `values-ko`, `values-es`, `values-ru`, and `values-b+zh+Hans`. Keep the same key order where practical. Do not add, remove, or rename keys in a translation-only change.

`strings.xml` contains `app_name` with `translatable="false"`. Never translate `app_name` or change its attributes. Do not edit `strings.xml` for translation work.

User-facing Android UI text should be short and natural. Diagnostics and technical logs may stay in English when English is clearer.

## Names to Keep

Keep proper names unchanged in every locale. Never write Korean phonetics or another local script for Rufid, Ventoid, Ventoy, Rufus, Android, Windows, FreeDOS, Microsoft, Linux, SHA-256, Raw, Direct, UEFI:NTFS, Secure Boot, BitLocker, TPM, OOBE, `.iso`, `.img`, `.img.gz`, URLs, commands, file paths, units, codes, and the confirmation letter `R`.

`Ventoid` is a Latin product name. A Korean sentence can use it as a vocabulary item, as in `Ventoid에서 만든 USB 드라이브`, but do not rewrite `Ventoid` or `UEFI:NTFS` in Korean letters.

In the app language list, use the native names and do not transliterate them. Spanish and Russian screens should show the same native language names instead of local spellings.

## Korean Examples

Korean UI copy usually gets shorter when verbs and endings carry the meaning. Prefer everyday words that fit an Android screen.

| English source | Korean copy | Why it reads well |
| --- | --- | --- |
| Backup USB | USB 백업 | Direct and familiar on a button or row. |
| The file may not boot | 이 파일로 부팅되지 않을 수 있습니다. | Clear risk in a full sentence. |
| To back up the entire USB drive, choose .img or .img.gz | USB 전체를 백업하려면 .img 또는 .img.gz를 선택하세요. | Keeps the exact option names and tells the user what to choose. |
| Read-only export | 읽기 전용 내보내기 | States the safety boundary in plain words. |
| Writes only the declared volume length | 선언된 볼륨 길이만 복사 | Keeps the technical limit and avoids extra wording. |
| Bootability is not guaranteed | 부팅 가능성은 보장되지 않습니다 | Clear risk with no softening. |
| Type R to continue | 계속하려면 R을 입력하세요 | Preserves the exact Latin `R` and the action. |

Avoid syllables invented for product names. Keep `Rufid` as `Rufid` and `Ventoy` as `Ventoy`.

## Protect Confirmations and Formats

Confirmation prompts use the exact ASCII letter `R`. Do not translate it, replace it with another letter, or change its case.

Keep numbers, `%`, units, file names, and paths exactly as they appear. Do not translate commands, flags, or error identifiers.

Preserve every printf format argument, including its index, type, and count. Keep `%%` exactly as written. For example, `%1$s` and `%d` must still match the English source. Numbered arguments may be reordered when the sentence needs a different word order, as long as each index and type stays intact.

Escape `<`, `>`, `&`, and quotes inside Android XML exactly as needed. Keep all XML valid.

## Check the Screen

Review every changed string in the running app before sending it.

- Check buttons, labels, dialogs, and plural strings on a small screen at 320dp width and with the system text size at 130%.
- Make sure long strings do not wrap awkwardly or push actions off screen.
- Switch through every language with the in-app language selector at the top of the app.
- On Android 13 and later, also switch the app language through system per-app language settings and confirm the interface updates correctly.
- Verify that the language list uses native names and that mixed-language screens show no clipped text.

## Sending a Translation

Update the matching locale files only, and keep unrelated changes out of the pull request. Name the screens you reviewed, the device or emulator used, and any string that still needs a layout fix. Do not claim that all text was manually authored. Release notes and store metadata are handled separately by maintainers.
