# FTC-AI — Offline On-Device LLM Toolkit for Android

FTC-AI is an offline-first native Android app built with **Kotlin**, **Jetpack Compose (Material 3)**, and **Google LiteRT-LM (`0.21.0`)**. It downloads open-source models like **Gemma 4** and **Qwen 3 / Qwen 2.5 Coder** directly to device storage and runs them privately on-device — leveraging **Google Tensor G6 / G5 TPU/NPU acceleration on Pixel 11 / Pixel 10** (~40–45 tok/s on Gemma 4 E2B Tensor G6) while staying **100% compatible with non-Pixel Play Store phones** via automatic GPU (OpenCL/Vulkan) → CPU (XNNPACK) fallback.

## Highlights (`v1.2.1`)

- **Adaptive Context Window Sizing (`AdaptiveContextPlanner`)**:
  - Probes every `.litertlm` model's real `ModelInfo.maxContextTokens()` and `isDynamicContext()` alongside live Android free RAM (`ActivityManager.MemoryInfo`) and workload demand (chat history, attached PDFs, deep web search, thinking budget, multimodal vision/audio).
  - Starts lean (`2K` on tight-RAM devices, `4K` on 8 GB+ phones) for fast load times, automatically expands upward (`4K → 8K → 16K`) on dynamic models before ever needing compaction, falls back down a safe KV ladder (`16K → 8K → 4K → 2K`) if GPU drivers hit memory limits, respects fixed AOT Google Tensor NPU graphs without breaking signatures, and proportionally scales FTC-Search & PDF grounding budgets (plus shows live `tokens/window↗` telemetry in the Chat header).
- **FTC-Search (DonSeTch-Inspired Native Multi-Engine Search & Deep Reader)**:
  - **Multi-Engine Parallel Fusion + BM25+ Reranker**: Zero-key default searches **DuckDuckGo HTML Lite** + **Bing RSS** in parallel and adds intent-aware indexes (**Wikivoyage + Wikipedia** for travel/food/history, **StackOverflow + GitHub** for coding/tech, and **BBC World / Al Jazeera / NPR / Google News** RSS for breaking news), merging & deduplicating via **Reciprocal Rank Fusion (RRF) + BM25+**. Optional BYOK **Tavily**, **Brave Search**, and **SearXNG** keys supported in Settings.
  - **Structured HTML Block Extractor (`HtmlBlockExtractor`)**: Extracts section-labeled paragraphs, lists, HTML tables (`|`), `<pre><code>` blocks, and JSON-LD entities (`Restaurant`, `Museum`, `ItemList`, `FAQPage`, `HowTo`, `Recipe`), then picks the highest-signal query-focused passages via offline BM25+ so mobile LLMs read concrete facts instead of page intros.
  - **Two-Tier Page Fetcher + Per-Host Learning & LRU Cache (`SearchHostMemory` + `WebViewPageRenderer`)**: Fast OkHttp Tier-1 extraction with a 20-minute LRU block cache, escalating ONLY legitimate JavaScript SPA shells (max 2 per search) to a sandboxed off-screen Android `WebView` renderer while strictly skipping CAPTCHAs, bot challenges, login walls, and paywalls with automatic host cooldown.
  - **Built-in MCP Web Tools**: Upgrades `fetch_webpage` with focused section extraction (`focus` param) and adds `web_search` backed by FTC-Search.
- **Cleaner Chat Query Box (MCP Toggle Moved to Settings)**: Moved the master **MCP Tools** ON/OFF toggle and server controls cleanly into **Settings → MCP Tools & Servers**, keeping the Chat composer ultra-minimalist and distraction-free.
- **Fixed In-Chat Memory & Local Memory Bank**: Fixed warm-engine & tool-signature KV-cache resets so multi-turn conversations (and photo follow-ups like *"translate it again"*) stay intact; added automatic SQLite history hydration across restarts/tab switches plus a local cross-chat **Memory Bank** (say *"Remember that..."* or manage facts in Settings).
- **Offline PDF & Document Reader (On-Device RAG)**: Attach `.pdf` (selectable text via Apache-2.0 `pdfbox-android` + scanned image-PDF fallback via Android `PdfRenderer` → Gemma 4 Vision), `.docx`, `.txt`, `.md`, `.csv`, `.json`, and code files from the `+` menu. Files stay attached for multi-turn follow-up questions with fast offline BM25 page/section retrieval.
- **First-Launch Swipeable Welcome Tour**: 4-page swipeable onboarding modal welcoming new users to FTC-AI, explaining how private on-device AI works in plain language, highlighting its Greener AI energy/water savings, and gently asking for a review once they've used the app.
- **Plain-English Settings Walkthrough (`?` Help Guide)**: Tap the `?` icon in Settings anytime for a clear, non-technical guide explaining what every setting is for and what changing it does, plus a button to replay the Welcome Tour.
- **Resilient Background Model Downloads**: Powered by a `dataSync` Android **Foreground Service** (`ModelDownloadService`) with a partial WakeLock, live notification progress & Pause button, and automatic HTTP `Range` retry on transient socket drops so switching apps never breaks a download.
- **Native Multilingual Voice Clips (No Google Speech Transliteration)**: Records temporary 16 kHz mono PCM WAV clips directly in-app (`AudioRecord`) with a live waveform & playback preview and passes raw audio natively to **Gemma 4** (`Content.AudioFile` + `audioBackend`) — preserving your exact native language for queries like *"Translate this sentence"* + spoken audio, then automatically deleting the temp file after inference.
- **Minimalist `+` Composer Dropdown**: Consolidates Attach File, Voice Clip, Camera, Photo Gallery, and Deep Web Search cleanly under a single `+` button in the query box, with subtle active pills only for features currently turned ON.
- **Antigravity Typography (Bundled Offline)**: Uses Google Antigravity's official **Google Sans Flex** variable font across all UI & chat prose and **Google Sans Code** (regular & italic) for inline code, fenced code blocks, and MCP tool names (bundled locally under SIL OFL 1.1).
- **Animated Neon Home Screen & Matching Launcher Icon**: Theme-aware animated neon neural orb, shimmering FTC-AI wordmark, pulsing live status indicator, flowing neon-bordered starter query cards, and matching Neon Neural Orb adaptive launcher icon crafted for both Pure-White Light Mode and Antigravity Dark Mode.
- **Offline Chat (`Chat`)**:
  - Persistent SQLite conversation history, live hardware & token counter badge, and one-tap model switching.
  - **Clean Live Streaming Output**: Strips raw markdown markers (`**`, `#`, `##`, `###`, `---`) in real time while streaming so responses read as clean formatted prose with bold/italic emphasis, crisp bullets, normal punctuation, and syntax-ready code blocks.
  - **Collapsible Thinking Accordion**: Separates Gemma 4 / Qwen reasoning (`<|channel>thought...<channel|>`, `<think>...</think>`) into a collapsible card with an arrow toggle above the final output; Copy grabs only the clean final answer.
  - **Automatic Sliding-Window Context Rollover**: Monitors KV-cache usage via `Conversation.getTokenCount()` and automatically rolls over into a fresh conversation seeded with compact recent memory (stripped of old thinking traces) whenever the context window fills up.
- **Native MCP (Model Context Protocol) Support**:
  - **Streamable HTTP JSON-RPC 2.0 + SSE Client** (`McpClient`) with `initialize` handshake, `Mcp-Session-Id` tracking, `tools/list` discovery, `tools/call` execution, optional Bearer auth, and 1-tap public presets (**DeepWiki**, **Context7 Docs**).
  - **Built-in Offline FTC-AI Device Tools**: `get_current_datetime`, safe scientific `calculate_math`, `get_device_status` (battery/hardware/network), `web_search`, and focused `fetch_webpage`.
  - Bridged directly into LiteRT-LM `0.21.0`'s native `OpenApiTool` / `ToolProvider` with live `"Calling MCP: ..."` indicators and master ON/OFF + server management in **Settings**.
- **Multimodal Vision & Voice Input**:
  - Camera photo capture (using Android `ImageDecoder` with automatic EXIF orientation + resizing) and gallery picker for **Gemma 4 Vision**.
  - Native in-app 16 kHz WAV voice clip recording for **Gemma 4 Audio**.
- **Opt-In Live Web & Breaking News Grounding**:
  - Detects breaking/world/topic news queries and pulls live multi-outlet RSS feeds (**BBC World**, **Al Jazeera**, **NPR World**, **Google News**).
  - Fetches and extracts clean readable article paragraphs in parallel for both news and general web searches (DuckDuckGo HTML Lite, Wikipedia, or custom SearXNG), capped to a mobile-friendly context budget with inline `[1]`, `[2]` source chips.
- **Side-by-Side Model Arena (`Compare`)**: Compare two local models on the same prompt with live streaming, TTFT & tokens/sec telemetry, Coding Mode, and winner voting.
- **Free Offline AI Tools & Coding Studio (`Tools`)**:
  - Everyday tools (Summarize, Rewrite, Translate, Explain, Reply Draft) + Coding Studio (Generate, Debug, Explain, Refactor, Unit Tests) with fenced code cards and one-tap copy.
  - Android **Split-Screen**, **Share Sheet (`ACTION_SEND`)**, and **Text-Selection Popup (`ACTION_PROCESS_TEXT`)** integration.
- **Model Manager (`Models`)**:
  - Background Foreground Service downloads with HTTP Range resume, true Pause (`Call.cancel()`), and Stop/Discard controls.
  - Built-in Apache-2.0 `litert-community` catalog (Gemma 4 E2B Tensor G6/Universal, Gemma 4 E4B, Qwen 3 0.6B, Qwen 2.5 Coder 1.5B/3B, Qwen 2.5 1.5B).
  - **Hugging Face Repo `.litertlm` Scanner** (paste any `owner/repo` or HF URL to discover & download compatible `.litertlm` files) + local file import.
- **AI Efficacy Tuning (`Settings`)**: Thinking mode & token budget, system personas + custom instruction, sampling presets & Temperature/Top-K/Top-P sliders, Repetition Guard, Context Window, Max Output, Speculative Decoding, Activation Precision, and Web Search depth.
- **Minimalist Design**: Pure-white light theme (`#FFFFFF`), Antigravity-style obsidian dark theme (`#0A0C10`), and compact icon-first controls.

## Hardware Acceleration Matrix

| Device Class | Model Variant | Execution Path |
|---|---|---|
| **Pixel 11 (Tensor G6)** | `*_Google_Tensor_G6.litertlm` | Dedicated **Google Tensor NPU** (`libLiteRtDispatch_GoogleTensor.so` + `libedgetpu_litert.so`) |
| **Pixel 10 (Tensor G5)** | `*_Google_Tensor_G5.litertlm` | Dedicated **Google Tensor NPU** |
| **All Play Store Phones** (Pixel & Non-Pixel) | Universal `.litertlm` | **GPU (OpenCL/Vulkan)** → **CPU (XNNPACK)** |

## Build & Test

```bash
# Run JVM unit tests (13 tests)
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
