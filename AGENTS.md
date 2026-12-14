# Agent and contributor instructions

PokerSI is an Android poker game where every opponent is played by a large
language model running **on the phone** (llama.cpp, GGUF models). It looks
like a 90s video poker cabinet on a green card table: chunky 8-bit
cards, lamp-lit pixel felt, CRT scanlines, marquee lights, LED
pot counters, HOLD buttons, and silly opponents who trash-talk. Read
`README.md` for the feature overview and keep it in sync with any behavior
you change.

## Latest-only platform policy

Same as the author's other Android apps (bf-12c, CozyGrams):

- `targetSdk` and `compileSdk` are the latest public stable API level
  (`app/build.gradle.kts`). `minSdk` is the newest API the code uses (33, for
  the `POST_NOTIFICATIONS` permission). No `Build.VERSION.SDK_INT` checks, no compat shims.
- AGP, Kotlin, Compose BOM, libraries (`gradle/libs.versions.toml`) and the
  Gradle wrapper (checksum-pinned) track the latest stable releases.
  Dependabot moves them in one combined PR per quarter; "latest" means never
  holding a version back, not chasing every release the week it lands. Do not
  copy version numbers into docs.

## Layout

- `app/src/main/cpp/` — `pokersi-jni.cpp`, the JNI bridge to llama.cpp, and
  `llama.cpp/`, a git submodule of the
  [andriydruk/llama.cpp-android](https://github.com/andriydruk/llama.cpp-android)
  fork that LM Playground uses (upstream plus `fd:N` file-descriptor paths,
  so models picked through the Storage Access Framework load without a copy).
- `app/src/main/java/com/bradflaugher/pokersi/`
  - `Links.kt` — Share app, Rate on Google Play, Send feedback (a new
    GitHub issue), the privacy policy and the source code: intents to the
    share sheet, Play Store and browser, never a network call. A missing
    handler returns false instead of crashing.
  - `game/` — `GameController` (runs a table for the UI, and owns each
    table's `TableTalk`), settings, the saved run, the daily record and
    `Stats` (lifetime records for the STATS screen, fed by `GameController`
    at each hand's end, including the Hold'em starting-hand chart counted
    by `StartingHands`), all in SharedPreferences; `AttractLines` (the title
    screen's cycling credits/tour/daily/records line); `Guide` (whether the
    tour and each table hint have been seen) and `CoachMarks` (which hint,
    when).
  - `debug/` — `AiLog`, the debug console's bounded (400 entries),
    thread-safe ring buffer: prompts, grammars, streaming replies, timings,
    parsed and coerced decisions, fallbacks, engine and table events.
    `StartupTrace` adds what a cold start did.
  - `engine/` — the poker. **Pure Kotlin, no `android.*` imports**, fully
    unit-tested. Cards and seeded decks, the hand evaluator (high hands,
    best 5 of N, Omaha's exactly-two rule, short-deck ranking), every
    `GameVariant`, the hand state machine with side pots, the agent contract
    (`Agent.kt`), `HouseBot` (a heuristic opponent, used with no model
    loaded and whenever the LLM fails), Monte Carlo equity, `TableTalk`
    (what has been said at a table, for keeping lines fresh) and `HandBlur`
    (censors the words of a line that give the speaker's hand away).
  - `run/` — the roguelite "Run" mode: tables (blinds) of rising stakes,
    chips that carry over, choosing your next table (low or high stakes),
    seeded runs and the daily run. Plain poker, no rule twists.
    Pure Kotlin too.
  - `llm/` — `LlamaNative` (JNI surface), `LlamaEngine` (loads one model,
    serializes every call on one thread), the model catalog, downloads
    (WorkManager), model storage (app storage + user-picked SAF folders),
    the prompt builder, GBNF grammar and reply parser (`LlmAgent`, which
    talks to a model through `LlmBackend`), and `TalkPlan` (what a character
    talks about this turn).
  - `ui/` — Compose. The pixel design system (`ui/pixel/`: fonts, palette,
    `PixelCard`, buttons, LED digits, green felt, CRT overlay, procedural
    pixel avatars, chiptune sound, procedural casino lounge music), and the screens: title, game picker,
    table, run tour, models, how-to-play, settings, stats, the first-run
    tour (`Tips.kt`), the one-time table hints (`Coach.kt`), `ConfirmDialog`
    and the drop-down `DebugConsole`.
- `app/src/test/` — JVM unit tests (engine, run, prompt/grammar/parser,
  table talk, the console log, stats, settings, coach marks and the guide,
  links, palette contrast). `InvariantsTest` checks the
  rules below that a compiler can't.
- `site/` — the project site on GitHub Pages
  (<https://bradflaugher.github.io/PokerSI/>), including the privacy policy
  the app and Play link to (`site/privacy/`). Static HTML and CSS in the
  cabinet look, nothing loaded from another origin; `pages.yml` deploys it
  (see `MAINTAINING.md` › Website). Keep the policy true to the app.
- `tools/` — `icon/gen_icon.py` (launcher icon), `screenshots/`
  (Play/README screenshots and captions), `llm-harness/` (the real prompts
  and grammars through llama.cpp on a desktop, single cases and whole
  sessions of table talk).

## Design rules

- **The LLM does the playing.** Each opponent is a persona (name, pixel
  face, personality) played by the loaded model. Each decision is a fresh,
  self-contained prompt: persona + rules + what that seat can see + legal
  actions + the seat's current made hand in words (tiny models can't read
  poker hands reliably), its strength, and a one-word piece of advice the
  persona may ignore. The decision is generated first on its own, constrained
  by a GBNF grammar to `{"action": "...", "amount": N}` (or a discard list)
  so a small model can't talk itself out of it or time out on chatter, then
  clamped to a legal action by `LegalActions.coerce`. If the decision step
  fails or times out, `HouseBot` decides instead and the hand carries on.
- **Fast enough to play.** Decision and table talk are separated and
  non-blocking: `LlmAgent.decide` always decides first with a short quiet
  prompt, stops the instant a fixed-amount action closes (`fold`, `check`,
  `call`, `allin`) or the JSON closes (`raise`, `discard`), and returns
  immediately so the game never waits on chatter. Optional table talk
  (`LlmAgent.talk`, `{"say": "..."}`) runs asynchronously in `GameController`
  only while the engine is idle (while the human is thinking or between hands),
  reusing the decision's KV cache prefix in `pokersi-llm.h`, and is cancelled
  immediately (scoped to its generation ID in `LlamaEngine`) the moment the
  human acts or the next bot needs the engine. If a bot decision slows down
  (`SLOW_DECISION_MS`), background idle talk pauses briefly (`THERMAL_COOLDOWN_MS`)
  so the phone can cool down. `arm64-v8a` builds enable Arm KleidiAI
  (`GGML_CPU_KLEIDIAI`), and grammar resamples partition progressive top-K
  slices (128, 1024, 8192) without refilling or re-checking earlier tiers.
  The system prompt is the same either way.
  SETTINGS > FAST FOLD (on by default): once the player has folded, the
  rest of the hand plays out at once, each opponent's `HouseBot` deciding.
  While an opponent thinks, the player can tick an advance action
  (`PreAction`: CHECK/FOLD, CHECK or CALL n, CALL ANY, ALL IN), played by
  `GameController` the moment their turn comes; a bet or raise first
  cancels a CHECK or CALL, and every pick lasts one betting round. The
  action bar ignores taps for `TAP_GUARD_MS` after it changes.
- **Table talk is on, with a hand blur.** SETTINGS > TABLE TALK is on by
  default. SETTINGS > HAND BLUR (on by default) has `GameController` pass
  every line through `HandBlur` before it shows, is recorded or reaches the
  hand history: the words that give the speaker's own hand away (face-down
  cards and ranks, pocket-pair nicknames, the made hand, a first-person
  strength claim) become a censor bar of the same length, so the player sees
  that a model leaked but not what. Off, models blurt freely (that is the
  point: testing small models' leaks); `AiLog` always keeps the raw reply.
  With TABLE TALK off, every turn is a quiet one (`LlmAgent` is told
  through `OpponentBrains.agentFor`'s `talks`), and `GameController` shows and records no line from anyone,
  House Bot and sit-down catchphrases included. The rules below are for
  when it is on.
- **Table talk stays fresh.** Small models parrot whatever the prompt
  repeats, so the catchphrase is not in the prompt (one opponent greets with
  an in-character sit-down welcome when sitting down at a fresh table, and
  `LlmAgent.talk` uses canned greetings before the first play of Hand #1;
  `TalkPlan` offers catchphrases only once play is underway). Each
  prompt carries a short, varied hint (react to the last action, answer
  whoever spoke, tease someone, the pot, the board, something in
  character), the latest lines by others and the character's own last
  lines. One `TableTalk` per table, shared by every seat (LLM and House
  Bot) and new for each table, remembers what was said; a line that
  repeats it (same words, mostly the same words, or the catchphrase
  uninvited) is held back while it streams and swapped for a House Bot
  line nobody said lately, or silence. Held back means held for as long as
  the finished line could still turn out a repeat (`TableTalk.mightRepeat`),
  so a bubble never shows a line that is then swapped; the bubble streams
  whole words only.
- **Bubbles come and go.** At most the two latest speakers' lines show,
  laid out together so they never overlap (`stackBubbles`), and a finished
  line goes away by itself after a short hold (`Pacing.chatterHoldAt`: a
  base plus a little per character, capped; scaled by game speed, frozen
  while paused).
- **No model? Still playable.** With no model loaded, opponents are played
  by `HouseBot` and the table says so. The game never blocks on a download.
- **Infinitely replayable.** Random personas, six variants, the Run mode's
  escalating tables, seeded runs and a daily seed.
- **Fair dealing.** Decks are shuffled with a seeded `kotlin.random.Random`;
  agents only ever see a `DecisionContext` of what their seat may know.
- Network is used only to download models the user chooses, from Hugging
  Face. No analytics, no ads, no accounts.
- Rating is a passive item (SETTINGS > ABOUT > RATE opens the Play
  listing), never a prompt, reminder or the in-app review API. No "please
  share" nags, and no email addresses in the app: feedback goes to GitHub
  issues. `InvariantsTest` checks this, the permissions and that only the
  launcher activity is exported.
- **What you can see, you can tap.** The manifest starts `MainActivity`
  in portrait and `MainActivity.unlockRotation` gives rotation back after
  boot (at once on large screens). Both halves are needed: Play services'
  Game Dashboard lays a full-screen overlay over every `appCategory="game"`
  app at cold start, and for an activity with no declared orientation it
  swallowed every tap for two seconds with the menu on screen
  (`InvariantsTest` holds it). The cold-start boot screen
  (`BootOverlay`) takes taps only while it hides the menu. The moment boot
  is done its fade-out is only paint and the menu under it is live. It
  waits a moment for the engine (`LlamaEngine.starting`, capped at
  `MAX_BOOT_MS`) and until the UI thread is keeping up with frames. With
  the debug console on, `StartupTrace` notes each cold start in it (menu
  live, engine settled, UI stalls, window focus, screen changes, late or
  cancelled touches): a window that loses focus right after boot means
  something outside the app (such as Play services' Game Dashboard
  overlay) is over it. The title
  (and, on first launch, the tour) are composed under it, so nothing heavy
  is left for the moment it lifts. `ColdStartTest` steps a whole cold start
  frame by frame to hold this.
- The first-run tour must never block: SKIP, Back, or a tap outside its
  panel closes it (a tap on the panel turns the page), and SETTINGS >
  REPLAY TOUR or HOW TO > TAKE THE TOUR brings it back. Launching with the
  boolean extra `com.bradflaugher.pokersi.SKIP_TIPS` skips the tour and the
  table hints for that launch (screenshots and tests use it).
- One-time table hints (`CoachMarks`) show the first time each situation
  comes up, one at a time, once ever; they never take a tap (a touch ends
  them), never cover the action buttons or your cards, and fade after
  about 6 s. REPLAY TOUR resets them.
- Anything that throws away progress (leaving the app, quitting a quick
  table, a new tour over a saved one, abandoning a tour, resetting stats)
  goes through `ConfirmDialog`, with the safe choice as the primary button.
  Only the leave-the-app question follows SETTINGS > CONFIRM EXIT;
  destructive resets always ask. Nothing that loses nothing asks.
- Text size and contrast are set centrally in `PixelTheme` (LARGER TEXT's
  text scale, `PixelPalette.HighContrast`); screens don't special-case
  them, and a one-line `PixelText` shrinks to fit rather than clip. Text
  meets WCAG AA on the palette pairs it uses (`ContrastTest`), adjacent
  tap targets are at least `PixelSpacing.Tap` apart, and FOLD sits a
  `PixelSpacing.Guard` away from CALL and RAISE.
- Accessible to TalkBack: cards, avatars, LED counters and opponent seats
  carry content descriptions, the table announces its news in a live
  region, and every action button is at least 48dp tall.
- Poker on a green table, not a deck-builder: no Jokers, no shop.
- Never say "insert coin" (or any variant) anywhere: app strings, site,
  store listing, screenshots, docs. The author doesn't want it.
- Keep the engine pure: all Android code lives outside `engine/` and `run/`.
- The debug console (SETTINGS > DEBUG CONSOLE, then the "~" toggle pinned
  top right at the table and in the model bay, which stays put over the open
  console to close it, or a keyboard's backtick) is off by default, and `AiLog`
  records nothing unless it is on; switching it off clears it. It never
  leaves the phone except by the player's own COPY.

## Build, test, release

```sh
./gradlew lint test assembleDebug          # full build, including llama.cpp
./gradlew -PskipNative test lintDebug       # fast: no native code
```

`-PskipNative` builds without llama.cpp; the app then only offers House Bot.
Use it for unit tests, lint and screenshot work.

`.github/workflows/ci.yml` runs the unit tests and lint on every pull
request and push to `main`. Every push to `main` that changes the app builds a signed APK and
Play bundle and publishes them as the single date-labeled GitHub release
`vYYYY.MM.DD.<run>`, deleting all older releases. The same run uploads the
bundle to Google Play's Closed testing - Alpha track and syncs the store
listing (text, icon, graphics, screenshots) from
`fastlane/metadata/android`; production is the manual `play-promote.yml`
(see `MAINTAINING.md`). Pull requests build unsigned and publish nothing.
Keep `main` green.

## Screenshots

Every image in `fastlane/metadata/android/en-US/images/` and
`docs/screenshots/` is generated; regenerate them all with one command
after any visible UI change, then look at every PNG it writes:

```sh
tools/screenshots/shoot.py               # render + caption (needs ImageMagick)
tools/screenshots/shoot.py --no-render   # captions only, from build/screenshots/
```

- `shoot.py` runs `./gradlew -PskipNative -Pstore :app:testDebugUnitTest
  --tests '*StoreScreenshotTest*' --rerun`. `StoreScreenshotTest` renders
  every `ScreenshotScenes.all` scene at phone 1080x1920 (420dpi), 7-inch
  1224x2176 and 10-inch 1620x2880 (320dpi), all exactly 9:16, plus the
  whole feature graphic (`FeatureGraphic.kt`, drawn with the pixel design
  system at 320dpi so every piece of art sits on one 3px grid) and the
  launcher icon, into `build/screenshots/<class>/<scene>.png`. Without `-Pstore` (or
  `POKERSI_STORE_SHOTS`) it is skipped, so plain `test` stays fast.
- `caption.py` (ImageMagick 7 `magick` or 6 `convert`; pngquant and
  optipng when installed) picks scenes by name. `CAPTIONS` sets the store
  order, headlines (Press Start 2P, at most 13 characters a line, two
  lines) and sublines (VT323); `README_SHOTS` maps the uncaptioned README
  files. Each caption shows a different feature; keep them true to the app.
  Renaming or removing a scene means updating those two tables.
- Outputs: `phoneScreenshots/` (8), `sevenInchScreenshots/` and
  `tenInchScreenshots/` (7 each), `featureGraphic.png` (1024x500),
  `icon.png` (512x512, from the adaptive icon layers), and in
  `docs/screenshots/` the README shots plus `icon.png` (192px, rounded),
  which the README title needs.
- The quick look at UI work is still `./gradlew -PskipNative
  :app:testDebugUnitTest --tests '*ScreenshotTest*'`, which writes
  `app/build/outputs/roborazzi/`.
