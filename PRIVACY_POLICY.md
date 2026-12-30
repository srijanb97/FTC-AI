# Privacy Policy for Neo

**Last Updated:** December 22, 2026  
**App Name:** Neo (`com.localside.ai`)  
**Developer:** Srijan B. (`https://github.com/srijanb97/FTC-AI`)  
**Support Email:** srijanb1997@gmail.com

Neo is built with a strict **privacy-first, offline-first** architecture. We do **not** operate backend servers that collect, log, store, sell, or share your personal data.

---

## 1. Data Stored Locally on Your Device

The following data is stored **exclusively on your Android device** inside private app storage and is never transmitted to the developer:
- **Chat conversations, side-by-side comparisons, and saved Memory Bank facts** (stored in a local SQLite database on your device).
- **Downloaded open-source AI models** (`.litertlm` files stored in app-private storage).
- **App preferences & optional API keys** (stored locally in Android `SharedPreferences`).
- **Temporary media files**:
  - Camera photos, gallery images, and attached PDFs/documents are processed locally on-device by your downloaded AI model.
  - In-app voice recordings are saved as temporary WAV clips in app cache, processed directly on-device by multimodal audio models (such as Gemma 4), and automatically deleted right after inference.

You can delete individual chats, memories, or models inside the app at any time, or uninstall Neo to permanently remove all local data.

---

## 2. Permissions & Why Neo Requests Them

- **Camera (`CAMERA`)** — Optional. Used only when you explicitly tap Camera to capture a photo for on-device multimodal Vision analysis. Photos are never uploaded to developer servers.
- **Microphone (`RECORD_AUDIO`)** — Optional. Used only when you explicitly tap Record Voice Clip to record spoken input for on-device native audio models. Audio is never sent to external transcription servers and temp files are deleted automatically.
- **Foreground Location (`ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`)** — Optional. Used only while Neo is open in the foreground when you ask nearby/location questions (such as *"nearest metro station"* or *"coffee shops near me"*). Coordinates are resolved locally via Android's location service to ground your on-device AI answer (or refine your opt-in Web Search query) and are never collected or stored on developer servers.
- **Notifications (`POST_NOTIFICATIONS`) & Foreground Service (`FOREGROUND_SERVICE_DATA_SYNC`)** — Used only while actively downloading user-selected open-source AI models so large downloads can display progress, be paused cleanly, and survive switching apps, and for user-created Scheduled Jobs notifications.
- **Internet & Network State (`INTERNET`, `ACCESS_NETWORK_STATE`)** — Used **only** when you initiate an online action:
  1. Downloading open-source models from Hugging Face (`huggingface.co`) or a custom URL you enter.
  2. Turning **Web Search (Neo Search)** ON, which sends your search query directly from your device to search/reference providers (such as DuckDuckGo, Bing RSS, Wikivoyage, Wikipedia, StackOverflow, GitHub, RSS news feeds, or optional BYOK Tavily / Brave / SearXNG endpoints you configure) and fetches public web pages to ground the on-device AI's answer.
  3. Connecting to an optional remote **MCP (Model Context Protocol)** server URL you manually add in Settings.
  4. Opening Google Play In-App Review or submitting optional feedback via GitHub Issues or your email/share app.

---

## 3. Third-Party Services

When you opt in to online features (model downloads, Neo Search, remote MCP servers, or Google Play In-App Review), your device communicates directly with those respective third-party services under their own privacy policies:
- Google Play Services / Google Play In-App Review (`https://policies.google.com/privacy`)
- Hugging Face (`https://huggingface.co/privacy`)
- Search/web sources accessed when Web Search is enabled by the user.

Neo does **not** embed advertising SDKs, analytics trackers, or third-party data brokers.

---

## 4. Children's Privacy

Neo is not directed to children under 13 and does not knowingly collect personal information from anyone.

---

## 5. Changes & Contact

If we update this Privacy Policy, the revised version will be posted at this URL with an updated date.  
For privacy questions, support, or feedback, contact us at **srijanb1997@gmail.com** or open an issue at:  
https://github.com/srijanb97/FTC-AI/issues
