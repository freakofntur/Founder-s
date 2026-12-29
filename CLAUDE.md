# Foundry (repo: Founder-s)

Project memory for Claude Code. It covers what Foundry is, how it is built, what the owner has decided and where work
stands. Keep it current: when something ships or a decision changes, update "Where things stand" and the decision log.

## What this is

Foundry is a browser built around search: "the future of search engines, with the browser as the base". The owner adds
features one at a time on top of a working skeleton.

| Part | Where | State |
|---|---|---|
| Android browser (the focus) | `android/` | A fork of Firefox for Android (Fenix on GeckoView), kept as patches over a pinned Firefox revision. GitHub Actions builds it into an installable APK. |
| Desktop prototype (Electron) | `src/`, `test/`, `README.md` | The first skeleton: an Electron browser with an on-device search engine. Paused since the move to Gecko. |

The project moved to Gecko because the owner wants Firefox extensions to work. Android comes first.

### Feature list (from the owner's Notion page "Foundry browser")

- **Bottom UI on mobile:** major controls within thumb reach, swipe gestures. Done: bottom toolbar and the gesture
  system below.
- **Multiple results for a search ("service tabs"):** spec in `docs/design/service-tabs.md`, "Results as a tab group".
  Built (2026-11-20): a search is a real tab group shown in the **Group view**: an upper row U0, U1, … and a lower row
  L0, L1, …, filled from Google AI Mode's cited sources (read in the background), with Claude and ChatGPT ask windows.
- **Result priority:** ranking by a small ML model (SLM). Not started.
- **Built on Gecko:** done.
- **Scroll on tabs (up and down):** part of service tabs (confirmed by the owner with the sketch). Each window is a
  live, interactive page: up and down scrolls the page; left and right always move that row by one window, never
  the page (owner's rule, 2026-11-20). Built with `SidewaysSwipeFrame` (see the Group view section).
- **Floating address bar (laptop only):** a right-click or double-click anywhere on a page opens the usual menu with an
  empty URL box above it, which always opens a new tab. This is for the desktop prototype, not Android.

The Notion page's tagline is "Built for builders". Its Feature list database is the owner's source of truth for
features; read it with the Notion connector (search for "Foundry browser").

Settled decisions: the name is **Foundry**. Service tabs load each service's real web page, with no APIs, so the user's
existing logins work.

## Product thinking (owner's instruction: think like an owner and investor)

Steer the work as someone who owns and is investing in Foundry: be critical, put the core value first, and make changes
accordingly. Say so plainly when something is a poor use of time. Ask before big direction changes.

- **The bet:** one search, many sources, with the user's own logins in each and no API cost. A neutral place to compare
  AIs and search side by side, which single-AI browsers (Comet, Arc Search, Opera, Chrome with Gemini) won't be.
- **Core first:** service tabs is what makes Foundry worth installing. Gesture tuning waits unless something is broken.
- **Performance budget:** a search must not load every service. Cards load only when landed on; peeking neighbours show
  a placeholder. Measure memory, data and time-to-first-card on a mid-range phone before adding services.
- **Measured (2026-12-02, emulator: Pixel 8 AVD, 2.5 GB RAM, software graphics, debug build; RSS of all Foundry
  processes from `dumpsys meminfo`, so treat as relative):**
  - Fresh start on the home screen: 903 MB, 3 processes (1 content).
  - A search's Group view open, 3 windows live (U1, U2 in reader view, L0): 985 MB, 6 content processes.
  - After swiping the upper row to U4/U5 (3 more pages): 1,200 MB. About 70 MB per extra page.
  - After closing the Group view: 1,125 MB. Pages stay loaded as ordinary background tabs until Gecko unloads them
    under memory pressure.
  - Time to first sources: 70–90 s on the emulator (the AI answer itself is slow here); sources now fill in while
    the answer streams, and the AI answer shows in L0 as soon as it is done.
  - Not measured yet: Readability's cost per page load, and the same numbers on a real mid-range phone.
  - **Done (2026-12-02):** when the Group view panel closes, the group's pages are unloaded (suspended) except the
    ones on screen, the AI answer and the selected tab; they reload when shown again. On the emulator, unloading
    one page freed about 60 MB. Opening a Page (Open) does not unload anything, so Back is instant.
- **Measured (2026-12-09): how a window shows a page.** Emulator, debug build, the "egrets" group's U2–U9 (Wikipedia,
  bird blogs; light pages, few ads), empty cache each run, 30 s per pair of windows; per-app CPU from
  `/proc/uid_cputime/show_uid_stat` (root adb), data from `dumpsys netstats detail`, memory = PSS of all Foundry
  processes. Two alternating runs per mode, ext 2.71 (scripts in the session scratchpad `bench/`):

  | Mode | CPU | Data | Memory | Reading view shows (median) | Opening a page (CPU) |
  |---|---|---|---|---|---|
  | lite (stop the page, fetch its HTML) | 239 s | 12.7 MB | 1.7 GB | 10.9 s | 51 s (full load then) |
  | cover (old: full page + reading view on top) | 248 s | 24.6 MB | 1.9 GB | 8.9 s | 47 s |
  | style (full page restyled as the reading view) | 221 s | 29.5 MB | 2.2 GB | 6.8 s | 26 s |

  Lite halves data and uses the least memory; style uses the least CPU, shows soonest, opens cheapest and keeps the
  exact line (same elements), but downloads the most and runs every page script in previews. Run-to-run CPU noise is
  ±20 s. Lite had been starting 5–10 s late (the app told a page it was in a window only after drawing the window);
  `FoundryReader.prepare` now tells it as soon as the tab has a page. Switch modes for measuring with
  `run-as org.mozilla.fenix.debug sh -c 'echo style > files/foundry-preview-mode'` (lite, cover or style; restart the
  app). Not yet measured on the phone or on ad-heavy sites, where lite should save more.
  **Measured (2026-12-10): one search, before and after the 9 Dec evening work** (U1 copy of Google's answer, `/goto`
  read at the redirect, U0x0 only on swipe, picture-only video windows). Emulator, one run each of similar searches,
  app CPU and received data from just before the search to 40 s after (scratchpad `searchbench.sh`; browser cache
  warm in both, which flatters the old build):

  | Search | Data, 3.30 → 3.41 | CPU, 3.30 → 3.41 |
  |---|---|---|
  | weather (Delhi → Chennai) | 7.9 → 1.6 MB | 75.9 → 51.2 s |
  | how-to (boil → poach an egg) | 9.3 → 4.6 MB | 53.2 → 47.3 s |

  **Chosen (owner: "do your best", 2026-12-09): "auto"** = lite on metered connections (mobile data), style on Wi-Fi;
  in either, a page that has loaded already (opened before) goes back into its window restyled, at the exact line.
  Opening a lite window keeps the reading view over the full page until it has loaded, then fades.
- **Release readiness (required before anyone else installs it; not started, needs the owner's go-ahead):**
  - Turn off or replace Mozilla telemetry (Glean), crash reporting and Mozilla API keys.
  - Use Foundry's own `applicationId` instead of `org.mozilla.fenix.debug`, and a release signing key.
  - Check MPL-2.0 and Mozilla trademark obligations, and Firefox Sync and add-on server terms.
- **Security debt:** the fork is pinned to one Firefox revision. Plan a regular update to new Firefox releases, and keep
  patches small so updates stay cheap.
- **Platform risk:** AI sites may rate-limit or bot-check auto-submitted queries (`?q=`). Check on real devices, and
  fall back to opening the AI with the question for the user to send.
- **Learning:** ranking ("Result priority") needs signal. Plan opt-in, private, on-device metrics (such as which cards
  get opened) rather than server telemetry.

## Where things stand (2026-11-20)

- **Names for the three levels** (proposed by Founder 2026-11-20, waiting for the owner's OK): **Overview** = all tabs
  and groups (Fenix's tabs tray, zoomed out); **Group view** = one group opened, with the U and L rows
  (`FoundryGroupViewFragment`); **Page** = one tab full screen (Fenix's browser screen). Use them everywhere.
- **Results as a tab group shipped to `main` (1c6d053)**, tested on the emulator (light and dark). See "Group view" below.
  Open: the owner's test on the phone; whether the video placement reading is right (see the design doc).
- **All work goes straight to `main`.** No feature branches and no PRs (the owner's rule, 2026-11-19). Commit and push
  to `main`; every push that touches `android/**` builds the nightly APK. The old
  `claude/browser-search-engine-skeleton-j5ayor` branch was fast-forwarded into `main` and is retired.
- Build `efb44fa` crashed on every launch ("Foundry needs to restart"): the crash recorder read its file on the main
  thread during startup, and StrictMode killed the app. The next build fixes this by reading in the background. It
  also contains the fix for the crash on switching to homepage tabs, the current brow rules and the card that follows
  the thumb. The owner's feedback on those is pending.
- **Direction confirmed by the owner (2026-11-19):**
  - Keep the Firefox fork, and improve the code: fixing bugs and restructuring files and folders is allowed.
  - Then build the **service tabs** results screen. This is the first new feature; it will be patch `0007`.
  - Development now happens locally on the owner's Mac, with an emulator and their phone (see "Local builds on the
    owner's Mac"). CI stays the source of the nightly APK.
- **Restructure and fixes (2026-11-19, on the Mac):**
  - Foundry's own new files moved out of the patches into `android/src/` (see below). The patches went from about
    2,100 lines to about 600, and now only edit Firefox's files.
  - Fixed: a back or forward swipe started during the previous swipe's 200 ms settle lost its underlay and showed a
    blank page.
  - Fixed: the back or forward snapshot now waits for the history index to change, not the URL, so same-URL entries
    don't wait for the full timeout.
  - Fixed: a cancelled tab switcher animation no longer runs its end action (switching tabs or opening the tray).
  - Fixed: a snapshot lookup for a history entry that doesn't exist no longer returns a stale bitmap.
- Open questions for the owner:
  - Tab switching lights the destination's brow (left for the previous tab), to match back/forward. The owner has not
    confirmed this. Flipping it is one line: `destination` in `FoundryBrowsGuide.update`.
  - The tabs-tray landing spot (`FoundryTabSwitcher.trayCell`) is an estimate of Fenix's grid. Check it against a
    screenshot.

## Android: how the fork works

Firefox itself is never committed. `android/firefox/` is a gitignored working checkout.

- `android/FIREFOX_REVISION`: the pinned `mozilla-firefox/firefox` commit (Firefox 158.0a1).
- `android/patches/NNNN-*.patch`: our **edits to Firefox's own files**, applied in order with `git apply`. Keep them
  small: a call site, a default, a string.
- `android/src/`: **Foundry's own source files**, as plain files at their path in the Firefox tree (for example
  `android/src/mobile/android/fenix/app/src/main/java/org/mozilla/fenix/foundry/FoundryCrashLog.kt`). `apply.sh` copies
  them over the checkout. Edit them here directly; there is no patch to regenerate.
- `android/overlay/`: whole files copied over the checkout. These are brand drawables generated by
  `android/branding/generate.py` (needs fontTools; brand blue `#2B50E0`, DejaVu Sans Bold). Regenerate them; don't
  hand-edit.
- `android/mozconfig`: artifact build (prebuilt Gecko, aarch64), objdir `objdir-foundry`.
- `android/signing/foundry-debug.keystore`: a fixed debug key, public on purpose (see its README), so every build
  installs over the last.
- `android/scripts/`:
  - `fetch.sh`: shallow fetch of the pinned revision.
  - `apply.sh`: resets and cleans the checkout, applies the patches, copies `src/`, the overlay and mozconfig. **This wipes
    edits in the checkout.**
  - `build.sh`: bootstrap, `./mach build`, then `./mach gradle fenix:assembleDebug`.

Which Firefox files each patch edits, and which of Foundry's own files in `android/src/` belong to that feature. Paths are under `mobile/android/fenix/app/src/main/` unless they say otherwise; `java/...` is `java/org/mozilla/fenix`.

| Patch | Files | Change |
|---|---|---|
| 0001 branding-app-name | `res/values/static_strings.xml` | App name "Foundry" |
| 0002 bottom-toolbar-by-default | `java/.../utils/Settings.kt` | `shouldUseBottomToolbar` defaults to true |
| 0003 toolbar-swipe-gestures | `java/.../browser/BrowserFragment.kt`, `java/.../home/HomeFragment.kt`, `java/.../home/ui/HomeSwipeIntegration.kt` (own files: `java/.../components/toolbar/gestures/Foundry*.kt`) | The gesture system |
| 0004 foundry-name-and-logo | `res/values/strings.xml`, `res/values/styles.xml`, `res/values-night/styles.xml`, `res/values-night-v27/styles.xml` | English strings say Foundry instead of Firefox, except Mozilla-service, legal, sync and privacy strings; logo and wordmark attributes |
| 0005 taller-address-bar | android-components `compose/browser-toolbar/.../ui/FullDisplayToolbar.kt` and `BrowserEditToolbar.kt`; `res/values/dimens.xml` | 84 dp toolbar with a 60 dp pill |
| 0006 foundry-crash-log | `java/.../FenixApplication.kt`, `java/.../HomeActivity.kt` (own file: `java/.../foundry/FoundryCrashLog.kt`) | Records crashes and shows them with a Copy button on next launch |
| 0007 service-tabs | `res/navigation/nav_graph.xml`, `java/.../search/BrowserToolbarSearchMiddleware.kt`, `java/.../search/FenixSearchMiddleware.kt` (own files: `java/.../foundry/results/*`, `assets/extensions/foundry/*`) | Searches start a search group and open the Group view |
| 0008 search-groups-in-tabs-view | `java/.../tabstray/ui/TabManagementFragment.kt` | Tapping any group in Overview opens the Group view; Overview starts the empty-group clean-up |
| 0009 back-to-group-view | `java/.../browser/BaseBrowserFragment.kt` | Back on a Page opened from the Group view returns to the Group view |

### Making a change

1. Get a patched checkout. Run `android/scripts/fetch.sh` once per machine (about 2 min, about 1 GB). If the blobless
   fetch stalls, run `git fetch --depth 1 origin <rev>` inside `android/firefox` without `--filter`. Then run
   `android/scripts/apply.sh`.
2. Edit Foundry's own files in `android/src/` (then re-run `apply.sh`, or copy them over), and Firefox's files inside
   `android/firefox/`. Mozilla's own `CLAUDE.md` and `AGENTS.md` apply in there.
   `searchfox-cli` is usually not installed, so use `rg` limited to narrow paths.
3. If you changed Firefox's files, regenerate the patch that owns each one, from inside `android/firefox`. New files
   never go in a patch; put them in `android/src/`.
   ```bash
   g=mobile/android/fenix/app/src/main/java/org/mozilla/fenix
   git diff HEAD -- $g/browser/BrowserFragment.kt $g/home/HomeFragment.kt \
     $g/home/ui/HomeSwipeIntegration.kt > ../patches/0003-toolbar-swipe-gestures.patch
   ```
   Every Firefox file belongs to exactly one patch (see the table). A new area of work gets a new numbered patch.
4. Check that every patch still applies to an unmodified Firefox:
   ```bash
   tmp=$(mktemp); export GIT_INDEX_FILE=$tmp; git read-tree HEAD
   for p in ../patches/*.patch; do git apply --cached "$p" || echo "FAIL $p"; done
   unset GIT_INDEX_FILE; rm -f "$tmp"
   ```
5. Check it compiles with `./mach gradle fenix:compileDebugKotlin`, if a local build environment exists (see below).
   Otherwise CI is the compile check.
6. Commit only `android/patches`, `android/src`, `android/overlay`, the scripts and so on (never `android/firefox`),
   then push to `main`. CI builds the APK.

### CI and the APK

- `.github/workflows/android.yml` runs on pushes and PRs that touch `android/**` or the workflow. It fetches, applies,
  installs the fixed key, builds and uploads an artifact. On pushes to `main` it also publishes `foundry-arm64.apk` to the
  `nightly` release, replacing the old file. A newer push cancels a running build. A build takes 20 to 30 minutes.
- The owner downloads from this link, which needs no login:
  https://github.com/freakofntur/Founder-s/releases/download/nightly/foundry-arm64.apk
- Check the run for the current commit:
  `gh api "repos/freakofntur/Founder-s/actions/runs?head_sha=$(git rev-parse HEAD)&per_page=1" --jq '.workflow_runs[0] | [.id,.status,.conclusion]'`.
  Get a job's logs with `gh api repos/freakofntur/Founder-s/actions/jobs/<job-id>/logs`.
- Before telling the owner a build is ready:
  - Confirm the asset's `Last-Modified` is later than the push:
    `curl -sIL <link> | grep -i last-modified`.
  - Ideally, download the APK into an empty directory and grep its `classes*.dex` for a string from the change.
- The package (`org.mozilla.fenix.debug`) and signing key never change, so a new build installs over the old one with
  no uninstall.

### Local builds on the owner's Mac (Apple Silicon)

The owner also runs Claude Code on their Mac, with the repo at `~/AndroidProjects/Founder-s`. Everything is installed
in the home folder, with no Homebrew and no sudo:

- **Tools:**
  - JDK 21: `~/dev-tools/jdk`.
  - Android SDK: `~/Library/Android/sdk`, with platform-tools, platform 36, build-tools 36, the emulator and an
    `android-36` `google_apis` arm64 system image.
  - `gh`: `~/dev-tools/bin/gh`, logged in as `freakofntur`, and set up as git's credential helper.
  - The paths are exported in `~/.zshrc`.
- **Network:** the network is IPv6-only (Jio NAT64). The Mac shows `192.0.0.2`, and the phone shows `192.0.0.4`, which
  can't be reached.
  - `~/.gradle/gradle.properties` sets `java.net.preferIPv6Addresses=true` and runs the Kotlin compiler in-process,
    because the compile daemon can't connect.
  - The Gradle wrapper's download fails here, so use a local Gradle (`~/dev-tools/bin/gradle`) for non-Firefox
    projects.
  - `mach` replaces `JAVA_TOOL_OPTIONS`, so the Gradle wrapper inside `mach build` tries IPv4 and times out
    downloading its Gradle distribution. After a Firefox update that changes the Gradle version, fetch it once by hand:
    `cd android/firefox && JAVA_HOME=$(ls -d ~/.mozbuild/jdk/jdk-17*/Contents/Home) JAVA_TOOL_OPTIONS=-Djava.net.preferIPv6Addresses=true ./gradlew --version`.
  - The blobless fetch in `fetch.sh` stalls on this network. Use a full shallow fetch instead:
    `git -C android/firefox fetch --depth 1 origin $(cat android/FIREFOX_REVISION) && git -C android/firefox checkout -f FETCH_HEAD`.
    Do this in a fresh `git init` directory. A checkout left over from a blobless fetch keeps `promisor` and
    `partialclonefilter` in its config, and goes on fetching blob by blob.
- **Devices:**
  - **Emulator:** the AVD is `Pixel` (Pixel 8, API 36). Start it with `~/dev-tools/bin/emu`; it shows up as
    `emulator-5554`. Use `-gpu swiftshader_indirect`: with `-gpu host`, Gecko's web content draws black. Launch
    Foundry with `am start -n org.mozilla.fenix.debug/org.mozilla.fenix.HomeActivity`; `monkey` can pick the debug
    build's LeakCanary launcher instead.
    - RAM is 4 GB since 2026-12-09 (`hw.ramSize` in `~/.android/avd/Pixel.avd/config.ini`; was 2 GB, which swapped
      heavily with a few search groups open and made timings meaningless).
    - Don't `adb reboot` it: the emulator crashed instead, and the next start hung on a hidden "send crash report?"
      window. If a start hangs after "Vulkan emulation initialized", kill `qemu-system-aarch64`, move
      `/tmp/android-<user>/emu-crash-*.db` aside and start again.
  - **Owner's phone:** a Nothing Phone (2) on wireless adb, because the USB cable is unreliable. Run
    `~/dev-tools/phone-connect.sh` before every install.
    - If it reports that the phone isn't connected, stop and ask the owner for the port shown on the phone's Wireless
      debugging screen, then run `phone-connect.sh <port>`.
    - The port changes whenever wireless debugging restarts.
    - The phone's IPv6 address is cached in `~/dev-tools/.phone-ip`.
  - With two devices attached, pass `adb -s <serial>`.
- **Fast loop (use this):** `android/scripts/dev.sh`. It syncs `android/src/` with checksums, so unchanged files keep
  their timestamps, and re-applies patches only when one changed. It runs bootstrap and `mach build` only the first
  time, then `./mach gradle fenix:installDebug` onto every connected device and launches Foundry. Pass `--no-install`
  to only build.
- **Gradle memory:** `~/.gradle/gradle.properties` overrides the project's settings, so it must keep Firefox's
  `-Xmx7g` heap. A 3 GB heap there made the Foundry build crawl.
- **Full build, install and launch** (slow; the same steps as CI):
  1. Build: `android/scripts/build.sh`. The APK lands under
     `android/firefox/objdir-foundry/gradle/build/mobile/android/fenix/app/outputs/apk`.
  2. Install with `adb -s <serial> install -r <apk>`.
  3. Launch with `adb -s <serial> shell monkey -p org.mozilla.fenix.debug -c android.intent.category.LAUNCHER 1`.
- **Crash logs:** read them straight from the device with `adb -s <serial> logcat -d -b crash`.

### Local builds in a Claude Code cloud sandbox

Fresh containers have no `android/firefox` and no `~/.mozbuild`. A local compile needs
`./mach --no-interactive bootstrap --application-choice mobile_android_artifact_mode` and then `./mach build`. These
sandbox-only workarounds are not in the repo:

- **Proxy for Gradle:** mach overrides `JAVA_TOOL_OPTIONS`, which drops the proxy settings.
  - Put proxy `systemProp.http(s).proxyHost` and `proxyPort` lines, and the same `-D` flags in `org.gradle.jvmargs`,
    into `~/.gradle/gradle.properties`.
  - The port changes every session. Update it with
    `P=${HTTPS_PROXY##*:}; sed -i -E "s/(proxyPort=)[0-9]+/\1$P/g" ~/.gradle/gradle.properties`.
- **Maven Central rate limits (HTTP 429):**
  - Add a `~/.gradle/init.d/` script that points Maven Central at
    `https://maven-central.storage-download.googleapis.com/maven2/`.
  - Run `export MOZCONFIG=$PWD/mozconfig` and
    `export GRADLE_MAVEN_REPOSITORIES="https://maven.mozilla.org/maven2/,https://maven.google.com/,https://maven-central.storage-download.googleapis.com/maven2/,https://plugins.gradle.org/m2/"`,
    then `./mach configure`.
- **TLS errors (PKIX):** import the proxy's CA certificate into the `cacerts` of the JDK that mach installs.
- **Stale "plugin not found" errors:** delete `~/.gradle/caches/modules-2/metadata-*`, `.gradle/configuration-cache`
  and `.gradle/mach-environment-cache`, then run `./gradlew --stop`.
- **Running builds:** run one Gradle build at a time. Send its output to a file and grep the file.
- **No device testing:** there is no KVM, so the emulator cannot run. The owner tests on their phone.
- **Low disk space:** delete `~/.mozbuild/android-device`, the system images and the emulator.

## Code conventions (Android)

- Kotlin, with warnings treated as errors. Follow Firefox's `AGENTS.md` and keep comments to a minimum: KDoc on
  classes, non-obvious parameters and constants, saying why rather than what.
- Gesture code lives in `org.mozilla.fenix.components.toolbar.gestures`, in files prefixed `Foundry`. Foundry-only
  infrastructure goes in `org.mozilla.fenix.foundry`.
- Distances are in dp (`*_DP` constants multiplied by density), like Android's own gesture thresholds. Constants live
  in a private companion object, each with a one-line KDoc.
- Keep edits to upstream files small, such as a call site or a default, and put the logic in Foundry files. Small
  patches survive Firefox updates.
- Commit messages: a subject like `Android: <what changed>`, and a body that explains why.

## Gesture system (current behaviour)

All gestures start on the bottom address bar (or the navigation bar). One handler, `FoundryToolbarGesturesHandler`,
owns them in the browser (`BrowserFragment.setupToolbarSwipeBehavior`) and on the home screen (`HomeSwipeIntegration`).

The direction is decided after 12 dp of movement (`DECIDE_DP`):

- Within 20° of horizontal (`SIDEWAYS_MAX_ANGLE`): back or forward.
- Steeper, moving away from the toolbar: the tab switcher. The exception is a swipe that starts in the system gesture
  area at the bottom of the screen, which belongs to Android's home gesture.

### The limit: `FoundrySwipeLimit` (the "eyebrows")

- Two arcs over the touch point, each the upper half of a circle beside it. Together they reach 176 dp sideways and
  dip to 94 dp straight up between them.
- Released under the arcs, nothing happens. Released past them, the action runs.
- Momentum counts: the release point is projected 0.15 s ahead using the finger's velocity.
- `isToTheSide`: a release past the limit with |dx| ≥ 64 dp counts as going to a side (the neighbouring tab). Anything
  else counts as going up the middle (the tabs tray).

### The guide: `FoundryBrowsGuide`, drawn on the window's decor view

- **Look:** shaded eyebrows.
  - A darker brow band whose top edge is exactly the limit, thick in the middle and tapering to a thin tail.
  - A lighter gradient shade covers the area under the brows.
  - Night mode uses a light shade.
  - The brows grow in from their tails when a swipe starts (220 ms). A haptic tick plays on crossing the limit.
- **Which brow reacts:** only the brow on the destination's side. Moving right brings in what is to the left (the
  previous page or the previous tab), so the left brow reacts.
- **Back or forward:** that brow fills with brand blue `#2B50E0` from its outer tail inwards, keeping pace with how far
  the finger has gone, like a loading bar. It fades once the finger is well past the limit.
- **Tab switcher:** the brows take on colour gradually, from 50% of the way to the limit until the limit. Both colour
  while heading up the middle (the tray). The colour shifts to only the destination's brow as the finger moves from
  24 dp to 64 dp sideways.

### Back and forward (like Safari on the Mac)

- The page (`swipeRefresh` in the browser, the home content on the home screen) moves 1:1 with the finger.
- An underlay behind it shows the snapshot of the previous or next history entry (`FoundryPageSnapshots`), with 0.3
  parallax.
- If there is nowhere to go, the page only gives a rubber-band pull (0.12).
- On commit:
  - The page animates off and `goBack` or `goForward` runs.
  - The snapshot stays on top until the new page has loaded (1.5 s timeout), then fades out.
- Never show white: a missing snapshot shows `FoundryPageSnapshots.placeholder`, the home background with the Foundry
  logo.

### Tab switcher: `FoundryTabSwitcher`, in the style of Android's recent apps

- **Dragging:**
  - The page shrinks into a card whose bottom edge stays under the thumb.
  - Shrinking starts after 16 dp and reaches 0.55 scale over 220 dp.
  - Up to four neighbouring tabs on each side sit beside the card, and moving sideways slides through them.
  - Titles show above the cards, over a dark scrim.
- **Limit on dragging:** the card cannot be pulled off the top of the screen. It stops under the status bar, with room
  for its title. Don't make it stop at its tabs-tray spot instead: that pinned the cards of later tabs to the bottom of
  the screen.
- **Outcomes (decided by the handler from the brows):**
  - Released under the brows: the page is restored.
  - Past a side brow: the neighbouring tab opens full screen.
  - Past the middle: the card shrinks into its estimated cell in the tabs-tray grid, then the tray opens. The estimate
    is 2 columns of 4:5 cells under an 88 dp header.
- **Card images:**
  - The current tab is captured fresh.
  - Other tabs use cached snapshots, falling back to Fenix thumbnails loaded at 0.6 of the screen size.

### Snapshots: `FoundryPageSnapshots`

- A 48 MB LRU cache of half-size bitmaps, keyed by tab id and history index and checked against that entry's URL.
- Taken 400 ms after each page finishes loading in the browser, and when a swipe starts.
- Skipped for home tabs and for engine views that are not attached, shown and laid out.

### Other UI changes

- The toolbar is at the bottom by default.
- The toolbar is 84 dp tall with a 60 dp pill, so its top is roughly level with the keyboard's space bar.
- Foundry name and logo: a white F on a blue rounded square.
- No sponsored shortcuts on the home screen (`patches/0010`: `showContileFeature` defaults to off, 2026-12-12; the
  critique's F8: an ad tile costs a builder's trust, and it skips Contile's fetch at start). The toggle still works.

## Group view (search results as a tab group)

Spec: `docs/design/service-tabs.md`, "Results as a tab group". Code: `java/.../foundry/results/`.

- **Names since 2026-12-19 (owner: "do the shift and rename"; older notes and code comments use the old names):**
  **U0** = Google's results (was U-1) · **U1** = the pictures and videos frame (was U0; its rows U1u0/U1u1… pictures
  and U1l0/U1l1… videos, were U0u/U0l) · **U2** = the first result or Google's answer box (was U1) · **U3…** = the AI
  answer's sources (were U2…) · L0 = the AI answer. The Group view opens on **U2** with U3 beside it.
- **K and the U2 stack (owner, 2026-12-19, later):** **K** = Google's knowledge/score card (answer box) as a window of its
  own between U1 and U2, landscape, no a/b/c; a search that has one opens on K, U2 one swipe on (named by Claude: K for
  Knowledge). **U2** is a landscape stack U2a, U2b… (up/down): the first result, U1l1, U1u1, the AI's first video
  (+1 priority) and its best page, higher priority first, ties by load order; re-sorts only until first moved. A page
  in U2 scrolls; at its end the swipe moves to the next item. U1 rows: U1x0 Google Images/YouTube, U1x1 its top result,
  then the AI's in answer order. Tiles show the real page at phone width shrunk to fit (no reader), colours matched to
  the browser's theme. **Newer instructions override older ones; ask if unsure (owner).**
- **U row layout (owner, 2026-12-19, evening):** every U window has U2's height (landscape, LOWER_ASPECT of the page
  width); each U part is PEEK (32 dp) narrower than the screen so the next one shows at the right (`|[=U2=][|`); a
  draggable line between the U and L rows resizes them (kept while the app runs).
- **Using K and L0, V strip (owner, 2026-12-25):** K and L0 are used like the page itself: taps, long presses and
  links go to the page; only a clearly sideways drag moves the row (`SidewaysSwipeFrame.interactive`). To open one
  full screen, drag the line between the rows until the other row is (nearly) off the screen. A sideways swipe on the
  line moves both rows: L by one window, U by one landscape part or by two portrait windows. **V** (asked for as
  "U2 alt b", named by Claude) = a full-width strip of U1's videos (U1l1, U1l2…, not U1l0): under K when there is a card
  (first screen K / V / L0), else in K's place, where the search then opens. V is part of K's part of the U row (swipes
  with it) under a draggable line of its own (`CardAndStrip`, `cardSplit`); no videos = no V. K's and L0's long press
  is the page's, so their corner icon opens Foundry's menu; a link tapped in them opens as its own page (their tab goes
  back), as L0's tab is read for the sources. Interactive only in the split view, never on a still `data:` copy.
- **The three kinds of results (owner's model, 2026-12-19):**
  1. **Google's own pages, conditioned by Foundry:** U0 (Google results), L0 (AI answer), U1u0 (Google Images),
     U1l0 (Google Videos).
  2. **First results:** the first relevant result into **U2, U1u1, U1l1**, so something shows *before* the AI answers.
     Must be fast. U2 can also be Google's own answer box (weather, calculator, a person's facts). Today read from
     Google's pages ("the crawler"); Google's own card (title, snippet, thumbnail) shows at once (e92d290).
  3. **The AI answer's sources:** the rest: U3…, U1u2…, U1l2….
- **Free only (owner, 2026-12-19):** no paid services. Use search/AI APIs only within their free limits, signed up with
  no card on file and no auto-billing; when a free limit runs out, fall back automatically to our own crawler or to
  fetching and reading the page ourselves.

- **Flow:** `FoundryResults.openIfSearch` (called from patch 0007) → `FoundrySearchGroups.start` remembers the group
  (JSON file `foundry-search-groups.json`), installs Foundry's built-in extension and opens AI Mode (`udm=50`) in a
  background tab → navigates to `FoundryGroupViewFragment`.
- **Reading AI Mode:** `assets/extensions/foundry/aimode.js` runs on `www.google.com/search?udm=50`. AI Mode's citation
  chips are buttons without links; each chip's sources sit as escaped JSON in an HTML comment
  (`<!--TgQPHd|||[[...]]-->`) next to it. The script reads those comments in page order every 2 s and sends the list
  when it has held still for one check (`FoundryAiMode` receives it per session). Plain links are a fallback. Videos
  are told apart by address (YouTube watch/shorts, youtu.be, Vimeo, Dailymotion, TikTok video, Instagram reel), images
  by file type. Google can change this format at any time: if sources stop appearing, check the comment format first,
  but first open the AI answer full screen: some answers cite nothing at all (no chips or cards; "how does a heat
  pump work", 2026-12-09). Such an answer is reported finished once the page's words hold still (`QUIET_TICKS`, about
  25 s in) instead of at the 3-minute give-up, and the status line says Google's top results stand in.
- **Tabs:** every window is a real tab in a real Fenix tab group (`tabGroupRepository.createTabGroupWithTabs`), created
  the first time the window is shown (lazy). L0 (AI Mode) always loads, because it is read. Give-up after 45 s with no
  sources: the rows open on U0/L0.
- **Rows:** two `HorizontalPager`s with `userScrollEnabled = false`; `FoundryRowDrag` moves them one window per swipe.
  Sideways drags are taken by `Modifier.sidewaysSwipes` on Compose parts and by `SidewaysSwipeFrame` around each page.
- **Panel over Overview (owner, 2026-11-20):** `FoundryGroupViewFragment` is a `<dialog>` destination (patch 0007's
  nav graph). `FoundryResults.showGroup` opens Overview first if needed, then the panel on top. A full-screen
  see-through dialog draws a dim scrim (tap = close) around a rounded panel; no header.
- **Open** releases every page view first, selects the tab and goes to the browser (a Page). **Back from that Page
  returns to the Group view** (patch 0009, `FoundryResults.backToGroup`). The address bar's back swipe still goes back
  within the page.
- **Rows (owner, 2026-12-01):** both rows snap one window per swipe, with no peeks at the edges; page dots for each
  row (lit = on screen). **Edge to edge (owner, 2026-12-10):** windows run to the panel's edges and to the bottom (4 dp
  gaps), and the dots, the progress line and the search box lie over the windows as small dark pills: the U row's dots
  in its top-right corner (centred, they covered the site icon of the window right of the middle), U0's rows' dots on
  their windows' bottom edges (a video's caption leaves room for them), the L row's above the search box, which floats
  over L0's bottom; the progress line on L0's top edge. A row with one window shows no dots. U0's rows turn up and
  down in the Group view (`UpDownRow`, `FoundryRowDrag.vertical`; `SidewaysSwipeFrame` sends a page's sideways drags
  to the U row and its up-and-down drags to the window's own row, so pages there don't scroll), dots down the right
  edge (`VerticalDots`); U0's own view keeps them sideways. Each series of windows is
  framed in its own colour for now (`SERIES_COLOURS`: pages orange, U0 green, pictures blue, videos pink, AIs yellow). A search opens on U1/U2 (U0 one swipe back) and **L0, the AI answer**. Every group reopens
  where it was left, also after a restart (`foundry-group-positions.json`, `FoundrySearchGroups.position`).
- **No reading views (owner, 2026-12-29: "remove the reading mode", L0's too; replaces the 2026-12-01 reader and
  the 2026-12-12 "L0 is just the answer"):** tiles show the page itself (`reader.js`, ~200 lines: phone-width fit,
  sticky bars hidden, opens at the article, theme flip, scroll edges for U2); L0 is Google's AI Mode page itself.
  Readability is gone from the extension, and Firefox's Reader View button is hidden (patch 0003, `BrowserFragment`
  reports reader mode as never available).
- **Foundry's own sources (owner, 2026-12-29: "if they gatekeep, we just have to build our own"):**
  `FoundryOpenSearch` looks a search up in open sources only once Google is late (no card news at 4 s, no first result
  at 10 s), so queries go to other sites only when needed: time and maths/units on the phone, weather
  (Open-Meteo, no key), people/places/things (Wikipedia summary, title must equal the search), first results
  (DuckDuckGo's plain page, else Wikipedia search). Requests say they are Foundry; no disguise. Google stays the main
  source: the own card shows as K (key `panel-own`, a `data:` copy; Open loads its page) only if Google hasn't said
  within 4 s whether it has a card, and Google's card replaces it (never closing a tab open full screen); the own first
  result fills U2 only if Google gave none in 10 s, and Google's later first result replaces it. Next phases (proposed): measure 50 searches against Google; own index of the most-used sites from
  Common Crawl.
- **L0 scrolls to the answer:** in the short L0 window Google's header and "Ask anything" bar hide the answer, so
  `aimode.js` scrolls just past the question bubble once the answer is in (once per load, not if already scrolled).
- **One group system: Fenix's native tab groups (decided by Founder, 2026-11-28).** Fenix already has full tab groups
  in Overview: create (button, menu, multi-select "Add to group", drag a tab onto a tab), rename and colour ("Edit"),
  close (put away, reopenable), delete (closes its tabs), ungroup, and closing single tabs with Undo. A search group
  *is* one of these (same id); Foundry's JSON only adds the layout (which tab is U0, L0, an AI window…) and the windows
  not yet opened. So:
  - **Keep all native group tools** as they are: rename, colour, close/reopen, delete, ungroup, add or move tabs.
    Opening a closed group (from its card) reopens it, as Fenix's own view does.
  - **The native group decides membership.** A window whose tab was closed or moved to another group leaves the rows
    (an AI window goes back to its Ask card); a tab added to a search group in Overview joins the rows after the
    search's own windows (pages above, videos and images below). `FoundrySearchGroup.rows(FoundryGroupTabs)`.
  - **Empty groups are deleted** 8 s after their last tab closes (after the Undo message), and leftovers on start-up
    once tabs are restored (`FoundrySearchGroups.cleanUpEmptyGroups`, started from Overview and the Group view):
    search groups with no open tabs, and normal groups that had tabs and have none left, open or closed (closing a
    group only hides it; its tabs stay open). A normal group with no tabs at all is left alone (may be new).
  - Not used: Fenix's own expanded group screen (the Group view replaces it for every group).
- **Search windows and their load order (owner, 2026-12-09):**
  - **U-1** = Google's results (`udm=14`), off screen; it loads only when swiped to, or if U1's fallback couldn't be
    fetched ahead (`FoundrySearchGroups.openGoogleBehind`). L-1 is kept free (owner's plan: a dictionary).
  - **U0** = a frame with two inner rows: U0u0 = Google Images photos for "<q> site:flickr.com" (`udm=2&tbs=itp:photo`),
    U0l0 = Google `udm=14` for "<q> site:youtube.com"; U0u1/U0l1… the pictures and videos. The stand-ins (U0x0) show
    only when swiped to (a real swipe: `KeepOpeningUntilMoved`'s moved flag, not just "row on index 0", which was
    briefly true while a first picture arrived and loaded them early). Owner, 2026-12-10: U0x1 is "found through
    crawlers on page source itself rather than having to load the whole U0x0 webpages": a stand-in never loads on its
    own (no timer, no background load); the window says "Finding pictures…/videos…" until U0x1 arrives. Pictures are
    read from Google Images' source as it downloads (`readRawUntil` + `rawImageFinder`: the full pictures sit in its
    data about 600 KB in; no page building), first photos on flickr.com, then photos from anywhere when Flickr has
    none. Videos come from Google's results on youtube.com (DOM + one `/goto` lookup each, real videos first).
    YouTube's own results page can't be read from a page's background request: it answers "No results found" (it
    serves results only to page visits; disguising the request was ruled out). Video windows get a tiny still page (`FoundrySearchGroups.videoPicture`, a `data:` address like
    U1's copy): YouTube's and Dailymotion's picture; for Facebook, Instagram, TikTok, Vimeo (no picture without their
    page, which plays the video muted in the window) a play sign and the site's name above the title caption. The
    video's page (several MB) loads only when the window is opened (`goLive`).
  - **U1** = Google's own answer (calculator, converter, weather, clock, dictionary, translation, stock, flights,
    places, a person's facts, a club's matches) when its "All" page has one before the first web result
    (`aimode.js answerBlocks`: every block before it at each level of the results list, since a sports card can sit in
    the same block as the first result; `notAnAnswer` drops AI Overview/AI Mode, images, videos, "People also…", ads,
    also behind a "Live · Updated" badge). Checked 2026-12-10: unit converter, translation, share price, places
    ("pizza near me": the narrow window cuts place names to 2–3 letters), football fixtures. U1's tab first shows a still copy
    of the answer made from the quick read (`answerSnapshot`: answer blocks + path, used CSS rules only, no scripts,
    `<noscript>` dropped first; loaded as a `data:` address, so Google isn't asked twice): drawn ~1.5 s after the
    answer is found. A tap in the Group view only opens a window, so the live page (`?foundry=panel`, everything but
    the answer hidden by `isolatePanel`, widgets working) loads on Open (`FoundrySearchGroups.goLive`, replacing the
    copy in history). A card Google fills in by script ("This is taking longer than usual") gets no copy: U1 loads the
    live page. Both are laid out as on a narrow phone (`<meta name="viewport" content="width=320">`) and shrunk to the
    window (about 180 px wide), where Google's boxes cut what matters (a match's date, place names); the copy sits in
    the middle of the window when shorter than it, a short answer's words (≤ 30: a clock) centred too (owner,
    2026-12-10; narrower layouts broke a clock's time over two lines); the live page only
    while it loads in a window narrower than 320 px. Draw copies on the Mac with `~/dev-tools/bin/domshot copy.html
    width height out.png` (WebKit ignores the viewport tag: draw at 320 and shrink the picture). No reading view. Debug copies: they are in `files/mozilla_components_session_storage_gecko.json`
    (base64); render them on the Mac with `qlmanage -t` (Quick Look) to test without searching Google.
  - **Testing page reading on the Mac (no Google searches):** with a file `files/foundry-debug-pages` in the app's
    files (`adb shell run-as org.mozilla.fenix.debug touch files/foundry-debug-pages`, read once per app start), each
    search saves Google's "All" page as the quick read saw it into `files/foundry-debug/` (`aimode.js savePage`,
    `FoundryAiMode.debugDir`). `pagetest --pull` copies them to `~/dev-tools/foundry-pages`; `pagetest [--compare]`
    runs aimode.js's functions on every saved page in WebKit (`~/dev-tools/bin/domrun`, a Swift tool) and prints U1's
    answer, `--compare` also with the committed script. The app's log line "Top page results … | top: …" outlines what
    sat above the first result (+ answer, - strip, ^ outside the results list).
  - **Fillers** (one per kind, before the AI's sources): `prefetchTops` on the AI page (runs at `document_start`) reads
    Google's pages as they download and stops at the first result; Google's `/goto` redirects are followed one at a
    time, stopping at the first that fits. The add-on's background page (`background.js`) makes those requests and
    reads Google's redirect itself (webRequest, blocking, its own requests only), so the result's site isn't
    contacted: 250–600 ms a link instead of 2–4 s. The AI answer's source cards use it too (`resolveGoto`). Links in
    Google's own strips (`inGoogleStrip`: Short videos, Images,
    People also ask…) are skipped. If Google answers a `/goto` with a page of its own ("Verifying your request…",
    seen right after its robot check lifted), that page follows no more links (`followGoto.refused`) and U-1 loads
    instead. Google Translate proxy links (`www-site-com.translate.goog/…?_x_tr_tl=hi`, given for some results when
    Google guesses another language) become the site's own address (`untranslated`), for fillers and the AI's
    sources. The answer's own sources push fillers along; one equal to the filler goes first. The quick read runs only
    on the AI page's first load (`firstLoad`: not on a reload, nor when a restart brings the tab back, which is a
    history load); U-1's and U0x0's own reports likewise.
  - **Google's "unusual traffic" check:** a `/sorry/` page or 429 stops all of that page's fetches
    (`googleSaysWait`). On 2026-12-09 about 25 test searches in a row set it off for the whole home network (the
    owner's phone too). Test with single searches a minute or more apart; never batch-probe Google. On 2026-12-10,
    about 12 searches in 35 minutes already got "Verifying your request" answers to `/goto` lookups (twice): keep
    test searches 5+ minutes apart, and test page reading on saved pages instead (above). Once Google answers a
    lookup with that check, the add-on's background page asks about no links for 5 minutes (30 after a `/sorry/` page
    or 429), for every page at once (`background.js pauseUntil`); the windows' own Google pages stand in meanwhile.
    Lookups also take turns, 0.4–0.7 s apart (`inTurn`): an AI answer's source cards had all been looked up at once (9
    in a second or two), a burst that looks automated. The search's own first results (`followGoto`, urgent) go ahead
    of the cards. A search makes about 9–11 lookups; each is logged ("Foundry link lookup N", tag WebExtensions).

## Decision log (confirmed by the owner; don't regress)

Oldest first.

1. **Basics:**
   - The toolbar is at the bottom by default.
   - A sideways swipe on the address bar means back or forward, not switching tabs.
   - A swipe up shows the tabs, and up plus sideways changes tab.
   - No Firefox branding: use "Foundry".
2. **Feel of the tab gesture:** it should feel like Android's recent apps with gesture navigation. The card shrinks
   under the thumb, and lifting high gives a tab overview like Chrome's.
3. **Basic feel:**
   - Momentum matters: a flick released early still counts.
   - No white pages.
   - Thresholds are in dp, like Android's, with some room before "up" starts.
   - Back and forward work like Safari on the Mac: the page follows the swipe and reveals the other page.
4. The sideways zone was narrowed to 20°.
5. **The visible limit:**
   - Wedges were tried and rejected ("the fade isn't hitting right").
   - Then an arc like cute anime eyes.
   - Now shaded eyebrows: the dark brow's top edge is the limit, with a lighter shade under it.
   - The limit must match the drawing exactly.
6. The address bar is taller: its top is level with the keyboard's space bar.
7. A flatter, hand-drawn brow shape was tried. The owner preferred the arch: keep the arch and keep the sizes.
8. **Brow feedback:**
   - Back and forward fill gradually like a loading bar, tied to the drag distance.
   - Changing tab lights up that side.
   - The colour must shift gradually from both brows to one side.
9. Back lights the **left** brow. The owner said the right brow glowing during back was wrong. Tabs follow the same
   destination rule; the owner has yet to confirm that.
10. The tab card must not leave the screen when dragged up. Releasing into tab view animates the card into its place
    there, like Chrome.
11. **Results screen layout (2026-11-20):** it is a tab group of the best options for a search, in priority order.
    Priority 1 is the big square card at the bottom, 2 the upper-left and 3 the upper-right portrait cards; swiping
    left shows the next three. Swipes must not be over-sensitive: one page per swipe. Motivation: the sources in
    Google's AI answers beat Google's ranked results. **Superseded by 12.**
12. **Results as a tab group (2026-11-20):** a search is a group in the tabs view; its Group view is the default view
    for a search. Lower row L0 = Google AI Mode, L1 = main source, then cited videos/images, then Claude, then
    ChatGPT; upper row U0 = Google results, U1… = other cited sources. Opens with U1, U2 and L1 visible; U0 and L0 one
    swipe back. AI windows only ask when the user taps Ask.
13. **Gestures inside the Group view (2026-11-20):** inside a window the page only scrolls up and down. Left and right
    always move between windows in that row, never scroll the page. Every window in a row must be reachable.
14. **Group view look (2026-11-20):** like a tab-group view, not a web page: the tray's colours (and dark theme), cards
    with rounded corners, shadows and spacing.
15. **Group view is a panel over Overview (2026-11-20),** like Chrome's tab groups: Overview stays visible, dimmed,
    around it; tapping outside closes it. No group header (it wasted space).
16. **Edge to edge (2026-12-10, owner's sketch):** windows extend as far as they can; the rows' dots and the search
    box lie over the windows instead of outside them.
17. **U0 turns up and down (2026-12-12):** in the Group view U0's pictures and videos are rows that turn up and down,
    their dots down a vertical line on the right edge, so a sideways swipe anywhere on U0 moves the U row (no more
    mis-swipes towards U-1). U0x0 can't be scrolled there; in U0's own view the rows and dots stay sideways, where
    U0x0 (above all U0u0, Google Images' reading view) can be scrolled.

## Lessons (bugs we have hit)

- `Store.flowScoped(owner)` returns a scope that **you** must cancel; it is not tied to the lifecycle. Use
  `viewLifecycleOwner.lifecycleScope.launch { repeatOnLifecycle(STARTED) { store.flow()... } }`.
- Never touch `binding` after a suspension point: `BaseBrowserFragment._binding` is set to null in `onDestroyView`. This
  crashed the app on every switch to a homepage tab.
- Selecting an `about:home` tab makes `BrowserFragment` navigate to `HomeFragment`, which destroys its views almost at
  once.
- Capturing a hidden or zero-size GeckoView can fail. Only capture views that are attached, shown and have a size.
- Debug builds run StrictMode with "penalty death" until the first fragment resumes, so main-thread disk I/O during
  startup kills the app ("Foundry needs to restart" on every launch). Even `context.filesDir` counts: it checks that
  the directory exists. Do the I/O on `Dispatchers.IO`, or wrap it in `StrictMode.allowThreadDiskWrites()` or
  `components.strictMode.allowViolation`. This covers `HomeActivity.onCreate`/`onResume` and `FenixApplication`.
- `Animator.cancel()` also runs `doOnEnd` callbacks, so guard end actions.
- A new debug key on every CI run made phones reject updates with "package appears to be invalid". The committed
  keystore fixed this.
- `git diff` ignores untracked files. This no longer matters for patches, because new files live in `android/src/`.
- The release asset can lag behind the push, so always check `Last-Modified`.
- **Live pages inside Compose:** a GeckoView in an `AndroidView` can ask its parents not to intercept touches, and then
  Compose never sees the drag. Catch drags at the View level around the page (`SidewaysSwipeFrame`) as well.
- Removing an `AndroidView` with a live page in the middle of a pager swipe crashed Compose ("LayoutNode should be
  attached to an owner"). Once a window's page has started, keep it; hand a page over by calling `release()` on the
  view instead of removing views.
- A GeckoSession can be shown by only one view at a time (`Display already acquired`). Release before another screen
  shows the same tab; when coming back, wait a moment (`PAGE_HANDOVER_DELAY_MS`).
- **Built-in web extensions** are only reinstalled when their manifest `version` changes. Bump it on every change to
  `assets/extensions/foundry`, or the old script keeps running.
- YouTube's `www` address redirects to `m.` on phones, and Fenix's "open in the YouTube app?" check stops that redirect
  in a tab that isn't selected. Load `m.youtube.com` directly.
- **Tabs come back after start-up** (`BrowserState.restoreComplete`). Before that, a remembered tab id isn't in the
  store: never treat it as closed or open a replacement (this showed the same AI Mode page in two windows, 8600b12).
- **Private browsing blocks screenshots** (FLAG_SECURE): a black `screencap` with a live status bar means Foundry is
  in private mode; switch back with the mask button.
- **Two handlers, one swipe:** over a live page both the row's Compose gesture and `SidewaysSwipeFrame` see a
  sideways swipe. `FoundryRowDrag` takes one owner per swipe; without that the row moved twice as far or snapped back.
- **Pages never see a still press (2026-12-12):** `SidewaysSwipeFrame` keeps the finger-down from the page until the
  finger moves, then passes it on with the move. A tap or long press on a window never reaches the page: Gecko's own
  long press selected a word under Foundry's menu (critique F5), as the frame's cancel could arrive after it. The frame
  claims the touch itself on finger-down (`requestDisallowInterceptTouchEvent`), as the page view used to; without
  that, up-and-down drags on U0 stopped turning its rows.
- **Testing on the emulator:** it is slow, so adb taps and swipes can land on a screen that hasn't appeared yet (a
  swipe in Overview dragged tabs into a new group; a tap may have hit "Close all tabs"). Screenshot before every
  gesture, use swipes of 800 ms, and wait for the keyboard (`dumpsys input_method | grep mInputShown=true`) before
  typing.

- **Page scripts that stop early can't use later constants.** `aimode.js` returns early on several kinds of page
  (Google Images, `udm=14`, U1's answer page); a `const` declared further down is never set there, and any function
  using it throws (twice on 2026-12-09: `NOT_RESULTS`, `NOT_AN_ANSWER`). Use a function, or declare it at the top.

## Working with the owner

- **Who does what (owner's decision, 2026-12-13; replaces the 11-28 split):** see `.claude/agents/TEAM.md`. The
  **main session** builds the browser one step at a time and owns the emulator. **Founder** = competitor analysis and
  market research (Notion). **UX/UI consultant** = mock-ups, dots options, mood board. **Speed lab** = experiments
  toward instant results, handed off in `docs/design/speed-lab.md`. **Code auditor** = findings in `docs/audit/`.
- **Phone:** still the real test. Run `phone-connect` after each build; if it fails, keep working on the emulator and
  retry on the next build, rather than stopping to wait for the port (owner, 2026-12-13).
- **Telegram group "FOUNDRY TEAM UPDATES"** (bot @Foundry_liason_bot): short updates and questions to the owner with
  `~/dev-tools/bin/team-msg "<Agent>" "<text>"`; read replies with `~/dev-tools/bin/team-inbox` at the start of each
  step. Token in `~/dev-tools/secrets/`, never in the repo.
- **Keep Notion in sync with the work, always.** The owner's Notion page "Foundry browser" (use the Notion connector)
  is the shared vision board. Claude may edit it freely: add, change or remove features, and add screenshots and
  inspiration. Whenever work happens, update it in the same session so it matches reality:
  - **Feature list:** set each feature's **Status** (Idea → Next → Building → Testing → Shipped) as work moves. Add new
    ideas, planned work and future features as rows straight away, even if they are only an idea.
  - **Feature pages:** describe what was built or planned in plain words, add emulator screenshots of new UI, and list
    open questions for the owner as checkboxes.
  - **"Claude's notes" page:** keep the roadmap and decisions current, and add a dated line to the progress log at the
    end of each session.
  - When this file's "Where things stand", "Next up" or decision log changes, make the matching change in Notion.
- The owner tests on an Android phone (a Nothing Phone 2) with dark theme and gesture navigation, and replies with
  screenshots, often drawn on. They don't use GitHub's interface, so always give plain instructions.
  - **In cloud sessions:** give the direct nightly APK link.
  - **On the owner's Mac:** install straight onto the emulator or phone (see "Local builds on the owner's Mac"), and
    send emulator screenshots.
- Keep replies simple and direct. On the Mac, keep the project memory's `work-log.md` up to date: add a short dated
  entry after each piece of work.
- After pushing an Android change:
  - Say what changed in plain words.
  - Once CI finishes, follow up with the link, after checking the asset was updated.
- For visual changes, send a small to-scale SVG preview while the build runs. The owner has found these useful.
- If the app crashes, ask the owner to reopen Foundry, tap **Copy** in the "Foundry closed unexpectedly" box and paste
  the text.
- Ask before changing direction on something big. Small tuning of constants can go ahead directly. Describe new values
  in screen terms ("about a third of the screen width").

## Next up (the owner's list)

- **Group view polish** (spec: `docs/design/service-tabs.md`):
  - The owner tests it on the phone (logged in to Claude and ChatGPT).
  - Done 2026-11-28 (fc788b5, 96ecfa8, c32a845, 4acb23b): Back from a Page returns to the Group view; search groups
    follow Fenix's native groups and empty ones are deleted; animated close plus predictive back; page previews in
    Overview's group cards. Waiting for QA.
  - Done 2026-12-01: snapping rows without peeks, page dots, positions kept for good, L row opens on L0, reader mode
    in windows. Waiting for QA.
  - AI Mode's source format is unchanged (2026-12-02: 16 sources read for a test search), but on the slow emulator
    the answer can take ~3 minutes, long after the 45 s give-up; late sources still join. U1 now says "No sources
    yet" (e640754). One tab is never shown in two windows (8600b12).
  - Overview's card shows the first four tabs; the AI Mode tab (L0) has no preview until L0 is shown once.
  - A follow-up typed in an AI window goes to that AI only.
  - Closing could shrink into the group's own card in Overview (needs the card's position from Fenix's tray).
- **Two menus**, whose positions may change:
  - `>`: profile, saved and active tabs, reading lists.
  - `⋮`: a traditional browser menu.
  - **Proposal (Founder, 2026-12-02, needs the owner's OK before building):** the home screen already shows a `<` mask
    button (private browsing) top left and a `>` reading-list button top right. Make `>` the "my stuff" sheet: a
    bottom sheet (thumb reach) with the profile/account row, then Saved (bookmarks), Active (open tabs and groups,
    jumping to Overview), Reading list, History. Keep `⋮` on the toolbar as Fenix's own menu, trimmed of items that
    move into `>`. Open questions: should `>` also show on Pages (not only home)? Should the profile be a Foundry
    account or Firefox Sync? Nothing is built yet.
  - **Closing into the group's card** (instead of shrink-and-fade): needs the card's position from Fenix's tray
    (a small patch to read it). Worth doing after the owner's phone test of the current animation.
- Result priority using a small ML model (SLM) for ranking.
- **Later:**
  - Asking several AIs at once.
  - Rebranding the other languages.
  - An icon picker.

## Desktop prototype (Electron)

Run `npm install && npm start`, and `npm test` for the `node:test` suites. `README.md` covers the architecture and the
extension points: search providers live in `src/search/providers`, and internal pages use `founder://`. It is not being
developed right now.
