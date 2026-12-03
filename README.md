# KumaHub

Shared Kotlin/JVM library for kumapie, kumahon and Hoshi Reader (debug fork). Each app adds this repo as a
git submodule and includes it as the Gradle module `:kumahub`.

## What is in it (steps 1-2)

- `kumahub.jiten`: the Kotlin port of Jiten's Japanese splitter (parser, analyser, deconjugator), plus
  `SudachiSystem` (Sudachi system dictionaries loaded once per path). Resources in `src/main/resources/jiten/`.
- `kumahub.chardict`: per-series character dictionaries (port of Bee's builder, MIT, `NOTICE.md`):
  `CharacterDictionaryBuilder.buildForWork(anilistId, "ANIME"|"MANGA", dictTitle)` → Yomitan zip bytes of the work
  and its prequels (never sequels). The face matcher stays in each app.
- `kumahub.glossary`: dictionary entries drawn natively (no WebView, no HTML): `GlossaryTree.parse(raw)` → blocks
  (paragraphs of text / tags / ruby / images, lists with the dictionary's markers, tables, folding parts, each with
  its `data.content` role); `GlossaryNodes` (flat runs + `meaningLines` for the quick cards); `Reading` (pitch
  morae and downstep drawing data, furigana).
- `kumahub.srs.Fsrs6`: the FSRS-6 scheduler.
- `kumahub.srs.Srs`: the review store (cards, revlog, exposures, outbox, known-word layers) over the `SqlDb`
  interface; `JdbcSqlDb` is its java.sql implementation (the app brings the sqlite-jdbc driver).
- `kumahub.srs` known words: `WordKey` (sync keys), `KnownWords`, `AnkiKnown` (kuma3 layer), `JitenKnown` /
  `KnownImport` / `importJiten` (Jiten layer).
- `kumahub.srs.PeerSync`: the device-sync client (`kumapie-device-1`: /pair, HMAC-signed /sync), with `PeerPrefs` /
  `FilePeerPrefs` (pairing storage), `HubScan` (finds a hub on the LAN) and `SyncGate` (coalesces sync requests).
- `kumahub.srs.hub`: the sync hub, `HubServer` (HTTP side) and `HubStore` (merged state in one JSON file).
- `kumahub.srs.SyncProtocol`: the additive protocol parts every app shares: `app` / `caps`, device names per app,
  reading places (`read` for manga, `books` for novels, `at` in ms), item keys (`al:<AniList id>` or `t:<normalised
  title>`) and the merged view of places across devices.

## Use it in an app

```
git submodule add https://github.com/Pedrubik2000/KumaHub kumahub
```

`settings.gradle.kts`: `include(":kumahub")`. The app needs the Kotlin JVM plugin on its build classpath. Then
depend on `project(":kumahub")`, delete the app's own copies of the moved files and their resources (two
`jiten/*.def` / `deconjugator.json` on the classpath clash), and change the imports to `kumahub.*`.

## Tests

```
gradlew -p <this folder> test
```

The golden tests (`JitenParserCasesTest`, `JitenAnalyserCasesTest`, `JitenLexiconTest`) run only when
`KUMAPIE_JITEN_CASES`, `KUMAPIE_SUDACHI_DIC`, `KUMAPIE_SUDACHI_USER` and `KUMAPIE_JITEN_LEXICON` point to the data.

## Licence

GPL-3.0 (`LICENSE`). The Jiten port is Apache-2.0 code modified and redistributed under the GPL-3.0: see
`src/main/kotlin/kumahub/jiten/NOTICE.md`.
