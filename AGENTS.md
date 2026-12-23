# AGENTS.md

Guidance for AI coding agents working on the Escalar Alcoià i Comtat app, a climbing guide built with
Kotlin Multiplatform and Compose Multiplatform. It targets Android, iOS, Desktop (JVM) and Web (Wasm).

## Repositories

- **GitHub is the only repository:** https://github.com/Escalar-Alcoia-i-Comtat/App (git remote `origin`). The project
  moved to Codeberg for a short time, and came back because Codeberg doesn't accept AI-assisted contributions.
- The default branch is `master`.
- Work on a branch, push it to `origin`, and open the pull request from it.

## Common module

Code shared with the backend lives in the [Common](https://github.com/Escalar-Alcoia-i-Comtat/Common) repository,
included as a git submodule in `common/`. Its sources are compiled as part of `commonMain` (see
`composeApp/build.gradle.kts`), so its classes, in the `org.escalaralcoiaicomtat.common` package, are used like any other.

- Clone with `git clone --recurse-submodules`, or run `git submodule update --init` in an existing clone.
- Put code there when both the app and the backend need it, instead of copying it. Its README has the rules: only the
  standard library and kotlinx.serialization, and backwards-compatible changes to serialized classes.
- Changes to it are committed and pushed in the Common repository first, then the submodule is updated here.

## Modules

| Module        | Plugin                                     | Purpose                                                                                 |
|---------------|--------------------------------------------|-----------------------------------------------------------------------------------------|
| `:composeApp` | `com.android.kotlin.multiplatform.library` | All shared and platform code, including the Android `MainActivity`, `App` and workers.   |
| `:android`    | `com.android.application`                  | Config only: app manifest attributes, launcher icons, signing, versioning, GMS, Sentry.  |
| `iosApp/`     | Xcode project                              | Swift entry point for iOS. It consumes the `ComposeApp` framework from `:composeApp`.    |

Keep `:android` free of Kotlin sources. New Android code goes in `composeApp/src/androidMain`.

Namespaces:
- The `:composeApp` Android library namespace is `org.escalaralcoiaicomtat.app`, so Android resources are accessed
  through `org.escalaralcoiaicomtat.app.R`.
- The `:android` namespace and applicationId are `org.escalaralcoiaicomtat.android`.
- Kotlin packages are `org.escalaralcoiaicomtat.app.*` for shared code and `org.escalaralcoiaicomtat.android.*` for
  Android entry points (`App`, `MainActivity`, workers, push service).

## Source sets

`kotlin.mpp.applyDefaultHierarchyTemplate=false`, so the hierarchy is declared by hand in
`composeApp/build.gradle.kts`:

```
commonMain
├── platformMain        (Room database, bundled SQLite) — everything except Web
│   ├── jvmMain         Android + Desktop
│   └── mobileMain      Android + iOS
└── largeFormatMain     (MapCompose, Ksoup) — Desktop + Web

androidMain  → mobileMain, jvmMain
iosMain      → mobileMain            (iosArm64Main, iosSimulatorArm64Main)
desktopMain  → jvmMain, largeFormatMain
wasmJsMain   → largeFormatMain
```

Put code in the most specific shared source set that has what it needs. Platform differences use
`expect`/`actual`, which is enabled with `-Xexpect-actual-classes`. Most `expect` declarations live in
`commonMain/.../app/platform` and `commonMain/.../app/ui/platform`.

Tests:
- `commonTest` holds shared tests. They run through `PlatformTestSuite`, an `expect` class that each platform
  implements to set up storage and the database.
- `androidHostTest` runs Android tests on the JVM (host tests).
- `androidDeviceTest` runs instrumented tests. It uses its own `instrumentedTest` source set tree, so `commonTest`
  doesn't run on devices.
- `iosTest`, `desktopTest` and `wasmJsTest` are the other platform test sets.

## Main packages (`composeApp/src/commonMain/kotlin/org/escalaralcoiaicomtat/app`)

- `AppRoot.kt`: the root composable, shared by every platform.
- `data`: the domain model and its serialization (areas, zones, sectors, paths).
- `database`: the Room database (`AppDatabase`). Schemas are exported to `composeApp/schemas`, and must be
  committed whenever the database changes.
- `network`, `sync`, `cache`: the API client (Ktor), data synchronization and file caching.
- `ui`: screens, navigation, theme and reusable components.
- `maps`, `search`, `utils`, `exception`.

## Resources and translations

- Shared strings live in `composeApp/src/commonMain/composeResources/values/strings.xml`, accessed as `Res.string.*`.
  English is the source language. Translations (`values-ca`, `values-es`, `values-fr`, `values-uk`) are managed
  on [Weblate](https://hosted.weblate.org/engage/escalar-alcoia-i-comtat/). Only edit the English file by hand.
- Android-only resources (`R.*`) live in `composeApp/src/androidMain/res`. Launcher icons live in
  `android/src/main/res`.

## Configuration and secrets

- `version.properties` holds `VERSION_NAME` and `VERSION_CODE`. CI updates it and commits "Updated Version";
  don't edit it by hand.
- `local.properties` (gitignored) must define `SENTRY_DSN`, `MAPS_API_KEY` and `MAPBOX_ACCESS_TOKEN`.
- `android/google-services.json` (gitignored) is required to build the Android app. Without it,
  `processDebugGoogleServices` fails.
- BuildKonfig generates the `build.BuildKonfig` object (base URL, tokens, version, build date).

## Topos (route drawings as data)

A sector's route drawing can be stored as data (a *topo*) instead of a flat image. The format is
`org.escalaralcoiaicomtat.common.topo.Topo`, from the Common module (see below), so the app and the backend use the
same definition:

- a graph of nodes (starts, anchors, belays, junctions) joined by edges (cubic Béziers, solid or dashed), with
  routes as ordered lists of edges, plus bolts, free labels and a copyright corner;
- coordinates normalized to the topo's background image (0..1, `y` going down);
- colours, route numbers and grades aren't stored: they come from each route's data. Neither is the copyright's text,
  only its corner: the server writes "© Àlex Mora, Escalar Alcoià i Comtat <year>" with the year the image is rendered.

When a sector has a topo, **the server renders the sector's image from it**, so clients keep showing a normal image and
nothing else in the app needs to know about topos. Route texts use free replacements of the Illustrator fonts
(Candara: Source Sans 3, Eras Medium ITC: Signika, Segoe UI: Work Sans).

Topos are imported from the original Illustrator files, in the **desktop app only** (`desktopMain/.../topo`):
- `topo/importer`: reads the PDF part of `.ai` files with PDFBox (`AiDocument`), suggests the topo from the drawing
  inside the photo (`TopoSuggester`), holds the admin's corrections (`ImportSession`), and renders the background
  without what the topo draws (`BackgroundBaker`).
- The import screen (`ui/platform/TopoImport.desktop.kt`, `topo/ui/TopoImportModel.kt`) opens from the sector editor,
  and saves with `AdminBackend.patchTopo`.
- `.ai` files saved without "Create PDF Compatible File" can't be read and must be re-saved from Illustrator.
- Route numbers and grades are placed where they are in the drawing, or, with automatic positions, left out of the topo
  so the server places them (grade at the middle of the line, number below its start).

To try the importer and the server's renderer from the command line:

```shell
./gradlew :composeApp:importTopo -Pai=<file.ai or directory> -Pout=<directory> [-Pimages=false] [-Ppositions=automatic]
# then, in the backend repository:
./gradlew renderTopo -Pdir=<directory>/<file name>
```

## Build commands

Dependency versions are in `gradle/libs.versions.toml`. The Gradle daemon runs on JDK 21
(`gradle/gradle-daemon-jvm.properties`).

```shell
./gradlew :android:assembleDebug                                 # Android debug APK
./gradlew :android:bundleRelease :android:assembleRelease        # Android release AAB and APK (needs signing env vars)
./gradlew :composeApp:run                                        # Run the desktop app
./gradlew :composeApp:packageReleaseDistributionForCurrentOS     # Desktop installer for the current OS
./gradlew :composeApp:wasmJsBrowserDevelopmentRun                # Run the web app in a browser
./gradlew :composeApp:wasmJsBrowserDistribution                  # Production web build
./gradlew check                                                  # All tests
./gradlew :composeApp:testAndroidHostTest                        # Android host tests only
./gradlew :composeApp:desktopTest                                # Desktop tests only
```

There is no `iosX64` (Intel simulator) target: Compose Multiplatform and other libraries no longer publish it.

## CI (GitHub Actions)

| Workflow                       | Trigger                         | What it does                                                   |
|--------------------------------|---------------------------------|----------------------------------------------------------------|
| `test.yml`                     | Pull requests                   | `./gradlew check` on Linux, macOS and Windows                  |
| `android-internal-release.yml` | Push to `master` (app changes)  | Bumps the version code, then uploads an AAB to Play's internal track |
| `build-docker.yml`             | Push to `master` (web changes)  | Builds the Wasm app and pushes the `development` Docker image  |
| `build-ios.yml`                | Push to `master` (app changes)  | Builds, signs and uploads the iOS app to TestFlight            |
| `release.yml`                  | Release published               | Bumps versions, builds Android, desktop and web, and publishes them |

Shared setup is the composite action `.github/actions/job-set-up`, which checks out the submodules. Jobs that don't use
it must check out with `submodules: recursive`. `iosApp/ci_scripts` holds Xcode Cloud scripts.

## Deployment

- Web: `Dockerfile` builds the Wasm distribution and serves it with Apache httpd (`httpd.conf`).
  `external.Dockerfile` and `standalone.Dockerfile` package an already-built distribution. `compose.yml` runs
  the published image `arnyminerz/escalaralcoiaicomtat-web`.
- Android: Google Play (`org.escalaralcoiaicomtat.android`).
- Desktop: `.deb` attached to GitHub releases.
