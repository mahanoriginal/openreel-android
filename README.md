# OpenReel

**OpenReel** is a private, local-only Android personal website library and ad-blocking video browser. You add the websites you already use for watching videos; OpenReel loads them natively while aggressively blocking ads, popups, popunders, click-catcher overlays, and external-app redirects, and automatically tracks your bookmarked shows to the latest episode you reached.

- **Package ID:** `com.mahanoriginal.openreel`
- **Version:** `1.2.0` (`versionCode = 4`)
- **Stack:** Kotlin, Single Activity (`android.app.Activity`), WebView-based UI (`assets/www`), minimal dependencies (`androidx.core:core-ktx:1.13.1`)
- **Build Environment:** AGP `8.5.2`, Kotlin `1.9.24`, Gradle `8.9`, JDK `17`, `minSdk 24`, `targetSdk 34`, `compileSdk 34`

---

## Features

1. **Aggressive Multi-Layer Ad Shield**
   - Bundled built-in blocklist (`assets/adblock/builtin_domains.txt` with 1,500+ ad, popunder, push-ad, redirect, miner, and adult-ad network domains) plus built-in URL pattern & cosmetic rules.
   - Downloadable & locally cached standard filter lists (**EasyList**, **EasyPrivacy**, **uBlock Origin Filters**, **Peter Lowe's Ad & Tracking List**) with scheduled 24-hour auto-updates and manual refresh.
   - Fast domain-indexed & 4-char token-indexed ABP subset parser (`||domain^`, URL wildcards `*` and `^`, exceptions `@@`, cosmetic `##selector` / `domain##selector` / `domain#@#selector`, and basic `##+js(...)` scriptlets).
   - Network interception (`shouldInterceptRequest`) returning empty `204` for blocked requests across all resource types & iframes while never blocking actual video streams (`.mp4`, `.m3u8`, `.ts`, `.webm`, `.mpd`, `.m4s`, `.vtt`, `.srt`) or the main document of user-added sites.
   - Narrow first-party policy: ad subdomains on a site's own registrable domain (`ads.site.com`, `pop.site.com`, `track.site.com`, etc.) are still blocked.
   - Early cosmetic CSS injection + debounced `MutationObserver` sweeper removing transparent full-screen click-catcher overlays above video players, fake overlays, and blank ad iframes.
   - Popup/popunder/trap defense: locked `window.open`, refused `onCreateWindow`, blocked external app schemes (`intent://`, `market://`, `tel:`, `whatsapp:`, `tg:`, Play Store), blocked ungestured cross-domain redirect chains, auto-dismissed JS `alert`/`confirm`/`prompt`, suppressed `Notification.requestPermission`, cleared `beforeunload` traps, and safe in-app download confirmation.
   - Session counter (`Ads blocked: N`), global toggle, per-domain toggle, and local **Report Ad on This Page** diagnostic log.

2. **Full-Featured Video Browser**
   - Chrome 131 mobile UA by default (without `; wv` WebView token) + Desktop UA toggle.
   - Third-party cookies enabled and flushed for persistent logins; per-site clear-data option.
   - Fullscreen HTML5 video with `FLAG_KEEP_SCREEN_ON`, immersive system bars, sensor landscape orientation, clean Back-button exit, Picture-in-Picture (API 26+), and direct HTML5 `<video>` playback position resume.
   - File upload (`<input type="file">`), Find in Page, Share/Copy Link, loading progress bar, and dark retry error screen.

3. **Personal Library, Auto-Tracking, History & Backup**
   - **My Sites:** User-added websites with auto-`https://`, rename, delete, per-site shield toggle, and monogram tiles.
   - **Auto-Tracking Bookmarks:** Opening a bookmark tracks subsequent navigations (including SPA `pushState`/`replaceState`/`hashchange` episode changes) so Library always opens your latest episode. Custom titles and manual/gallery covers are pinned and never overwritten by auto-track.
   - **Categories & History:** User-defined categories with counts, grouping by category or site, automatic day-grouped history (deduped, capped at 300), and a **Continue Watching** shelf on Home.
   - **JSON Backup:** Export and import all sites, bookmarks, categories, covers, history, and settings via Android's Storage Access Framework.

---


## What's New in v1.2.0

- **Three-Layer Auto-Tracker:** Result cache → Learned per-domain rules → Stronger local heuristics (JSON-LD, MediaSession, active episode markers, Persian/Arabic digit normalization, poster scoring) → Optional **Gemini AI** (`gemini-3.5-flash-lite`) fallback that learns reusable per-site rules validated directly on the page before saving.
- **Encrypted Local Key Storage:** Gemini API key is encrypted via Android Keystore AES-256-GCM in `openreel_secrets` and excluded from Android Auto Backup and JSON backups.
- **Staged Backup Import & Verification:** Imports v1.1.0 (`schemaVersion 2`) and v1.2.0 (`schemaVersion 3`) backups with preview confirmation, pre-import auto-snapshot restore point, and post-export verification.

## Architecture

```text
app/src/main/
├── assets/
│   ├── adblock/          # Bundled domain, URL pattern, and cosmetic filter lists
│   └── www/              # Self-contained dark cinematic UI (index.html, styles.css, app.js)
├── java/com/mahanoriginal/openreel/
│   ├── MainActivity.kt   # Single Activity hosting uiWebView, browserWebView, toolbar, fullscreen & PiP
│   ├── adblock/
│   │   ├── DomainUtils.kt          # Fast host/eTLD+1 extraction, ad-subdomain & scheme checks
│   │   ├── FilterEngine.kt         # Lock-free AtomicReference snapshot, domain + token-indexed ABP engine
│   │   ├── FilterListManager.kt    # Local cache & background HTTP updater for filter subscriptions
│   │   └── CosmeticScriptBuilder.kt# In-page shield, click-catcher sweeper, SPA monitor & video resume JS
│   ├── browser/
│   │   └── BrowserBridge.kt        # @JavascriptInterface bridge from web pages to native shield/tracker
│   └── data/
│       ├── Models.kt               # Immutable data models & JSON serialization
│       └── StorageManager.kt       # Atomic local JSON persistence & domain/bookmark/history logic
└── res/                  # Vector-only drawables (zero binary files), dark theme, native toolbar layout
```

---

## Ad-Block Design & Performance Notes

- **Lock-free matching:** `FilterEngine` swaps an immutable `FilterSnapshot` via `AtomicReference`. `shouldInterceptRequest` executes on WebView I/O threads with zero lock contention.
- **Cheap rejects first:** Video stream extensions and non-HTTP URLs exit immediately; domain rules use `HashSet` ancestor walks (O(label depth)); URL rules use a 4-character literal token index (`HashMap<String, MutableList<UrlRule>>`) and a custom `*`/`^` matcher with zero regex backtracking.
- **Low-end hardware friendly:** Cosmetic `MutationObserver` sweeps are debounced (150ms) and capped per sweep, preventing frame drops on POCO C65 / Helio G85 class devices.

---

## Known WebView Limitations

1. **Cross-origin iframe cosmetic injection:** Android `WebView.evaluateJavascript` executes in the top-level document context. While `shouldInterceptRequest` blocks network loads for all iframes (including cross-origin), CSS/JS cosmetic rules cannot reach inside third-party cross-origin `<iframe>` video embeds.
2. **Pre-parser script injection:** Standard `WebView` without `androidx.webkit` DocumentStartScript injects `CosmeticScriptBuilder` during `onPageStarted` and `onPageFinished`. Inline `<script>` tags parsed in the first few milliseconds before `onPageStarted` fires may execute once before `window.open` is re-pinned; `WebChromeClient.onCreateWindow` and `shouldOverrideUrlLoading` act as the native backstop.
3. **Extended uBlock procedural selectors (`:has()`, `:xpath()`, advanced redirect resources):** Filtered out during list parsing to maintain fast CSS evaluation and zero WebView jank.
4. **Playback position resume:** Works reliably for direct HTML5 `<video>` elements in the top frame; custom MSE players inside cross-origin iframes manage their own playback state.
5. **Pull-to-refresh:** Intentionally omitted in favor of the dedicated native Reload toolbar button so swipe gestures never conflict with video seek bars or nested scrolling containers.

---

## Building Locally & CI

```bash
gradle assembleDebug
```

GitHub Actions (`.github/workflows/build.yml`) builds with JDK 17 and Gradle 8.9, tees output to `build.log`, annotates compiler errors on failure, uploads `OpenReel.apk` as an artifact, and publishes it to the rolling `latest` GitHub Release.

---

## Manual Test Checklist

- [ ] **Build & Install:** `gradle assembleDebug` succeeds cleanly with zero unresolved references; APK installs/updates over existing `com.mahanoriginal.openreel` install.
- [ ] **Onboarding & Add Site:** First launch shows onboarding; adding a domain without `https://` auto-normalizes to `https://` and appears in **My Sites** and **Home**.
- [ ] **Ad Blocking — Network & Subdomains:** Visit an ad-heavy video site; toolbar badge `Ads blocked` increments; banner iframes and ad-subdomain scripts are blocked while `.m3u8`/`.mp4` video playback works normally.
- [ ] **Popup / Popunder / Overlay Defense:** Tap Play on an ad-heavy video player; no popunder opens, transparent click-catcher overlays are removed, no `intent://` or Play Store app escape occurs, and no notification permission prompt appears.
- [ ] **Fullscreen Video & Back Button:** Tap fullscreen on an HTML5 video; screen rotates to landscape, system bars hide, screen stays on; pressing Back exits fullscreen back to the page; pressing Back again navigates browser history or closes back to OpenReel UI.
- [ ] **Login Persistence & Clear Site Data:** Log into a site, force-close and reopen OpenReel — login persists. Use overflow menu → **Clear Data for site** — session is cleared.
- [ ] **Desktop / Mobile UA Toggle & Find in Page:** Toggle Desktop mode from overflow menu and verify layout switches; test Find in Page highlights and Prev/Next navigation.
- [ ] **Bookmark & Auto-Tracking:** Bookmark Episode 1 → navigate to Episode 2 (including SPA navigation without full reload) → close browser → tap the bookmark in **Library** → verify it opens Episode 2 with updated title/cover.
- [ ] **Pinned Title & Manual Cover:** Rename a bookmark and pick a custom cover from Device Gallery (or URL/seen covers) → open bookmark and navigate to next episode → verify URL updates while custom title and manual cover stay pinned.
- [ ] **Categories & Grouping:** Create a category, assign bookmarks, filter by category chip, and toggle Grid / By Category / By Site views.
- [ ] **History & Continue Watching:** Verify visited pages appear grouped by day in **History** and on the **Home** Continue Watching shelf; delete single entry and test Clear All.
- [ ] **Filter List Updates & Ad Reporting:** In **Settings**, tap **Update Filter Lists** and verify rule counts and timestamps update; use **Report Ad on This Page** in the browser overflow menu and view/copy the report in Settings.
- [ ] **JSON Backup & Restore:** Export backup JSON via file picker, delete an item, import the JSON back, and confirm all sites, bookmarks, categories, and settings restore cleanly.

