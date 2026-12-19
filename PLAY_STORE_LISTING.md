# Neo — Google Play Store Launch Packet

Ready-to-paste text, policy answers, graphics checklist, and signing commands for submitting **Neo** (`com.localside.ai`) to Google Play Console.

---

## 1. Main Store Listing Copy

### App Name (max 30 chars)
```text
Neo: Offline Private AI
```
*(or simply `Neo`)*

### Short Description (max 80 chars — 74 chars used)
```text
Private offline AI on your phone — Gemma 4, Qwen, vision, voice & PDFs.
```

### Full Description (max 4,000 chars)
```text
Meet Neo — your private, ultra-fast, offline AI assistant that runs open-source models directly on your Android phone. No accounts, no subscriptions, no ads, and zero cloud tracking.

Think of Neo like downloading music for offline listening — except you download open-source AI brains (like Gemma 4 and Qwen 3 / Qwen 2.5 Coder) directly to your device storage and run them privately anywhere, even in Airplane Mode.

WHY NEO?
• 100% Private & On-Device: Your chats, camera photos, voice clips, PDFs, and saved memories stay on your phone.
• Built for Greener AI: Answering everyday questions on your phone's efficient AI chip uses a fraction of the energy and zero data-center cooling water compared to cloud GPU farms.
• Hardware-Accelerated Speed: Automatically harnesses Google Tensor NPU/TPU on Pixel 10 & Pixel 11 (~40–45 tok/s on Gemma 4 E2B Tensor G6), with universal GPU (OpenCL/Vulkan) and CPU (XNNPACK) support across Play Store Android devices.

KEY FEATURES
• Offline AI Chat with Memory: Persistent local chat history, collapsible Thinking mode for step-by-step reasoning, clean real-time text formatting, and an opt-in cross-chat Memory Bank (just say "Remember that...").
• Adaptive Context Window Sizing: Automatically adjusts memory size (2K–16K) to your phone's live free RAM and workload, expanding seamlessly as conversations grow.
• Multimodal Vision & Native Voice: Snap a photo or pick an image for Gemma 4 Vision, or record voice clips in your native language (processed directly as raw audio on-device without forced English transliteration).
• Offline PDF & Document Reader: Attach PDFs (including scanned PDFs), DOCX, TXT, Markdown, CSV, JSON, and code files — they stay attached across follow-up questions.
• Optional Deep Web Search (Neo Search): Toggle Web Search inside the + menu whenever you want real-time breaking news, travel/food guides, or developer docs — zero API keys required (with optional Tavily, Brave Search, and SearXNG support).
• Built-in MCP (Model Context Protocol) Tools: Safe local tools (live clock, scientific calculator, device status, web search & focused webpage reader) plus support for custom Streamable HTTP MCP servers in Settings.
• Side-by-Side Model Arena & Free Offline Tools: Compare two local models head-to-head with live speed metrics (tok/s & TTFT), or use quick Summarize, Rewrite, Translate, and Coding Studio tools via Android Split-Screen and Share menus.
• Resilient Background Model Downloads: Curated Apache-2.0 catalog plus a Hugging Face .litertlm scanner and local model import, backed by a resumable background download service.

Every default setting is tuned to work smoothly out of the box — and you can tap the ? icon in Settings anytime for a plain-English walkthrough of every option.
```

---

## 2. Mandatory Play Console Policy Answers

### Privacy Policy URL
Paste this live public URL into **App content → Privacy policy**:
```text
https://github.com/srijanb97/FTC-AI/blob/main/PRIVACY_POLICY.md
```

### App Access
- Select: **All functionality in my app is available without any access restrictions** (no login required).

### Ads
- Select: **No, my app does not contain ads**.

### Target Audience
- Select: **13–15**, **16–17**, **18 and over** (do NOT select under 13).

### Data Safety Form
- *Does your app collect or share any of the required user data types?* → **No**
- Explanation if asked: Neo runs open-source AI models locally on-device with no developer servers, analytics, or ad SDKs. Optional user-initiated network features (Hugging Face model downloads, opt-in Web Search, or user-added MCP servers) connect directly from the device to the third-party service selected by the user.

### Foreground Service Permissions (`FOREGROUND_SERVICE_DATA_SYNC`)
- **Use case**: User-initiated data transfer / resumable large file downloads.
- **Justification**:
  > Neo downloads user-selected open-source AI model files (300 MB to 3.5 GB) from Hugging Face to local device storage. A `dataSync` foreground service displays live download progress with a Pause button and prevents Android from terminating the HTTP transfer when the user switches apps or locks the screen.
- **Demo Video**: Record a 15-second screen recording on your phone showing:
  1. Opening **Models** tab and tapping Download on a model.
  2. Pulling down the Android notification shade showing Neo's live download progress notification and Pause button.
  3. Switching to the home screen and back while the download continues.

### AI-Generated Content Declaration
- *Does your app include AI-generated content?* → **Yes**
- Note for reviewers: Neo runs open-source on-device models (Gemma 4 / Qwen) chosen and downloaded by the user. Users can report issues or share feedback directly from **Settings → Feedback & Reviews**.

---

## 3. Store Graphics Checklist (Generated in `play_store_assets/`)

| Asset | Required Size | File |
|---|---|---|
| **App Icon** | `512 × 512` PNG | `play_store_assets/neo-play-store-icon-512x512.png` |
| **Feature Graphic** | `1024 × 500` PNG | `play_store_assets/neo-feature-graphic-1024x500.png` |
| **Phone Screenshots** | 2–8 screenshots (16:9 or 9:16) | Capture directly on your Pixel 11 (Neon Home, Chat, Models, Compare, Settings) |

---

## 4. Generating Your Upload Keystore & Signed `.aab`

> **NEVER commit your `.jks` keystore or `keystore.properties` to GitHub.** Both are already ignored in `.gitignore`. Keep a secure backup of your `.jks` file and passwords in Google Drive / a password manager!

1. **Generate your private Upload Keystore (run once on your computer):**
   ```bash
   keytool -genkey -v -keystore neo-upload-keystore.jks \
     -keyalg RSA -keysize 2048 -validity 10000 -alias neo-upload
   ```

2. **Create `keystore.properties` in the project root (`/LocalSide/keystore.properties`):**
   ```properties
   storeFile=neo-upload-keystore.jks
   storePassword=YOUR_STORE_PASSWORD
   keyAlias=neo-upload
   keyPassword=YOUR_KEY_PASSWORD
   ```

3. **Build the signed Play Store bundle (`.aab`):**
   ```bash
   ./gradlew bundleRelease
   ```
   Output file to upload to Play Console:
   ```text
   app/build/outputs/bundle/release/app-release.aab
   ```

4. **Upload to Closed Testing (12 testers × 14 days for new personal accounts):**
   - Play Console → **Testing → Closed testing → Create track** → upload `app-release.aab`.
   - Add 12+ Gmail addresses of testers, share the opt-in link, and after 14 continuous days of active opt-ins, click **Apply for production**.
