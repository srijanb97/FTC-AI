# Neo — Offline On-Device AI Assistant for Android

**Neo** *(formerly FTC-AI)* is an offline-first native Android AI assistant built with **Kotlin**, **Jetpack Compose (Material 3)**, and **Google LiteRT-LM (`0.21.0`)**. It downloads open-source models like **Gemma 4** and **Qwen 3 / Qwen 2.5 Coder** directly to device storage and runs them privately on-device — leveraging **Google Tensor G6 / G5 TPU/NPU acceleration on Pixel 11 / Pixel 10** (~40–45 tok/s on Gemma 4 E2B Tensor G6) while staying **100% compatible with all Play Store Android devices** via automatic GPU (OpenCL/Vulkan) → CPU (XNNPACK) fallback.

---

## Core Capabilities (`v2.0.0-beta.1` on `testing` · `v1.3.7` stable on `main`)

- **Low-RAM / Lite Mode (`≤6 GB` Phone Optimization)**: Automatically activates on phones with `<6.5 GB` RAM (configurable `Auto / On / Off` in Settings) — switches `AUTO` backend to CPU-first (XNNPACK) to avoid OpenCL shader memory spikes and SurfaceFlinger UI lag, lowers inference worker thread priority so scrolling/typing stays responsive, introduces a **`1K` (`1024`) adaptive context tier**, disables speculative decoding and skips MCP schema bloat on `<1B` models, caps default output length (`512` tokens) and web search depth (`3` sources), throttles live token UI updates (`65–110 ms`) + defers code syntax highlighting until streaming finishes, and implements `onTrimMemory` / `onLowMemory` idle auto-unload.
- **Ultra-Compact Verified Catalog Models**: Added three verified ungated Hugging Face `.litertlm` models prioritized at the top on `≤6 GB` phones — **SmolLM2 360M (Ultra-Light, 356 MB)**, **LFM2.5-VL 450M (Compact Vision, 398 MB)** bringing offline photo/camera AI to 4–6 GB phones, and **KLM 1.6 Chat (99M Micro, 106 MB)** — plus a **`Lite ≤4GB`** filter pill and clearer RAM compatibility badges in Models.
- **v2 Android Agent Actions & Daily Schedulers (`AndroidAgentActionTools`, `ScheduledTaskManager`, `ScheduledTaskWorker`)**: Dedicated toggleable built-in MCP server (**Neo Android Actions**) letting capable models (`Gemma 4`, `Qwen 2.5`) set Android Clock **Alarms** & **Timers** (`SET_ALARM`), launch **Maps & Navigation** (`geo:` / `google.navigation:`), pre-fill **Calendar Events**, and create/list/cancel recurring **Daily / Weekdays / Weekly / One-Time Scheduled Jobs** powered by Jetpack **WorkManager** (running background Neo Search briefings or reminders with tap-to-open notifications and a **Settings → Scheduled Jobs** manager).
- **Play Store Launch Ready**: Includes [PRIVACY_POLICY.md](PRIVACY_POLICY.md), [PLAY_STORE_LISTING.md](PLAY_STORE_LISTING.md), hardened R8/ProGuard rules, `keystore.properties` release signing support for `./gradlew bundleRelease`, and `512×512` icon + `1024×500` feature graphic in `play_store_assets/`.
- **Play Store Feedback & In-App Review (`FeedbackHelper`, `FeedbackBottomSheet`)**: Integrates the official **Google Play In-App Review API (`review-ktx:2.0.2`)** with respectful auto-prompting after 5+ completed replies (30-day cooldown) and Play Store listing fallback, plus a dedicated **Settings → Feedback & Reviews** section with categorized feedback (`Bug`, `Feature`, `Model / Speed`, `General`), opt-in anonymized device diagnostics (zero chat data), pre-filled GitHub issue submission, Email/Share sheet (`srijanb1997@gmail.com`), and 1-tap copy.
- **Universal Code Block Formatting & Syntax Highlighting (`CodeBlockFormatter`)**: Normalizes unfenced/malformed code outputs from small quantized models (e.g. `python printf("xyz")`, inline/single-line fences, missing-newline fences, `~~~` fences, standalone language labels) into Google-Docs/AI-style theme-aware code cards (soft slate `#F6F8FA` in light mode, obsidian `#0D1017` in dark mode) with language icon header, Copy pill, and fast single-pass syntax highlighting.
- **Native Offline LaTeX Math Rendering (`LatexMathRenderer`)**: Zero-WebView Jetpack Compose LaTeX AST parser & renderer for display equations (`$$...$$`, `\[...\]`) and inline math (`$...$`, `\(...\)`) with stacked fractions, crisp fraction bars, superscripts/subscripts, radicals, integrals, Greek letters, matrices, currency protection (`$100`), and clean Unicode copy output at 60fps during live streaming.
- **Adaptive Context Window Sizing (`AdaptiveContextPlanner`)**: Probes each `.litertlm` bundle's `ModelInfo.maxContextTokens()` and `isDynamicContext()` alongside live Android free RAM (`ActivityManager.MemoryInfo`) and workload demand. Starts lean (`1K`–`4K`) for fast loading, auto-expands upward (`1K → 2K` or `4K → 8K → 16K`) on dynamic models before ever compacting, steps down gracefully (`16K → 8K → 4K → 2K → 1K`) on memory limits, protects fixed AOT Tensor NPU graphs, scales Neo Search & PDF budgets proportionally, and shows live `tokens/window↗` status in the Chat header.
- **Neo Search (DonSeTch-Inspired Multi-Engine Search & Deep Reader)**: Zero-key parallel search fusion across **DuckDuckGo HTML Lite**, **Bing RSS**, **Wikivoyage**, **Wikipedia**, **StackOverflow**, **GitHub**, and live World News RSS (**BBC World**, **Al Jazeera**, **NPR**, **Google News**) merged via **Reciprocal Rank Fusion (RRF) + BM25+**. Includes `HtmlBlockExtractor` (section headings, lists, HTML tables, `<pre><code>`, JSON-LD + BM25+ passage focus), a 20-minute local LRU cache with per-host learning (`SearchHostMemory`), sandboxed off-screen `WebViewPageRenderer` for legitimate JS SPA shells (strictly skipping CAPTCHAs/bot walls/paywalls), clickable inline `[1]` `[2]` citations & links, and optional BYOK **Tavily**, **Brave Search**, and **SearXNG** keys in Settings.
- **Persistent In-Chat Memory & Local Memory Bank**: Warm KV-cache preservation across turns, SQLite conversation hydration across restarts/tab switches, always-on multimodal recent-photo recall & visual re-grounding across warm/compacted/expanded/retry turns (*"translate it again"*, *"in English"*, *"not proper, retry"*), and a local cross-chat **Memory Bank** (say *"Remember that..."* or manage saved facts in Settings).
- **Offline PDF & Document Reader (On-Device RAG)**: Attach `.pdf` (selectable text via Apache-2.0 `pdfbox-android` + scanned PDF fallback via Android `PdfRenderer` → Gemma 4 Vision), `.docx`, `.txt`, `.md`, `.csv`, `.json`, and code files from the `+` dropdown. Files stay attached across follow-up turns with offline BM25 page/section retrieval scaled to the active context window.
- **Multimodal Vision & Native Multilingual Voice**: Camera capture & gallery images for **Gemma 4 Vision** (`ImageDecoder` with EXIF orientation & crisp 1280px scaling), plus native in-app 16 kHz PCM WAV recording (`AudioRecord`) passed directly via `Content.AudioFile` + `audioBackend` so **Gemma 4** hears spoken native languages verbatim without Google Speech Services transliteration (auto-deleting temp WAVs after inference).
- **Native MCP (Model Context Protocol) Support**: Streamable HTTP JSON-RPC 2.0 + SSE client (`McpClient`) with `initialize`, `Mcp-Session-Id`, `tools/list`, `tools/call`, Bearer auth, and 1-tap presets (**DeepWiki**, **Context7 Docs**), plus built-in **Neo Device Tools** and **Neo Android Actions**. Master ON/OFF switch & server management live cleanly in **Settings → MCP Tools & Servers**.
- **Clean Streaming Output & Collapsible Thinking**: Real-time markdown symbol stripping (`**`, `#`, `##`, `###`, `---`) into clean formatted prose & code blocks, plus a collapsible **Thinking** accordion separating reasoning traces (`<|channel>thought...<channel|>`, `<think>...</think>`) from the final answer.
- **Resilient Background Model Downloads & Hugging Face Scanner**: `dataSync` Foreground Service (`ModelDownloadService`) with WakeLock, live notification progress + Pause action, HTTP `Range` resume/retry, curated Apache-2.0 catalog, local `.litertlm` import, and a Hugging Face repo `.litertlm` scanner.
- **Side-by-Side Model Arena (`Compare`) & Offline Tools (`Tools`)**: Head-to-head local model benchmarking (TTFT, tok/s, Coding Mode, winner voting), everyday & Coding Studio presets, and Android Split-Screen / Share Sheet (`ACTION_SEND`) / Text-Selection (`ACTION_PROCESS_TEXT`) integration.
- **Antigravity Typography, Neon Home & Onboarding**: Bundled **Google Sans Flex** & **Google Sans Code** (SIL OFL 1.1), pure-white light theme (`#FFFFFF`) & Antigravity obsidian dark theme (`#0A0C10`), animated Neon Neural Orb home screen & matching launcher icon, 4-screen swipeable **Welcome & Greener AI Tour**, and plain-English `?` **Settings Walkthrough**.

---

## Version History & Release Notes

### `v2.0.0-beta.1` (`versionCode 28` — `testing` branch) — Low-RAM (`<6 GB`) Performance Overhaul + v2 Android Agent Actions & Daily Schedulers
- **Low-RAM / Lite Mode (`Auto / On / Off`)**: Auto-enables on `<6.5 GB` RAM phones with CPU-first (XNNPACK) routing (`BackendSelector`), background inference thread priority (`Process.THREAD_PRIORITY_BACKGROUND`), `1K` (`1024`) adaptive context tier & grounding budgets, speculative decoding disabled, MCP schema auto-skip on `<1B` models/Low-RAM Mode, `512`-token default reply cap, and `ComponentCallbacks2.onTrimMemory` / `onLowMemory` idle auto-unload.
- **Smooth Streaming Pipeline (All Phones)**: Coalesced token UI flushes (`65 ms` normal / `110 ms` Low-RAM with instant first token), deferred code syntax highlighting until generation completes, and debounced `LazyColumn` auto-scroll.
- **Verified Ultra-Compact Models (`ModelCatalog`, `ModelsScreen`)**: Added ungated **SmolLM2 360M (356 MB)**, **LFM2.5-VL 450M Vision (398 MB)**, and **KLM 1.6 Chat 99M (106 MB)**, prioritized at the top on compact-RAM phones alongside a **`Lite ≤4GB`** filter pill and RAM compatibility badges.
- **v2 Android Agent Actions (`AndroidAgentActionTools`)**: Added built-in **Neo Android Actions** MCP server with 7 Play-Store-safe tools: `set_alarm`, `set_timer`, `open_maps`, `create_calendar_event`, `schedule_task`, `list_scheduled_tasks`, and `cancel_scheduled_task`.
- **WorkManager Daily AI Schedulers (`ScheduledTaskManager`, `ScheduledTaskWorker`, `SettingsScreen`)**: Schedule recurring Daily / Weekdays / Weekly / One-Time web briefings or reminders via AI chat or **Settings → Scheduled Jobs**, with tap-to-open notifications that jump directly into the generated briefing session.

### `v1.3.7` (`versionCode 27` — 2026-12-27) — Pixel 10a (Tensor G4) Hardware Detection Fix
- **Accurate SoC-First Tensor Detection (`DeviceHardwareProfile`)**: Prioritized `Build.SOC_MODEL` and exact device codenames (`stallion` / `Tensor G4` / `Pixel 10a`) over broad `"pixel 10"` model-name matching so **Pixel 10a** (Tensor G4 + Mali GPU) never surfaces incompatible AOT Tensor G5/G6 NPU bundles and instead recommends **Gemma 4 E2B (Universal)** on GPU/CPU, while keeping Pixel 10 (`frankel`, `blazer`, `mustang`, `rango`) and Pixel 11 (`cubs`, `grizzly`, `kodiak`, `yogi`) NPU detection exact.

### `v1.3.6` (`versionCode 26` — 2026-12-23) — Universal Code Block Formatting & Syntax Highlighting
- **Universal Code Fence & Naked-Code Normalizer (`CodeBlockNormalizer`)**: Automatically promotes unfenced or malformed code from small quantized models (like Qwen 3 0.6B outputting `python printf("xyz")`, single-line/mid-line fences, missing-newline fences, `~~~` fences, or standalone language label lines) into clean code cards with strict false-positive protection on normal prose.
- **Google-Docs / AI-Style Themed Code Cards & Syntax Highlighting (`CodeSyntaxHighlighter`, `CodeBlockCard`)**: Added light/dark theme-aware code surfaces (`#F6F8FA` with crisp border in light mode, `#0D1017` in dark mode), language icon header, Copy/Copied pill, and fast single-pass syntax coloring for keywords, strings, numbers, function calls, directives, and comments.

### `v1.3.5` (`versionCode 25` — 2026-12-23) — Android ICU Regex Hotfix for LaTeX Math Blocks
- **Fixed Startup Crash on Saved Math Chats (`LatexMathRenderer`)**: Replaced an Android-ICU-incompatible regex containing unescaped `}` in `unwrapAlignEnvironment` with pure Kotlin string matching, escaped `\{\}` in `MATH_SIGNAL_REGEX`, and added a defensive `runCatching` fallback in `MathBlockCard`.

### `v1.3.4` (`versionCode 24` — 2026-12-23) — Native Offline LaTeX Math Renderer
- **Display & Inline LaTeX Math Rendering (`LatexMathRenderer`, `MarkdownCodeText`)**: Added a zero-WebView Jetpack Compose LaTeX AST parser & renderer supporting `$$...$$`, `\[...\]`, `$...$`, and `\(...\)` — rendering real stacked fractions with crisp fraction bars, superscripts/subscripts (`x¹⁺¹`, `C₁`, `dx³`), radicals (`\sqrt`), integrals/summations (`∫`, `∑`, `∏`), Greek letters, accents (`\hat`, `\bar`, `\vec`), aligned multi-line equations, and matrices smoothly at 60fps during live streaming.
- **Currency Protection & Clean Copy**: Preserves literal prices like `$100` or `$5 and $10`, keeps LaTeX verbatim inside fenced code blocks, and converts equations to clean Unicode math when copied.

### `v1.3.3` (`versionCode 23` — 2026-12-19) — Reliable Multimodal Image Follow-Up Memory
- **Always Re-Ground Recent Images on Vision Follow-Ups**: Removed the `!wasSessionWarmBeforeLoad` gate that skipped re-attaching recent chat images during warm sessions, compaction, and adaptive context expansion — preventing small on-device VLMs (like Gemma 4 with 512-token local sliding-window attention) from losing visual context and asking for the source/image again.
- **Smarter Follow-Up & Retry Detection (`MemoryHelper`)**: Automatically recalls a photo shared in the immediately preceding turn (and up to 4 turns back for vision follow-ups) across phrasing like *"in English"*, *"not proper, try again"*, *"retry"*, and *"line by line"*, while respecting explicit topic switches (*"new topic"*, *"forget the image"*).
- **Safe Image KV-Slot Tracking & Retry Refresh (`LocalInferenceEngine`, `LocalSideViewModel`)**: Tracks per-conversation image counts against `MAX_IMAGES_PER_CONVERSATION` and refreshes the KV cache before retrying an image request so stale Turn-1 answers never anchor the model away from freshly re-reading the pixels, plus bumped attachment resolution to `1280px` (JPEG 92%) for sharper foreign-script OCR and translation.

### `v1.3.2` (`versionCode 22` — 2026-12-19) — Clickable Inline Citations & Web-Only Citations
- **Web-Only Citations**: Removed citation hints from offline base system prompts so `[1]` `[2]` citations appear **only** when Web Search (Neo Search) is turned ON.
- **Clickable Inline Citations, Markdown Links & URLs**: Upgraded `MarkdownCodeText` with Compose `LinkAnnotation.Url` so inline `[1]`, `[2]`, `[1, 2]` badges, markdown `[Title](https://...)` links, bare `https://...` URLs, and bottom `WebSourcesStrip` chips all open cleanly in the browser (`ACTION_VIEW` + `FLAG_ACTIVITY_NEW_TASK` + Android 11+ `<queries>` browser declaration).

### `v1.3.1` (`versionCode 21` — 2026-12-19) — Bug Fixes & Play Store Launch Prep
- **Fixed Leading `"Neo"` Reply Prefix**: Refined system persona wording (`InferenceTypes`, `LocalInferenceEngine`) and added `stripLeadingAssistantPrefix` so small models no longer prepend `"Neo"` or `"Neo:"` to every reply while keeping legitimate sentences intact.
- **Fixed Streaming Scroll Fighting**: Anchored Chat `LazyColumn` auto-scroll to a bottom spacer item instead of jumping to the top of tall streaming bubbles, paused auto-follow immediately when the user scrolls manually, and added a 1-tap jump-to-bottom button (`↓`).
- **Google Play Store Launch Packet**: Added `PRIVACY_POLICY.md`, `PLAY_STORE_LISTING.md`, R8/ProGuard rules for PDFBox/Gson/Play Review, `keystore.properties` release signing configuration, and pixel-exact `512×512` icon & `1024×500` feature graphic in `play_store_assets/`.

### `v1.3.0` (`versionCode 20` — 2026-12-19) — Final Release Rebrand: **Neo**
- **Official App Name: Neo**: Rebranded the entire app identity to **Neo** across the Android launcher (`strings.xml`), Share & Process-Text menus (`Ask Neo`), animated Neon Home wordmark, 4-screen Welcome Tour, system assistant identity (`You are Neo...`), **Neo Search**, **Neo Device Tools** (MCP), **Neo Companion**, background download notifications, Settings Walkthrough, and Play Store Feedback & Reviews sheet (preserving `applicationId = "com.localside.ai"` for seamless upgrades).

### `v1.2.2` (`versionCode 19` — 2026-12-19)
- **Play Store Feedback & In-App Review Integration**:
  - Integrated Google Play In-App Review API (`com.google.android.play:review-ktx:2.0.2`) via `FeedbackHelper` so Play Store users can rate & review FTC-AI natively inside the app, with automatic Play Store listing fallback (`market://details?id=com.localside.ai` → Play Store web URL).
  - Added respectful, privacy-first automatic review prompting in `MainActivity` + `LocalSideViewModel` (waits until at least 5 completed AI replies with a 30-day cooldown, never interrupting active chat).
  - Added `FeedbackBottomSheet` and **Settings → Feedback & Reviews** card supporting categorized feedback (`Bug`, `Feature`, `Model / Speed`, `General`), opt-in anonymized device diagnostics (app version, Android OS, hardware chip & active model — zero chat data), pre-filled GitHub issue reporting, Android Email/Share sheet, and 1-tap copy.
  - Updated `SettingsWalkthroughSheet` and added 3 unit tests (`FeedbackHelperTest`, 37 tests total).

### `v1.2.1` (`versionCode 18` — 2026-12-19)
- **Adaptive Context Window Sizing (`AdaptiveContextPlanner`)**:
  - Reads real `ModelInfo.maxContextTokens()` and `isDynamicContext()` per `.litertlm` bundle and samples live Android free RAM (`DeviceHardwareProfile.sampleLiveMemory`).
  - Plans workload-aware tiers (`2K`, `4K`, `8K`, `16K`) across Chat, Compare, and Tools based on chat history, attached PDFs, deep web search, thinking budget, and multimodal encoders.
  - Added automatic runtime context expansion (`LocalInferenceEngine.expandContextWindowIfPossible`) to step up (`4K → 8K → 16K`) on dynamic models before falling back to sliding-window compaction, plus a safe GPU fallback token ladder (`16K → 8K → 4K → 2K → default`).
  - Scaled FTC-Search grounding chars, PDF/document chunk selection (`DocumentAttachmentHelper`), and compaction retention proportionally to the active context window.
  - Added live `tokens/window↗` indicator to the Chat top bar, labeled **Adaptive** mode in Settings, updated the `?` Settings Guide, and added 7 unit tests (`AdaptiveContextPlannerTest`).

### `v1.2.0` (`versionCode 17` — 2026-12-19)
- **FTC-Search (DonSeTch-Inspired Native Search & Page Reader)**:
  - Upgraded `WebSearchClient` with parallel multi-engine fan-out (**DuckDuckGo HTML Lite**, **Bing RSS**, **Wikivoyage**, **Wikipedia**, **StackOverflow**, **GitHub**, and live World News RSS) fused with **Reciprocal Rank Fusion (RRF) + BM25+**.
  - Added optional BYOK **Tavily** and **Brave Search** API key fields alongside SearXNG in Settings (zero-key local search works out of the box).
  - Created `HtmlBlockExtractor` (DonSift-style section headings, lists, HTML tables, `<pre><code>`, JSON-LD entities + offline BM25+ query-focused passage selection and strict `JS_SHELL` vs `BLOCKED_OR_CHALLENGE` classification).
  - Created `SearchHostMemory` (20-minute LRU block cache + per-host cooldown learning) and sandboxed off-screen `WebViewPageRenderer` strictly for legitimate SPA shells (capped at 2 per search; never bypasses CAPTCHAs, bot challenges, login walls, or paywalls).
  - Upgraded built-in MCP `fetch_webpage` with `focus` passage extraction and added built-in `web_search` MCP tool.
- **Cleaner Chat Query Box**: Moved the master **MCP Tools & Servers** toggle switch out of the Chat composer into **Settings** so the query box stays uncluttered.
- Added 8 unit tests (`FtcSearchEngineTest`).

### `v1.1.5` (`versionCode 16` — 2026-12-19)
- **In-Chat Memory Fixes & Long-Term Memory Bank**:
  - Fixed warm-engine and MCP tool-signature KV-cache resets in `LocalInferenceEngine` so multi-turn conversations stay intact.
  - Added `sessionTag` + SQLite `seedHistory` hydration across restarts/tab switches and multimodal recent-photo recall (`MemoryHelper`) for follow-up questions like *"translate it again"*.
  - Added local SQLite `user_memories` **Memory Bank** (`DB_VERSION = 3`) with automatic `"Remember that..."` capture and Settings management UI.
- **Persistent Offline PDF & Document Reader**:
  - Added `DocumentAttachmentHelper` supporting selectable PDFs (`pdfbox-android`), scanned image PDFs (`PdfRenderer` → Gemma 4 Vision), `.docx`, `.txt`, `.md`, `.csv`, `.json`, and code files.
  - Kept attached files pinned across follow-up turns (`PendingDocumentBar`) with offline BM25 chunk/page retrieval.
- **Deep Web Search Foundations**: Added conversational follow-up query rewriting (`rewriteQueryWithHistory`), aggregator filtering (Zomato, TripAdvisor, Yelp), Wikivoyage/Wikipedia guide enrichment, and JSON-LD + `<li>` extraction.

### `v1.1.4` (`versionCode 15` — 2026-12-19)
- **Resilient Background Model Downloads**: Added `ModelDownloadService` (`foregroundServiceType="dataSync"`, partial WakeLock, live progress notification + Pause action) and automatic HTTP `Range` retry so switching apps never interrupts downloads.
- **Native Multilingual Voice Clips**: Added `AudioAttachmentHelper` & `VoiceClipRecorder` (16 kHz mono PCM WAV via `AudioRecord` + live waveform & playback) wired into LiteRT-LM `audioBackend` and `Content.AudioFile` — eliminating Google Speech Services English transliteration and auto-deleting temp WAVs after inference.
- **Minimalist `+` Composer Dropdown**: Consolidated attachments, voice recording, camera, gallery, and web search under `ComposerPlusMenuButton` across Chat, Compare, and Tools.
- **First-Launch Onboarding & Settings Help**: Added the 4-screen swipeable `OnboardingModal` (Welcome, Layman How-It-Works, Greener AI, Review Ask) and the plain-English `?` `SettingsWalkthroughSheet`.

### `v1.1.3` (`versionCode 14` — 2026-12-19)
- **Antigravity Typography**: Bundled Google Antigravity's official **Google Sans Flex** and **Google Sans Code** (regular & italic, SIL OFL 1.1) offline in `res/font/` and wired `AntigravityTypography` throughout the app.

### `v1.1.2` (`versionCode 13` — 2026-12-19)
- **Clean Live Streaming Output**: Stripped raw markdown formatting markers (`**`, `#`, `##`, `###`, `---`) in real time during token streaming and final rendering so replies read as clean prose with crisp formatting and code blocks.

### `v1.1.1` (`versionCode 12` — 2026-12-19)
- **Neon Neural Orb App Icon**: Updated the Android adaptive launcher icon to match the animated Neon Neural Orb design from the home screen.

### `v1.1.0` (`versionCode 11` — 2026-12-19)
- **Rebranded to FTC-AI**: Updated the app name to **FTC-AI** and introduced the theme-aware animated Neon Home Screen (`NeonHomeEmptyState` & `NeonNoModelsWelcomeCard`) with shimmering wordmark, neural orb, and animated starter query cards.

### `v1.0.9` (Initial GitHub Release — 2026-12-18)
- **Foundational On-Device LLM Suite**:
  - Offline Chat, Side-by-Side Model Arena (`Compare`), Free AI Tools & Coding Studio (`Tools`), Model Manager (`Models`), and AI Efficacy Tuning (`Settings`).
  - Google LiteRT-LM `0.21.0` + Google Tensor NPU `2.5.0` dispatch for Pixel 11 (Tensor G6) & Pixel 10 (Tensor G5) with automatic GPU → CPU fallback for all Play Store devices.
  - Multimodal Vision input (Camera + Gallery via `ImageDecoder`, fixing image-stream & IME keyboard overlap bugs), Hugging Face `.litertlm` repo scanner (including unrestricted Gemma 4 repos), pause/stop download controls, pure-white light / Antigravity dark themes, collapsible Thinking accordion, automatic sliding-window context rollover, live breaking news RSS + article extraction, and initial Streamable HTTP MCP client + built-in device tools.

---

## Hardware Acceleration Matrix

| Device Class | Model Variant | Execution Path |
|---|---|---|
| **Pixel 11 (Tensor G6)** | `*_Google_Tensor_G6.litertlm` | Dedicated **Google Tensor NPU** (`libLiteRtDispatch_GoogleTensor.so` + `libedgetpu_litert.so`) |
| **Pixel 10 (Tensor G5)** | `*_Google_Tensor_G5.litertlm` | Dedicated **Google Tensor NPU** |
| **All Play Store Phones** (Pixel & Non-Pixel) | Universal `.litertlm` | **GPU (OpenCL/Vulkan)** → **CPU (XNNPACK)** |

---

## Git Branching Workflow

- **`main`**: Stable, tested releases pushed alongside versioned APK builds.
- **`testing`**: Dedicated testing & pre-release branch for trying out new features, experimental tuning, and QA verification before merging into `main`.

---

## Build & Test

```bash
# Run JVM unit tests (47 tests across Core, Math, Code Formatter, Neo Search, Adaptive Context, Audio, Document RAG & Feedback)
./gradlew testDebugUnitTest

# Build debug APK
./gradlew assembleDebug

# Install onto a connected device via ADB
adb install -r app/build/outputs/apk/debug/app-debug.apk

# Build Play Store release bundle (configure signingConfigs first)
./gradlew bundleRelease
```

## Requirements

- Android Studio / AGP `8.13.2`, Gradle `8.13`, Kotlin `2.4.21`, JDK 17+ (built with OpenJDK 21), `compileSdk = 36`, `targetSdk = 36`, `minSdk = 26`, `arm64-v8a`.
- `jniLibs.useLegacyPackaging = true` in `app/build.gradle.kts` is required by LiteRT-LM's `Backend.NPU(nativeLibraryDir)` so `libLiteRtDispatch_GoogleTensor.so` is extracted to disk on install (LiteRT `2.5.0` `.so` libraries remain 16 KB ELF-aligned).
