# AGENTS.md

Guidance for AI coding agents working on the Escalar Alcoià i Comtat app, a climbing guide built with
Kotlin Multiplatform and Compose Multiplatform. It targets Android, iOS, Desktop (JVM) and Web (Wasm).

## Repositories

- **Codeberg is the main repository:** https://codeberg.org/Escalar-Alcoia-i-Comtat/App (git remote `origin`).
  Open pull requests there, and push there first.
- **GitHub is a secondary backup:** https://github.com/Escalar-Alcoia-i-Comtat/App (git remote `github`).
  GitHub Actions is disabled on it. Keep its `master` in sync with Codeberg, but don't open PRs there.
- The default branch is `master`.
- Work on a regular branch, push it to `origin`, and open the pull request from that branch. Don't use Forgejo's
  AGit flow (`git push origin HEAD:refs/for/master`): it creates PRs that aren't backed by a branch, so later
  pushes to the branch don't reach the PR.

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

## CI (Forgejo Actions on Codeberg)

Workflows live in `.forgejo/workflows`, and Codeberg only reads that directory. Both runners are self-hosted by the
maintainer:

- **"Desktop"** (`runs-on: ubuntu-latest`): the maintainer's Linux PC (Ryzen 7, 32 GB). Every job runs in a throwaway
  Docker container (`catthehacker/ubuntu:act-22.04`) without access to the host's Docker daemon. It only picks up
  jobs while the PC is on, so jobs may wait in the queue. Its setup is documented in `~/forgejo-runner/README.md` on
  that PC.
- **"Mac Mini"** (`runs-on: macos` or `macos-arm64`): a self-hosted Mac mini (Apple Silicon) on the maintainer's
  local network, at `arnyminerz@192.168.1.122`. Jobs run directly on the host, not in containers. It's used for
  iOS builds and the desktop `.dmg`.

| Workflow                       | Trigger                         | What it does                                                            |
|--------------------------------|---------------------------------|-------------------------------------------------------------------------|
| `test.yml`                     | Pull requests                   | `./gradlew check`                                                       |
| `android-internal-release.yml` | Push to `master` (app changes)  | Bumps the version code and commits it, then uploads an AAB to Play's internal track |
| `build-docker.yml`             | Push to `master` (web changes)  | Builds the Wasm app and pushes the `development` Docker image           |
| `build-ios.yml`                | Push to `master` (app changes)  | Builds, signs and uploads the iOS app to TestFlight (Mac Mini)          |
| `release.yml`                  | Release published               | Bumps versions, then builds Android (Play production), the desktop `.deb` and `.dmg`, and the web image; attaches files to the release |

Windows installers aren't built: Compose Desktop can only package for the OS it runs on, and there is no Windows
runner.

When writing workflows for Codeberg:
- Short action references (`owner/action@v1`) resolve to the `https://data.forgejo.org` mirror, not GitHub.
  If the mirror doesn't have an action, use its full URL: `uses: https://github.com/owner/action@v1`.
- GitHub-only actions don't work, including ones that call the GitHub REST API for releases, labels or dependency
  review. For artifacts, `actions/upload-artifact` v4+ refuses to run outside GitHub; use
  `https://code.forgejo.org/forgejo/upload-artifact@v4`. Release files are uploaded with
  `scripts/upload-release-assets.sh`, which uses the Forgejo API.
- Shared setup (checkout, JDK, Gradle) is the composite action `.forgejo/actions/job-set-up`.
- The job image doesn't include Java or the Android SDK. The shared set-up action installs both (the SDK only on
  Linux) before Gradle runs, so use it in any job that runs Gradle.
- Jobs have no Docker daemon. Web images are built and pushed with crane through the `.forgejo/actions/publish-web-image`
  action (`scripts/build-web-image.sh`), which reproduces `external.Dockerfile` and `standalone.Dockerfile`. Keep them
  in sync if the Dockerfiles change.
- Codeberg's own hosted runners (`codeberg-tiny`/`-small`/`-medium`, at most 4 CPUs, 8 GB and 10 minutes) are too small
  for this project's Gradle builds, so they aren't used.
- Secrets must be defined in the Codeberg repository settings: `KEYSTORE_BASE64`, `KEYSTORE_ALIAS`,
  `KEYSTORE_ALIAS_PASSWORD`, `KEYSTORE_PASSWORD`, `GOOGLE_SERVICES_BASE64`, `LOCAL_PROPERTIES`,
  `PLAY_STORE_GOOGLE_CLOUD_JSON`, `DOCKER_HUB_USERNAME`, `DOCKER_HUB_PASSWORD`, `MAPS_API_KEY`
  and `SENTRY_DSN_PLATFORM`. The iOS workflow also needs `CERTIFICATES_P12`, `CERTIFICATES_PASSWORD`, `BUNDLE_ID`,
  `APPSTORE_ISSUER_ID`, `APPSTORE_KEY_ID`, `APPSTORE_PRIVATE_KEY`, `APPSTORE_TEAM_ID` and
  `DIST_PROVISIONING_PROFILE_NAME`. The signed and notarized `.dmg` needs `MACOS_CERTIFICATE_BASE64` (a base64
  `.p12` with the "Developer ID Application" certificate and key), `MACOS_CERTIFICATE_PASSWORD`,
  `NOTARIZATION_APPLE_ID` and `NOTARIZATION_PASSWORD` (an app-specific password for that Apple ID).
- macOS signing and notarization are configured in `composeApp/build.gradle.kts` from the `MACOS_SIGNING_IDENTITY`
  and `NOTARIZATION_*` environment variables. Without them, local builds are unsigned.

### Mac Mini runner

- It runs `forgejo-runner` in host mode. Everything is installed under `/Volumes/DevDisk/forgejo-runner` (the
  internal drive is small), and `/Volumes/DevDisk/forgejo-runner/README.md` on the Mac documents the setup,
  service management and updates.
- Jobs get `GRADLE_USER_HOME`, `KONAN_DATA_DIR`, `RUNNER_TOOL_CACHE` and `TMPDIR` pointing at the external disk. These
  caches persist between jobs, so there's no need to cache them with `actions/cache`.
- Only trigger macOS jobs from pushes to `master` or from releases, never from pull requests: jobs aren't isolated
  from the host.
- `actions/setup-python` doesn't work there (it expects GitHub's `/Users/runner` home). Use `python3` from `PATH`
  (Homebrew) and skip `setup-python` on macOS jobs. `actions/setup-java` works.
- macOS ships bash 3.2, so don't rely on bash 4 features like `shopt -s globstar` in steps that run on it.
- The same Mac also runs an unrelated GitHub Actions runner for another project.

`.github/` only holds `dependabot.yml`, which only has an effect on the GitHub backup. `iosApp/ci_scripts` holds
Xcode Cloud scripts.

## Deployment

- Web: `Dockerfile` builds the Wasm distribution and serves it with Apache httpd (`httpd.conf`).
  `external.Dockerfile` and `standalone.Dockerfile` package an already-built distribution. `compose.yml` runs
  the published image `arnyminerz/escalaralcoiaicomtat-web`.
- Android: Google Play (`org.escalaralcoiaicomtat.android`).
- Desktop: `.deb` attached to Codeberg releases.
