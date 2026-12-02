# KumaHub

Shared Kotlin/JVM library for kumapie, kumahon and Hoshi Reader (debug fork). Each app adds this repo as a
git submodule and includes it as the Gradle module `:kumahub`.

## What is in it (step 1)

- `kumahub.jiten`: the Kotlin port of Jiten's Japanese splitter (parser, analyser, deconjugator), plus
  `SudachiSystem` (Sudachi system dictionaries loaded once per path). Resources in `src/main/resources/jiten/`.
- `kumahub.srs.Fsrs6`: the FSRS-6 scheduler.

Next steps add the review store, the device-sync protocol, hub and client.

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
