# AME-000 Genesis evidence

Status: **BLOCKED** at the original build gate. Source inspection and import are complete. No Ame identity changes have been made.

## Hosted CI recovery

The root workflow `.github/workflows/ame-genesis-ci.yml` adapts the imported upstream Android CI to `upstream/opendroid/`. It defines separate debug/unit, lint, API 26/36 emulator and unsigned release compilation jobs. It checks the pinned source tree, prints runner and SDK preflight data, installs official SDK Platform 36 and Build Tools 36.0.0, and uploads available debug APK receipts and test reports. Actions are pinned to resolved commits, cache writes are disabled, and no release signing credentials are passed. This workflow is **configured, not yet a passing build**. Its run evidence and URLs must be added here after GitHub Actions executes.

Initial hosted [push run 49640310880](https://github.com/Z-A-R-R-O/ame-andriod/actions/runs/49640310880) failed its debug preflight. The Gradle setup action reported that `build-root-directory` is an unsupported input. Checkout also needed full history for the pinned source tree check. Commit `3325fdb` removes that input and fetches full history. Corrected [push run 49640454940](https://github.com/Z-A-R-R-O/ame-andriod/actions/runs/49640454940) and [PR run 49640469500](https://github.com/Z-A-R-R-O/ame-andriod/actions/runs/49640469500) were pending at the last check. Their build, test and emulator outcomes remain unverified.

### Completed hosted runs

At commit `650a089`, [run 49641009128](https://github.com/Z-A-R-R-O/ame-andriod/actions/runs/49641009128) completed with debug/unit failure, lint pass, unsigned release compilation pass and cancelled API 26/36 emulator jobs. Independently recovered test evidence reports 1,484 unit tests completed and one failure in `AutoReplySettingsScreenTest`, at line 149. The combined debug/test step prevented the APK receipt from running.

At commit `6c7804d`, [run 49693412145](https://github.com/Z-A-R-R-O/ame-andriod/actions/runs/49693412145) completed with original debug assembly and APK receipt steps passing, API 26 and API 36 emulator jobs passing, and unsigned release compilation passing. Unit tests and the repeated `AutoReplySettingsScreenTest` job failed. Lint failed on this run before a lint report was uploaded. Detailed logs and artifact downloads returned HTTP 403 from GitHub's result storage, including on an escalated retry. Exact test counts, the per-attempt reproduction results, APK metadata, signing fingerprint and SHA-256 remain unverified by this agent. The archived artifact is an unqualified original OpenDroid debug baseline, not an Ame release. A debug build may conflict with an installed official OpenDroid package because its signing certificate can differ.

The test source at `app/src/test/java/com/opendroid/ai/ui/screens/AutoReplySettingsScreenTest.kt` checks that clearing a popped ViewModel persists a pending debounced edit. `AutoReplyViewModel.kt` flushes from `onCleared()` into an independent IO coroutine scope; `SettingsRepository.kt` persists through DataStore. This suggests a lifecycle scheduling or persistence race, but the exact failure mechanism is unresolved. Local reproduction was blocked by DNS failure for `services.gradle.org`, including on an escalated retry. No upstream application files have been changed. CI annotations were added to expose future test totals, failing testcase messages, APK receipt fields and lint diagnostics through the accessible check API.

At commit `e570163`, [run 49696231248](https://github.com/Z-A-R-R-O/ame-andriod/actions/runs/49696231248) reported 1,484 unit tests, one failure, zero errors and zero skips. The failing case was the backgrounding edit test in `AutoReplySettingsScreenTest`. Its three targeted repetitions reported 5 tests with 2, 3 and 0 failures respectively. This confirms intermittent pending-edit persistence failures across multiple lifecycle paths. Lint, unsigned release compilation and API 26 emulator jobs passed. API 36 failed in the emulator runner, with subsequent diagnostic steps skipped, so its cause remains unclassified.

The original OpenDroid debug APK receipt from that run identifies package `com.opendroid.aiagent`, version name `1.0.9`, version code `10`, minimum SDK 26 and target SDK 36. SHA-256 is `ee8cb44a13534a7644d8017c570ef70d48175117da9b67752549c0cc29e378e5`. Debug signing certificate SHA-256 is `be8ca5923ffd117ea3db6b2c4e3a325490e225e74707e5af05cc7ffe7312f6c8`. The artifact remains an **unqualified original OpenDroid debug build** because unit tests failed. It is not an Ame application or release.

### Attempted deviation and result

Commit `dca020f` tried starting `AutoReplyViewModel.writePendingConfig()` with `CoroutineStart.UNDISPATCHED` to reduce the interval before the persistence coroutine begins. [Run 49698273412](https://github.com/Z-A-R-R-O/ame-andriod/actions/runs/49698273412) showed it did not resolve the failure. The three targeted repetitions had 1, 1 and 2 failures among five tests each. The full unit suite ran 1,484 tests with two failures, both in `AutoReplySettingsScreenTest`. Lint, unsigned release compilation and API 26 emulator passed. API 36 failed in the emulator runner, with its later diagnostic steps skipped. The ineffective source change was reverted in the following commit, restoring exact source-tree equality to the selected OpenDroid commit. The underlying lifecycle persistence issue remains unresolved.

### Restored upstream qualification and G0 decision

[Run 49700863694](https://github.com/Z-A-R-R-O/ame-andriod/actions/runs/49700863694) at commit `9b1c5e0` verified the restored original source tree. Its tree hash `4a3c91e0d9770c28036a52c192c97f72fd11d8ab` equals the tree hash of pinned OpenDroid commit `d2e5f32c82243b371c0cd6aafdb3a860b50e8f67`. Debug assembly and APK receipt, lint, unsigned release compilation and API 26 emulator jobs passed. The full unit suite ran **1,484 tests, 2 failures, 0 errors, 0 skipped**. Both failures were in `AutoReplySettingsScreenTest`, for clearing a popped ViewModel and flushing a debounced edit. The three targeted repetitions had 0, 2 and 3 failures among five tests each. API 36 emulator qualification failed because GitHub reported that the hosted runner lost communication with the server; no application crash or instrumentation result can be inferred from that job.

The original OpenDroid debug APK receipt for this run reports package `com.opendroid.aiagent`, version `1.0.9` (`10`), minimum SDK 26, target SDK 36 and SHA-256 `e84898bd974144864d6e5e932077868e5c36db73fda0bd2b516fd040eeb6e3f5`. Its debug signing certificate SHA-256 is `73a8abb4d01acc2fcc7f82e6fdcb2581b7a783def26f501402b6ece49304cd14`. Earlier hosted runs produced different debug signing fingerprints, as expected from runner-generated debug keys. This APK may conflict with an installed official OpenDroid application and must not be installed over one without a deliberate data and signing plan. GitHub reports the debug artifact uploaded, but downloading its blob from this environment returned HTTP 403. The checksum and metadata are verified from CI check annotations, while local artifact inspection remains unavailable.

**G0 status: BLOCKED.** The original source is pinned, compiles, produces a debug APK, passes lint and unsigned release compilation, and has an API 26 emulator pass. The reproducible unit-test failures and unqualified API 36 emulator run prevent the original baseline gate from passing. No independent Ame identity work or AME-001 implementation has begun. The next focused investigation is the `AutoReplyViewModel` persistence completion contract under lifecycle changes, with deterministic timing and DataStore failure diagnostics. Retry API 36 emulator qualification separately after checking hosted runner health and memory pressure. Keep the original source intact until a tested fix is justified.

### Direct GitHub diagnostic experiment (pending qualification)

The latest completed [run 49747567186](https://github.com/Z-A-R-R-O/ame-andriod/actions/runs/49747567186) on `4ac6a34` again passed lint, release compilation and API 26. Its full suite reported 1,484 tests completed, 2 failures, both AutoReply lifecycle persistence cases; each of the three targeted runs had 5 tests and 1 failure. The API 36 log ends with a hosted-runner shutdown during Gradle compilation while the emulator was running, not a demonstrated application crash. See [debug logs](https://github.com/Z-A-R-R-O/ame-andriod/actions/runs/49747567186/job/153250795719), [targeted logs](https://github.com/Z-A-R-R-O/ame-andriod/actions/runs/49747567186/job/153250795904), [API 36 logs](https://github.com/Z-A-R-R-O/ame-andriod/actions/runs/49747567186/job/153250795942). Another original run was still active at inspection.

The pinned test fixture creates a new temporary directory inside `produceFile`; [Android's PreferenceDataStoreFactory contract](https://developer.android.com/reference/androidx/datastore/preferences/core/PreferenceDataStoreFactory) requires that callback to return the same path each time. This is a confirmed fixture contract violation, not yet the confirmed cause of intermittent failures. The diagnostic job now verifies the original source tree and applies a minimal stable-path correction only in its disposable checkout using `.github/scripts/prepare-autoreply-fixture.py`. It retains all five tests, assertions and original timeouts, repeats the class three times, retains each attempt's XML, and runs the full candidate suite only if all repeats pass. The independent original debug/unit job remains unmodified and continues to test the exact pinned upstream tree. No production or committed upstream test files changed. A passing experiment does not retroactively qualify the original baseline; any adoption needs review and full qualification.

Emulator jobs now build app and instrumentation APKs before booting the emulator, stop Gradle before boot, limit Gradle workers, and record memory/storage. This reduces concurrent load; runner shutdown cause and API 36 qualification remain unverified. CI now uses the Genesis branch push trigger only (plus manual dispatch where available), ignores documentation-only pushes, and uses a new non-cancelling concurrency group to avoid restarting the existing run or duplicating future PR/push runs. No test result is claimed for these changes.

### Fixture experiment checkout correction

[Run 49755025293](https://github.com/Z-A-R-R-O/ame-andriod/actions/runs/49755025293) at `97af186` started; its [fixture experiment job](https://github.com/Z-A-R-R-O/ame-andriod/actions/runs/49755025293/job/153275593010) failed before applying the fixture or running tests because the shallow checkout did not contain the pinned upstream commit. This is a CI setup error, not evidence for or against the fixture hypothesis. The experiment now uses full history (matching the original debug job), verifies the exact upstream commit tree against the previously recorded tree SHA, and verifies the imported subtree matches it. The patch anchor was checked against the committed fixture before pushing. The active original qualification run is not intentionally cancelled; the existing non-cancelling concurrency policy remains. No application code changed and no corrected test result is claimed.

## Provenance and import

- Selected repository: `https://github.com/JMAN730/opendroid.git`, annotated tag `v1.0.9` (`11dd888d69e80e59a40a757af8ba07ddaa2c0fac`). Peeled source commit: `d2e5f32c82243b371c0cd6aafdb3a860b50e8f67`.
- Ame documentation commit `946d38f4095e78855cb5d973e5270243c5c80032` is merged in main commit `6c606d4`. The older OpenClaw repository was not imported.
- Original source is under `upstream/opendroid/`. Import commit `0cab8799bc405a27b22650368a46fde3a1f05f2e` has the Ame main commit and exact upstream commit as its two parents, retaining upstream history. The import used `git merge -s ours --no-commit --allow-unrelated-histories FETCH_HEAD`, `git read-tree --prefix=upstream/opendroid/ -u FETCH_HEAD`, then `git commit` because `git subtree` was unavailable.
- `upstream/opendroid/LICENSE` is Apache 2.0. No NOTICE file was found in the tracked upstream tree. Keep source notices and license on redistribution. Upstream assets and third-party model licenses need individual review before branded distribution.
- Sync strategy: fetch the official upstream remote, resolve a reviewed immutable tag, inspect differences, and import the selected commit into the same prefix with a history-preserving merge. Record each upstream SHA and deviations. Do not take changes from the older OpenClaw project by accident.

## Architecture and source audit

Paths below are relative to `upstream/opendroid/app/src/main/java/com/opendroid/ai/`. These are source findings, not device qualification. RETAIN means preserve for baseline, with the listed review still required.

| Subsystem and source | Observed implementation | Decision and limitation |
|---|---|---|
| Agent loop `core/agent/AgentLoop.kt` | Query submission, plan proposal and approval, execution, cancellation and state flow | RETAIN. Large coordinator needs parity and cancellation tests. |
| Planning `core/agent/PlanManager.kt`, `ActionSequenceExecutor.kt` | Plan handling and action sequencing | RETAIN. Check replanning and side effect receipts on device. |
| Intent `core/agent/IntentClassifier.kt` | Action detection and complexity scoring | ENHANCE. Heuristics require multilingual evaluation. |
| Actions `actions/`, `core/agent/ActionSchema.kt`, `core/agent/ActionRisk.kt` | Typed actions and risk classification | INVESTIGATE. Audit every external side effect and approval path. |
| Accessibility `accessibility/`, `OpenDroidAccessibilityService.kt` | App automation and screen node traversal | INVESTIGATE. Broad access and target drift carry high privacy and wrong-target risk. |
| Vision `core/agent/VisionEngine.kt` | Screen understanding integration | INVESTIGATE. Verify secure window behavior and explicit capture consent. |
| Providers `core/llm/LLMProviderFactory.kt`, `providers/` | Multiple cloud, LAN and local provider classes; configured fallback via `ProviderSelectionPolicy.kt` | RETAIN with contract tests. Provider capability and no-silent-cloud routing remain unverified. |
| Local model `providers/LiteRTLMProvider.kt`, `ModelManager.kt` | LiteRT-LM path | INVESTIGATE. Device RAM, model license and offline behavior untested. |
| Model downloads `ModelDownloadWorker.kt`, `ModelArtifactIntegrity.kt`, `OnDeviceModelRegistry.kt` | WorkManager downloads and size/hash verification against registry | RETAIN. Verify published hashes, storage failures and rollback. |
| Memory `core/memory/`, `data/repository/MemoryRepository.kt` | Working, episodic, semantic and procedural classes | ENHANCE. Consent, correction and deletion propagation need proof. |
| Database `data/db/OpenDroidDatabase.kt` | Room schema version 11 and explicit migrations | RETAIN. Run migration tests and inspect sensitive data at rest. |
| Voice `core/voice/SpeechRecognitionEngine.kt`, `WakeWordDetector.kt`, `TextToSpeechEngine.kt` | Android SpeechRecognizer for speech and repeated recognition for the OpenDroid wake phrase; Android TTS output | REPLACE wake path in AME-001 after baseline. Current wake path is not proven local or low power. ENHANCE STT/TTS after device tests. |
| Services `core/service/OpenDroidService.kt`, `BootReceiver.kt`, `OpenDroidNotificationListener.kt` | Foreground lifecycle, boot and notification hooks | INVESTIGATE. Android restrictions and user opt-in must be tested. |
| Habits `core/routine/HabitRoutineEngine.kt`, `data/db/entities/HabitEventEntity.kt` | Habit/routine storage and engine | INVESTIGATE. Consent and retention need review. |
| MCP `core/service/McpServer.kt`, `McpConnectionPool.kt` | MCP server and connection handling | INVESTIGATE. Endpoint authentication and tool scope need tests. |
| Credentials `core/security/ProviderCredentialStore.kt`, `KeystoreSecretStorage.kt` | Keystore-backed provider storage path | RETAIN. Migration and backup behavior need tests. |
| DI, UI, lifecycle `di/AppModule.kt`, `ui/`, `OpenDroidApp.kt`, `MainActivity.kt` | Hilt modules and Compose presentation | RETAIN through baseline. Redesign only after parity evidence. |

Existing test sources cover agent, security, voice, database, provider and accessibility paths under `app/src/test` and `app/src/androidTest`. They have not run here. The manifest has no VoiceInteractionService declaration.

## Dependencies, licenses and build inputs

The wrapper pins Gradle 9.7.0 with a SHA-256 distribution checksum. Root build pins Android Gradle Plugin 9.3.1, Kotlin 2.4.0, KSP 2.3.10 and Hilt 2.60.1. The app targets JDK 21, compile/target SDK 36, minimum SDK 26, and version 1.0.9. This corrects the older documentation's SDK 35 assumption. Repositories are Google Maven, Maven Central and JitPack. Main dependencies include Compose, Room, WorkManager, DataStore, Hilt, OkHttp, Retrofit, Shizuku, ML Kit GenAI and LiteRT-LM. Test dependencies include JUnit, Robolectric, AndroidX test and MockWebServer. `app/build.gradle` declares no project NDK/CMake build or ABI filter. Transitive native libraries and license obligations remain unverified because resolution did not start. No model artifact was downloaded.

## Security and permissions

`app/src/main/AndroidManifest.xml` requests microphone, camera, contacts, SMS, phone, calendar, fine/background location, overlay, package visibility, notification access, Accessibility binding, usage stats, boot and foreground service permissions, plus Shizuku access. These require a feature-by-feature least privilege review before Ame release. The baseline import keeps upstream declarations intact. No production signing key was generated or used. External sending, Accessibility automation, notification ingestion and model/provider fallback are priority tests. The wake implementation delegates recognition to Android's SpeechRecognizer, so local-only wake behavior is **unverified**.

## Build verification and artifact

The original local command from `/workspace/opendroid-source` was `GRADLE_USER_HOME=/workspace/.gradle-opendroid ./gradlew assembleDebug testDebugUnitTest --no-daemon`. Local JDK is OpenJDK 21.0.13. The default Gradle home was unwritable; the writable-home retry failed before Gradle started with `java.net.UnknownHostException: services.gradle.org`, including on an escalated retry. The targeted test command from the imported checkout hit the same DNS failure. Hosted CI results are recorded above. The wrapper checksum was not bypassed.

## Baseline regression matrix and performance

| Gate | Evidence | Status |
|---|---|---|
| Source provenance | Exact peeled tag and history-preserving import | VERIFIED |
| Debug build and APK | Hosted assembly and receipt steps passed; artifact fields inaccessible here | PARTIALLY VERIFIED |
| Unit and migration tests | 1,484 tests, one failure on prior run; current run also failed | BLOCKED |
| Lint | Passed on prior run, failed before report on current run | BLOCKED pending diagnosis |
| Emulator startup and instrumentation | API 26 and API 36 jobs passed on current run; detailed reports inaccessible here | PARTIALLY VERIFIED |
| Real provider and Galaxy S24 tests | No device/credentials in this task | PLANNED, 0 executed |
| Security permission audit | Manifest and selected source paths inspected | PARTIALLY VERIFIED |

No latency, RAM, battery, thermal, wake recall or false wake metrics were measured. Cloud build results would not qualify S24 power behavior. Proposed budgets remain in `docs/05-performance.md`.

## Risks and AME-001 handoff

Priority risks are broad Android permissions, cloud-capable SpeechRecognizer wake path, Accessibility side effects, provider fallback privacy, transitive/model licenses and the failing unit/lint jobs. Resolve the failing lifecycle test and lint result from accessible evidence, then capture APK SHA-256 and package metadata. Independent `com.zarro.ame` identity remains a separate reviewable change after the original baseline passes. AME-000 G0 remains **BLOCKED**.
