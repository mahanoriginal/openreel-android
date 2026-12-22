# OpenReel

A personal website library for Android. Add your own websites, open
them inside the app through all their pages, bookmark the exact page
you are on, and resume from your Library — like a CloudStream-style
shelf of covers, but every site loads as itself. No catalogs, no
scraping, no extensions to keep updated, and no sites preloaded:
everything in the app is added by you and stored only on your device.

## Features

- **My Sites** — add any website as a personal source. It opens inside
  OpenReel in a locked-down browser view and loads normally through
  all its layers (home page, title page, source list, episode page…).
  Popups, `window.open`, downloads and external-app intents
  (`intent://`, `market://`, `tel:`…) are blocked, so a page can never
  throw you into Chrome or another app.
- **Ad blocker (on by default)** — layered defense inside the
  browser view: a bundled blocklist of ad/popunder/push/adult-ad
  networks and crypto miners blocked at network level, main-frame
  redirect/popunder hop defense, fake JS dialogs auto-dismissed,
  `window.open` neutralized, and cosmetic filtering that hides ad
  containers and removes transparent full-screen click-catcher
  overlays. The browser toolbar shows **Ads blocked: N** for the
  session. Turn it off (or back on) with the **Ad blocker** switch
  in My Sites; the choice is remembered. The current site's own
  first-party resources and video files are never blocked, so sites
  keep loading as themselves.
- **Library bookmarks with covers** — the **Bookmark** button in the
  browser toolbar saves the exact page you are on: URL, title, cover
  image (`og:image`, else Twitter image, else favicon, else a
  placeholder) and which site it came from. The Library groups
  bookmarks by source site, with covers, last-updated times, rename
  and delete.
- **Auto-track (on by default)** — open a bookmark and OpenReel keeps
  it updated as you navigate: move to the next episode and the Library
  entry follows, so one tap always resumes at your latest page. Turn
  it off per bookmark to pin a bookmark to one page, or use the
  toolbar **Update** button to move a bookmark manually.
- **Manual covers** — if the auto-picked cover is wrong, Edit a
  bookmark and set your own: paste an image URL, pick from covers
  already seen in your Library/History, or choose an image from your
  gallery (downscaled on-device before storing). A manual cover is
  pinned — auto-track updates the link and title but never
  overwrites your cover. "Reset to auto cover" hands it back.
- **Categories** — your own labels for bookmarks (Watching, Finished,
  Anime, whatever you type). Create them from the Library chips row or
  inline while editing a bookmark; filter the Library by category,
  rename or delete categories (bookmarks are kept).
- **History** — pages you open inside OpenReel are recorded
  automatically (URL, title, cover, source site, time), deduplicated
  and capped at 200 entries, grouped by day. Tap to reopen the exact
  page, delete single entries, or clear all.
- **Continue** — Home starts with your most recent bookmarks and
  history pages as cover cards; one tap resumes the exact page.
  Below that: My Sites, Library and History shelves.

## Design

Premium streaming-app feel in plain HTML/CSS/JS: deep plum-charcoal
theme with a warm amber-to-coral accent, 2:3 poster cover cards with
gradient overlays and play badges on snap-scrolling shelves, blurred
sticky header and icon bottom navigation, bottom-sheet dialogs
(edit bookmark, rename, delete confirmations), real toggle switches,
category chips with counts, designed empty states and a first-run
onboarding hero. Inline SVG icons throughout (no emoji), system
fonts, no external assets, safe-area aware, 44px+ touch targets,
`prefers-reduced-motion` respected, transform/opacity animation only.

## Ad blocker details

Four layers, all inside the My Sites browser view (the toggle is in
My Sites, default on):

1. **Network blocking** — subresource requests (scripts, iframes,
   images, XHR) to listed ad domains or strong ad URL patterns are
   answered with an empty `204` before they load. The list is
   `app/src/main/assets/adblock-domains.txt`: one registrable domain
   per line, host-suffix matching (`doubleclick.net` also blocks
   `ads.doubleclick.net`, never `notdoubleclick.example.com`). To
   extend it, add a lowercase domain per line — no scheme, no path.
   Do not add video CDNs or a site's own domain.
2. **Redirect/popunder defense** — main-frame navigations to blocked
   hosts or known redirector endpoints are refused, as are rapid
   chains of script-initiated hops across different sites. Tapped
   links and same-site navigation are not touched.
3. **Dialog/popup defense** — `window.open` is refused natively and
   neutralized in-page; `alert` is auto-dismissed and
   `confirm`/`prompt` auto-cancelled so pages cannot trap you.
4. **Cosmetic filtering** — an injected script hides ad containers,
   removes iframes/links to blocked hosts, and removes transparent
   fixed full-screen click-catcher overlays sitting above the page
   or video. It re-runs on DOM changes, so single-page sites are
   covered too.

Safety: the site you opened (its registrable domain) and video-file
URLs (`.mp4`, `.m3u8`, `.ts`, `.webm`, `.mpd`, …) are always exempt.
If a site breaks with the blocker on, flip the My Sites switch off
for that session and report the site so the list/rules can be tuned.

## How it works

Two WebViews: the bundled UI (Home / Library / My Sites / History,
data in local storage) and a native browser view for your sites with
a Back / Bookmark / Update / Close toolbar. Each finished page —
plus a periodic check, so single-page sites that change episode
without reloading are caught too — is reported to the UI, which
records history and auto-updates the bookmark the session came from.
Error pages and `about:`/`data:`/`blob:`/`file:` URLs are not
recorded.

## Build

Requirements: JDK 17, Android SDK (compileSdk 34), Gradle 8.9.

```bash
gradle assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Or push to GitHub and let Actions build it: paste
[`workflow-build.yml`](workflow-build.yml) as
`.github/workflows/build.yml`. Every push then publishes
`OpenReel.apk` to the rolling **latest** release, and a failed build
prints its first error lines as annotations and uploads the full log.
(Debug-signed for sideloading; if an update refuses to install over
an older build, uninstall first.)

## Project layout

- `app/src/main/java/com/mahanoriginal/openreel/MainActivity.kt` —
  shell: UI WebView + My Sites browser WebView with toolbar (incl.
  the Ads blocked counter), strict navigation rules, ad-blocker
  interception/redirect/dialog defense, fullscreen video, page
  metadata extraction, history/auto-track reporting, gallery image
  picker for covers.
- `app/src/main/java/com/mahanoriginal/openreel/AdBlocker.kt` —
  blocklist loading, host-suffix/path/redirector matching,
  first-party and video exemptions, cosmetic injection script.
- `app/src/main/assets/adblock-domains.txt` — bundled ad domain
  list (see "Ad blocker details" for how to extend it).
- `app/src/main/assets/www/` — app UI (`index.html`, `style.css`,
  `app.js`: home/continue, library with categories and manual
  covers, my sites, history).
- `workflow-build.yml` — copy of the CI workflow, kept at the repo
  root because it is pasted in by hand; the live copy belongs at
  `.github/workflows/build.yml`.

## Tech

Kotlin, single Activity, no third-party Android dependencies beyond
AndroidX Core. AGP 8.5.2, Kotlin 1.9.24, Gradle 8.9, compileSdk 34,
minSdk 24, version 1.0.1.
