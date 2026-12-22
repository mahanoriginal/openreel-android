"use strict";
/* OpenReel UI: a personal website library.
 *
 * Add your own sites, open them inside the app through all their pages,
 * bookmark the exact page you are on (with its cover), and resume from
 * Library / Continue / History. No catalogs and no site scraping: every
 * site loads as itself in the native browser view. All data is local.
 */

var LS_KEYS = {
  sites: "openreel.sites.v1",
  bookmarks: "openreel.siteBookmarks.v1",
  history: "openreel.history.v1",
  categories: "openreel.categories.v1",
  adBlock: "openreel.adBlock.v1"
};
var HISTORY_CAP = 200;

function lsGet(key, fallback) {
  try {
    var raw = localStorage.getItem(key);
    var value = raw ? JSON.parse(raw) : fallback;
    return Array.isArray(value) ? value : fallback;
  } catch (e) { return fallback; }
}
function lsGetBool(key, fallback) {
  try {
    var raw = localStorage.getItem(key);
    return raw == null ? fallback : JSON.parse(raw) === true;
  } catch (e) { return fallback; }
}
function lsSet(key, value) {
  try {
    localStorage.setItem(key, JSON.stringify(value));
    return true;
  } catch (e) { return false; }
}

var state = {
  tab: "home",
  sites: lsGet(LS_KEYS.sites, []),
  bookmarks: lsGet(LS_KEYS.bookmarks, []),
  history: lsGet(LS_KEYS.history, []),
  categories: lsGet(LS_KEYS.categories, []),
  adBlock: lsGetBool(LS_KEYS.adBlock, true),
  libraryFilter: "all" // "all" | "none" | category id
};

var viewEl = document.getElementById("view");
var toastEl = document.getElementById("toast");
var toastTimer = null;

function saveSites() { lsSet(LS_KEYS.sites, state.sites); }
function saveBookmarks() { return lsSet(LS_KEYS.bookmarks, state.bookmarks); }
function saveCategories() { lsSet(LS_KEYS.categories, state.categories); }
function categoryName(id) {
  var category = state.categories.find(function (c) { return c.id === id; });
  return category ? category.name : "";
}
function saveHistory() { lsSet(LS_KEYS.history, state.history); }
function syncAdBlockToNative() {
  try {
    if (window.AndroidBridge && window.AndroidBridge.setAdBlockEnabled) {
      window.AndroidBridge.setAdBlockEnabled(state.adBlock);
    }
  } catch (e) {}
}
function setAdBlockEnabled(enabled) {
  state.adBlock = enabled === true;
  lsSet(LS_KEYS.adBlock, state.adBlock);
  syncAdBlockToNative();
  toast(state.adBlock ? "Ad blocker on" : "Ad blocker off");
}

function esc(value) {
  return String(value == null ? "" : value)
    .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;").replace(/'/g, "&#39;");
}
function vibrate(ms) {
  try {
    if (window.AndroidBridge && window.AndroidBridge.vibrate) {
      window.AndroidBridge.vibrate(ms);
    }
  } catch (e) {}
}
function toast(message) {
  toastEl.innerHTML = ICONS.check + "<span></span>";
  toastEl.querySelector("span").textContent = message;
  toastEl.classList.remove("hidden");
  clearTimeout(toastTimer);
  toastTimer = setTimeout(function () { toastEl.classList.add("hidden"); }, 2400);
}
function uid(prefix) {
  return prefix + "-" + Date.now() + "-" + Math.floor(Math.random() * 1000000);
}
function domainOf(url) {
  try { return new URL(url).hostname.replace(/^www\./, ""); }
  catch (e) { return String(url || ""); }
}
function normalizeSiteUrl(raw) {
  var url = String(raw || "").trim();
  if (!url) return null;
  if (!/^https?:\/\//i.test(url)) url = "https://" + url;
  try {
    var parsed = new URL(url);
    return parsed.hostname ? parsed.href : null;
  } catch (e) { return null; }
}
function isRecordableUrl(url) {
  return /^https?:\/\//i.test(String(url || ""));
}
function timeAgo(ts) {
  var diff = Date.now() - Number(ts || 0);
  if (!ts || diff < 0) return "";
  var minutes = Math.floor(diff / 60000);
  if (minutes < 1) return "just now";
  if (minutes < 60) return minutes + "m ago";
  var hours = Math.floor(minutes / 60);
  if (hours < 24) return hours + "h ago";
  var days = Math.floor(hours / 24);
  if (days < 7) return days + "d ago";
  return new Date(ts).toLocaleDateString();
}
/* Inline SVG icons (stroke style, currentColor). No emoji in the UI. */
function svgIcon(paths) {
  return '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" ' +
    'stroke-width="2" stroke-linecap="round" stroke-linejoin="round" ' +
    'aria-hidden="true">' + paths + "</svg>";
}
var ICONS = {
  play: '<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">' +
    '<path d="M8 5.4v13.2c0 .9 1 1.5 1.8 1L20 13a1.2 1.2 0 0 0 0-2L9.8 4.4C9 3.9 8 4.5 8 5.4Z"/></svg>',
  check: svgIcon('<path d="m4.5 12.5 5 5 10-11"/>'),
  chevron: svgIcon('<path d="m9 5 7 7-7 7"/>'),
  plus: svgIcon('<path d="M12 5v14M5 12h14"/>'),
  pencil: svgIcon('<path d="M16.8 4.2a2.3 2.3 0 0 1 3.2 3.2L8.6 18.8 3.8 20l1.2-4.8Z"/>'),
  trash: svgIcon('<path d="M4 7h16M9.5 7V4.8A.8.8 0 0 1 10.3 4h3.4a.8.8 0 0 1 .8.8V7m3 0-.8 12.2a1.6 1.6 0 0 1-1.6 1.5H8.9a1.6 1.6 0 0 1-1.6-1.5L6.5 7"/>'),
  pin: svgIcon('<path d="M9 4h6l-1 6.5 3 3.5H7l3-3.5Z"/><path d="M12 14v6.5"/>'),
  bookmark: svgIcon('<path d="M7 3.8h10a1 1 0 0 1 1 1V21l-6-4.2L6 21V4.8a1 1 0 0 1 1-1Z"/>'),
  globe: svgIcon('<circle cx="12" cy="12" r="8.8"/><path d="M3.2 12h17.6"/><path d="M12 3.2c2.5 2.4 3.7 5.4 3.7 8.8s-1.2 6.4-3.7 8.8c-2.5-2.4-3.7-5.4-3.7-8.8S9.5 5.6 12 3.2Z"/>'),
  clock: svgIcon('<circle cx="12" cy="12" r="8.8"/><path d="M12 7.5V12l3 1.8"/>'),
  layers: svgIcon('<path d="m12 3.5 9 4.7-9 4.7-9-4.7Z"/><path d="m3.5 12.8 8.5 4.4 8.5-4.4"/><path d="m3.5 17.3 8.5 4.4 8.5-4.4"/>'),
  image: svgIcon('<rect x="3.5" y="5" width="17" height="14" rx="2.5"/><circle cx="9" cy="10" r="1.8"/><path d="m5 17.5 4.8-4.3 3.2 2.8 2.7-2.2 3.3 3.2"/>'),
  spark: svgIcon('<path d="M12 3.5 13.8 9l5.5 1.8-5.5 1.8L12 18.1l-1.8-5.5L4.7 10.8 10.2 9Z"/><path d="M18.8 15.8l.8 2.4 2.4.8-2.4.8-.8 2.4-.8-2.4-2.4-.8 2.4-.8Z"/>'),
  shield: svgIcon('<path d="M12 3.5 5 6v5.5c0 4.4 2.9 7.4 7 9 4.1-1.6 7-4.6 7-9V6Z"/><path d="m9.2 11.8 2 2 3.8-4.2"/>'),
  reel: svgIcon('<circle cx="12" cy="12" r="8.6"/><circle cx="12" cy="6.6" r="1.7"/><circle cx="16.7" cy="14.7" r="1.7"/><circle cx="7.3" cy="14.7" r="1.7"/>')
};

/* Deterministic warm gradient per label, so coverless items still look
 * like designed artwork instead of blank boxes. */
function hueOf(label) {
  var hash = 0;
  var text = String(label || "?");
  for (var i = 0; i < text.length; i++) {
    hash = (hash * 31 + text.charCodeAt(i)) % 360;
  }
  return hash;
}
function fallbackStyle(label) {
  var hue = hueOf(label);
  return "background:linear-gradient(155deg,hsl(" + hue + ",62%,34%)," +
    "hsl(" + ((hue + 46) % 360) + ",72%,17%))";
}
function coverHtml(cover, label, cls) {
  var initial = esc(String(label || "?").trim().charAt(0).toUpperCase() || "?");
  var fallback = '<div class="poster-fallback ' + (cls || "") +
    '" style="' + fallbackStyle(label) + '"><span>' + initial + "</span></div>";
  if (!cover) return fallback;
  return '<img class="' + (cls || "") + '" loading="lazy" src="' + esc(cover) +
    '" alt="" onerror="this.outerHTML=\'<div class=&quot;poster-fallback ' +
    esc(cls || "") + '&quot; style=&quot;' + fallbackStyle(label) +
    '&quot;><span>' + initial + '</span></div>\'">';
}
function emptyHtml(icon, title, body, actionHtml) {
  return '<div class="empty"><div class="empty-icon">' + icon + "</div>" +
    "<h3>" + esc(title) + "</h3><p>" + body + "</p>" +
    (actionHtml || "") + "</div>";
}
/* Destructive-action confirmation as a bottom sheet. */
function showConfirm(title, body, confirmLabel, onConfirm) {
  var overlay = document.createElement("div");
  overlay.className = "modal-overlay";
  overlay.innerHTML = '<div class="modal"><div class="sheet-handle"></div>' +
    '<div class="confirm-icon">' + ICONS.trash + "</div>" +
    "<h3>" + esc(title) + '</h3><p class="modal-sub">' + esc(body) + "</p>" +
    '<div class="actions">' +
    '<button class="btn secondary" data-confirm-cancel>Keep it</button>' +
    '<button class="btn danger-solid" data-confirm-yes>' +
    esc(confirmLabel) + "</button></div></div>";
  document.body.appendChild(overlay);
  overlay.addEventListener("click", function (e) {
    if (e.target === overlay) overlay.remove();
  });
  overlay.querySelector("[data-confirm-cancel]").addEventListener("click", function () {
    overlay.remove();
  });
  overlay.querySelector("[data-confirm-yes]").addEventListener("click", function () {
    overlay.remove();
    onConfirm();
  });
}

/* ------------------------------------------------------------------ */
/* Opening pages in the native browser view                            */
/* ------------------------------------------------------------------ */

function siteContextFor(url, siteId, siteName) {
  var domain = domainOf(url);
  var site = null;
  if (siteId) {
    site = state.sites.find(function (s) { return s.id === siteId; }) || null;
  }
  if (!site) {
    site = state.sites.find(function (s) { return domainOf(s.url) === domain; }) || null;
  }
  if (site && domainOf(site.url) === domain) {
    return { siteId: site.id, siteName: site.name };
  }
  return { siteId: "", siteName: siteName && domainOf(url) === domainOf("https://" + siteName)
    ? siteName : domain };
}

function openInBrowser(url, siteId, siteName, bookmarkId) {
  if (!isRecordableUrl(url)) { toast("That page cannot be opened"); return; }
  vibrate(15);
  var context = siteContextFor(url, siteId, siteName);
  syncAdBlockToNative();
  if (window.AndroidBridge && window.AndroidBridge.openSite) {
    window.AndroidBridge.openSite(
      url, context.siteId, context.siteName, bookmarkId || ""
    );
  } else {
    toast("In-app browser is only available in the Android app");
  }
}
function openBookmark(bookmark) {
  if (bookmark) {
    openInBrowser(bookmark.url, bookmark.siteId, bookmark.siteName, bookmark.id);
  }
}
function openHistoryEntry(entry) {
  if (!entry) return;
  var bookmark = state.bookmarks.find(function (b) { return b.url === entry.url; });
  openInBrowser(entry.url, entry.siteId, entry.siteName, bookmark ? bookmark.id : "");
}

/* ------------------------------------------------------------------ */
/* Native callbacks: page visits, history, auto-track, bookmarks       */
/* ------------------------------------------------------------------ */

function applyPageToBookmark(bookmark, payload, now) {
  var changed = false;
  if (payload.url && bookmark.url !== payload.url) {
    bookmark.url = payload.url;
    changed = true;
  }
  if (payload.title && !bookmark.customTitle && bookmark.title !== payload.title) {
    bookmark.title = payload.title;
    changed = true;
  }
  if (payload.cover && bookmark.autoCover !== payload.cover) {
    bookmark.autoCover = payload.cover;
    changed = true;
  }
  if (payload.cover && !bookmark.coverPinned &&
      bookmark.cover !== payload.cover) {
    bookmark.cover = payload.cover;
    changed = true;
  }
  if (changed) bookmark.updatedAt = now;
  return changed;
}

function recordHistory(payload, now) {
  if (!isRecordableUrl(payload.url)) return;
  var context = siteContextFor(payload.url, payload.siteId, payload.siteName);
  var existing = state.history.find(function (entry) {
    return entry.url === payload.url;
  });
  state.history = state.history.filter(function (entry) {
    return entry.url !== payload.url;
  });
  state.history.unshift({
    id: existing ? existing.id : uid("hist"),
    url: payload.url,
    title: payload.title || (existing && existing.title) || payload.url,
    cover: payload.cover || (existing && existing.cover) || "",
    siteId: context.siteId,
    siteName: context.siteName,
    visitedAt: now
  });
  if (state.history.length > HISTORY_CAP) {
    state.history = state.history.slice(0, HISTORY_CAP);
  }
  saveHistory();
}

/* Called by native code whenever a browser page finishes loading, and
 * periodically while it stays open (so single-page sites that change
 * episode without a full reload are still tracked). Repeated identical
 * callbacks are harmless: history dedupes by URL and auto-track only
 * writes when something actually changed. */
window.onNativePage = function (payloadJson) {
  var payload;
  try { payload = JSON.parse(payloadJson); } catch (e) { return; }
  if (!payload || !isRecordableUrl(payload.url)) return;
  var now = Date.now();
  recordHistory(payload, now);
  if (payload.bookmarkId) {
    var bookmark = state.bookmarks.find(function (b) {
      return b.id === payload.bookmarkId;
    });
    if (bookmark && bookmark.autoTrack !== false) {
      if (applyPageToBookmark(bookmark, payload, now)) saveBookmarks();
    }
  }
};

/* Called by the native toolbar Bookmark / Update buttons. */
window.onNativeBookmark = function (payloadJson) {
  var payload;
  try { payload = JSON.parse(payloadJson); } catch (e) { return; }
  if (!payload || !isRecordableUrl(payload.url)) return;
  var now = Date.now();
  recordHistory(payload, now);

  var target = null;
  if (payload.mode === "update" && payload.bookmarkId) {
    target = state.bookmarks.find(function (b) {
      return b.id === payload.bookmarkId;
    }) || null;
  }
  if (!target) {
    target = state.bookmarks.find(function (b) {
      return b.url === payload.url;
    }) || null;
  }
  if (target) {
    applyPageToBookmark(target, payload, now);
    target.updatedAt = now;
  } else {
    var context = siteContextFor(payload.url, payload.siteId, payload.siteName);
    target = {
      id: uid("bm"),
      siteId: context.siteId,
      siteName: context.siteName,
      url: payload.url,
      title: payload.title || payload.url,
      cover: payload.cover || "",
      autoCover: payload.cover || "",
      coverPinned: false,
      categoryId: "",
      autoTrack: true,
      customTitle: false,
      addedAt: now,
      updatedAt: now
    };
    state.bookmarks.unshift(target);
  }
  saveBookmarks();
  /* From now on this browser session auto-tracks this bookmark, so
   * moving to the next episode moves the Library entry with you. */
  try {
    if (window.AndroidBridge && window.AndroidBridge.setBookmarkContext) {
      window.AndroidBridge.setBookmarkContext(target.id);
    }
  } catch (e) {}
};

/* ------------------------------------------------------------------ */
/* Navigation                                                          */
/* ------------------------------------------------------------------ */

function setTab(tab) {
  state.tab = tab;
  document.querySelectorAll(".tab").forEach(function (el) {
    el.classList.toggle("active", el.dataset.tab === tab);
  });
  render();
}
document.querySelectorAll(".tab").forEach(function (el) {
  el.addEventListener("click", function () { setTab(el.dataset.tab); });
});
window.handleAndroidBack = function () {
  var modal = document.querySelector(".modal-overlay");
  if (modal) { modal.remove(); return "HANDLED"; }
  if (state.tab !== "home") { setTab("home"); return "HANDLED"; }
  return "EXIT";
};

function render() {
  if (state.tab === "library") renderLibrary();
  else if (state.tab === "sites") renderSites();
  else if (state.tab === "history") renderHistory();
  else renderHome();
  viewEl.scrollTop = 0;
  viewEl.classList.remove("enter");
  void viewEl.offsetWidth; /* restart the entrance animation */
  viewEl.classList.add("enter");
}

/* ------------------------------------------------------------------ */
/* Home: Continue, My Sites, Library, History                          */
/* ------------------------------------------------------------------ */

function continueItems() {
  var items = [];
  var seen = {};
  state.bookmarks.slice()
    .sort(function (a, b) { return (b.updatedAt || 0) - (a.updatedAt || 0); })
    .forEach(function (b) {
      if (seen[b.url]) return;
      seen[b.url] = true;
      items.push({ kind: "bookmark", id: b.id, url: b.url, title: b.title,
        cover: b.cover, siteName: b.siteName, at: b.updatedAt || b.addedAt,
        category: b.categoryId ? categoryName(b.categoryId) : "" });
    });
  state.history.forEach(function (entry) {
    if (seen[entry.url]) return;
    seen[entry.url] = true;
    items.push({ kind: "history", id: entry.id, url: entry.url,
      title: entry.title, cover: entry.cover, siteName: entry.siteName,
      at: entry.visitedAt });
  });
  return items.sort(function (a, b) { return b.at - a.at; }).slice(0, 12);
}

function continueCardHtml(item) {
  return '<div class="card" data-continue-kind="' + esc(item.kind) +
    '" data-continue-id="' + esc(item.id) + '">' +
    '<div class="poster">' +
    coverHtml(item.cover, item.siteName || item.title, "") +
    (item.category
      ? '<span class="poster-chip">' + esc(item.category) + "</span>" : "") +
    '<span class="poster-title">' + esc(item.title) + "</span>" +
    '<span class="play-badge">' + ICONS.play + "</span></div>" +
    '<div class="card-meta">' + esc(item.siteName || domainOf(item.url)) +
    " · " + esc(timeAgo(item.at)) + "</div></div>";
}

function bindContinue(container) {
  container.querySelectorAll("[data-continue-id]").forEach(function (el) {
    el.addEventListener("click", function () {
      if (el.dataset.continueKind === "bookmark") {
        openBookmark(state.bookmarks.find(function (b) {
          return b.id === el.dataset.continueId;
        }));
      } else {
        openHistoryEntry(state.history.find(function (entry) {
          return entry.id === el.dataset.continueId;
        }));
      }
    });
  });
}

function sectionHeader(title, tab) {
  return '<div class="section-head"><h2 class="row-title">' + esc(title) +
    '</h2><button class="see-all" data-goto-tab="' + esc(tab) +
    '">See all ' + ICONS.chevron + "</button></div>";
}
function bindSectionHeaders(container) {
  container.querySelectorAll("[data-goto-tab]").forEach(function (el) {
    el.addEventListener("click", function () { setTab(el.dataset.gotoTab); });
  });
}

function renderHome() {
  var isFresh = !state.sites.length && !state.bookmarks.length &&
    !state.history.length;
  if (isFresh) {
    viewEl.innerHTML =
      '<div class="hero"><div class="hero-icon">' + ICONS.reel + "</div>" +
      "<h1>Your sites.<br>Your library. <em>Your place, kept.</em></h1>" +
      "<p>Add the websites you watch on and they open inside OpenReel, " +
      "through all their pages — popups and external-app redirects " +
      "blocked. Bookmark the exact page you are on and OpenReel keeps " +
      "it updated as you move to the next episode.</p>" +
      '<button class="btn" data-goto-tab="sites">' + ICONS.plus +
      "Add your first site</button></div>" +
      '<div class="steps">' +
      '<div class="step"><span class="step-num">1</span><div>' +
      "<b>Add a site</b><span>Paste any website address in My Sites. " +
      "It loads normally, exactly as itself.</span></div></div>" +
      '<div class="step"><span class="step-num">2</span><div>' +
      "<b>Bookmark your page</b><span>On the episode you are watching, " +
      "tap Bookmark in the toolbar. It lands in your Library with " +
      "its cover.</span></div></div>" +
      '<div class="step"><span class="step-num">3</span><div>' +
      "<b>Pick up where you left off</b><span>Auto-track follows you " +
      "to the latest episode, so one tap in Library or Continue " +
      "resumes the exact page.</span></div></div></div>";
    bindSectionHeaders(viewEl);
    return;
  }

  var html = '<div class="page-head"><div class="page-title">Welcome back</div>' +
    '<div class="stat-row">' +
    '<span class="stat-chip">' + ICONS.globe + "<b>" + state.sites.length +
    "</b> sites</span>" +
    '<span class="stat-chip">' + ICONS.bookmark + "<b>" +
    state.bookmarks.length + "</b> in library</span>" +
    '<span class="stat-chip">' + ICONS.clock + "<b>" + state.history.length +
    "</b> in history</span></div></div>";
  var cont = continueItems();
  if (cont.length) {
    html += '<h2 class="row-title">Continue</h2><div class="row">' +
      cont.map(continueCardHtml).join("") + "</div>";
  }
  if (state.sites.length) {
    html += sectionHeader("My Sites", "sites") + '<div class="row">' +
      state.sites.map(function (site) {
        return '<div class="card site-card" data-open-site="' + esc(site.id) + '">' +
          '<div class="poster">' + coverHtml("", site.name, "") +
          '<span class="poster-title">' + esc(site.name) + "</span></div>" +
          '<div class="card-meta">' + esc(domainOf(site.url)) + "</div></div>";
      }).join("") + "</div>";
  }
  if (state.bookmarks.length) {
    html += sectionHeader("Library", "library") +
      state.bookmarks.slice()
        .sort(function (a, b) { return (b.updatedAt || 0) - (a.updatedAt || 0); })
        .slice(0, 3).map(bookmarkRowHtml).join("");
  }
  if (state.history.length) {
    html += sectionHeader("History", "history") +
      state.history.slice(0, 3).map(historyRowHtml).join("");
  }
  viewEl.innerHTML = html;
  bindContinue(viewEl);
  bindSectionHeaders(viewEl);
  bindSiteOpeners(viewEl);
  bindBookmarks(viewEl);
  bindHistoryRows(viewEl);
}

/* ------------------------------------------------------------------ */
/* My Sites                                                            */
/* ------------------------------------------------------------------ */

function bindSiteOpeners(container) {
  container.querySelectorAll("[data-open-site]").forEach(function (el) {
    el.addEventListener("click", function () {
      var site = state.sites.find(function (s) { return s.id === el.dataset.openSite; });
      if (site) openInBrowser(site.url, site.id, site.name, "");
    });
  });
}

function renderSites() {
  viewEl.innerHTML =
    '<div class="page-head"><div class="page-title">My Sites</div>' +
    '<p class="page-sub">Your personal sources. Each site loads normally ' +
    "inside OpenReel, through all its pages and layers.</p></div>" +
    '<div class="adblock-card">' +
    '<label class="switch-row adblock-row"><span class="switch-text">' +
    "<b>Ad blocker</b><span>Blocks ad networks, popunders, redirect " +
    "hops and fake dialogs while you browse. The browser toolbar " +
    "shows how many were blocked.</span></span>" +
    '<span class="switch"><input type="checkbox" id="adblock-toggle"' +
    (state.adBlock ? " checked" : "") +
    '><span class="track"></span></span></label></div>' +
    '<div class="hint-card">' + ICONS.shield +
    "<span>Popups and external-app redirects are blocked while you " +
    "browse. Tap <b>Bookmark</b> in the browser toolbar to save the " +
    "exact page you are on to your Library.</span></div>" +
    '<div class="search-box"><input id="site-url" type="url" ' +
    'placeholder="example.com" autocomplete="off" autocapitalize="none">' +
    '<button class="btn" id="site-add">' + ICONS.plus + "Add</button></div>" +
    '<div id="site-list"></div>';

  function addSite() {
    var input = document.getElementById("site-url");
    var url = normalizeSiteUrl(input.value);
    if (!url) { toast("Enter a valid website address"); return; }
    var existing = state.sites.find(function (s) { return s.url === url; });
    if (existing) { toast("That site is already added"); return; }
    state.sites.unshift({
      id: uid("site"), name: domainOf(url), url: url, addedAt: Date.now()
    });
    saveSites();
    toast("Site added");
    renderSites();
  }
  document.getElementById("adblock-toggle").addEventListener("change", function (e) {
    setAdBlockEnabled(e.target.checked);
  });
  document.getElementById("site-add").addEventListener("click", addSite);
  document.getElementById("site-url").addEventListener("keydown", function (e) {
    if (e.key === "Enter") addSite();
  });

  var listEl = document.getElementById("site-list");
  if (!state.sites.length) {
    listEl.innerHTML = emptyHtml(ICONS.globe, "No sites yet",
      "Add your first website above — it becomes a personal source " +
      "that opens inside OpenReel.");
    return;
  }
  listEl.innerHTML = state.sites.map(function (site) {
    var count = state.bookmarks.filter(function (b) {
      return b.siteId === site.id;
    }).length;
    var initial = esc(site.name.trim().charAt(0).toUpperCase() || "?");
    return '<div class="list-item"><div class="site-row">' +
      '<div class="site-avatar" style="' + fallbackStyle(site.name) + '">' +
      initial + '</div><div class="site-main">' +
      '<div class="site-name">' + esc(site.name) + "</div>" +
      '<div class="site-url">' + esc(domainOf(site.url)) + "</div>" +
      (count
        ? '<div class="tag-row"><span class="tag accent">' + ICONS.bookmark +
          count + " bookmark" + (count === 1 ? "" : "s") + "</span></div>"
        : "") +
      '</div></div><div class="actions">' +
      '<button class="btn small" data-open-site="' + esc(site.id) + '">' +
      ICONS.play + "Open</button>" +
      '<button class="btn secondary small" data-rename-site="' + esc(site.id) +
      '">' + ICONS.pencil + "Rename</button>" +
      '<button class="btn danger small" data-delete-site="' + esc(site.id) +
      '">' + ICONS.trash + "Delete</button>" +
      "</div></div>";
  }).join("");

  bindSiteOpeners(listEl);
  listEl.querySelectorAll("[data-rename-site]").forEach(function (el) {
    el.addEventListener("click", function () {
      var site = state.sites.find(function (s) { return s.id === el.dataset.renameSite; });
      if (site) showRenameModal("Rename site", site.name, function (name) {
        site.name = name;
        state.bookmarks.forEach(function (b) {
          if (b.siteId === site.id) b.siteName = name;
        });
        saveSites();
        saveBookmarks();
        renderSites();
      });
    });
  });
  listEl.querySelectorAll("[data-delete-site]").forEach(function (el) {
    el.addEventListener("click", function () {
      var site = state.sites.find(function (x) {
        return x.id === el.dataset.deleteSite;
      });
      if (!site) return;
      showConfirm("Delete " + site.name + "?",
        "The site is removed from My Sites. Its bookmarks and history " +
        "are kept.", "Delete site", function () {
          state.sites = state.sites.filter(function (x) {
            return x.id !== site.id;
          });
          saveSites();
          toast("Site deleted (bookmarks and history kept)");
          renderSites();
        });
    });
  });
}

/* ------------------------------------------------------------------ */
/* Library                                                             */
/* ------------------------------------------------------------------ */

function bookmarkRowHtml(b) {
  var auto = b.autoTrack !== false;
  var category = b.categoryId ? categoryName(b.categoryId) : "";
  return '<div class="bookmark-row">' +
    '<div class="thumb" data-open-bookmark="' + esc(b.id) + '">' +
    coverHtml(b.cover, b.siteName, "") + "</div>" +
    '<div class="bookmark-main">' +
    '<div class="bookmark-title" data-open-bookmark="' + esc(b.id) + '">' +
    esc(b.title) + "</div>" +
    '<div class="card-meta">' + esc(b.siteName || domainOf(b.url)) +
    " · updated " + esc(timeAgo(b.updatedAt || b.addedAt)) + "</div>" +
    '<div class="card-meta url-meta">' + esc(b.url) + "</div>" +
    '<div class="tag-row">' +
    (category
      ? '<span class="tag accent">' + ICONS.layers + esc(category) + "</span>"
      : "") +
    (b.coverPinned
      ? '<span class="tag pinned">' + ICONS.pin + "Manual cover</span>" : "") +
    (auto ? '<span class="tag">' + ICONS.clock + "Auto-tracking</span>" : "") +
    "</div>" +
    '<div class="actions">' +
    '<button class="btn small" data-open-bookmark="' + esc(b.id) + '">' +
    ICONS.play + "Resume</button>" +
    '<button class="btn secondary small" data-edit-bookmark="' + esc(b.id) +
    '">' + ICONS.pencil + "Edit</button>" +
    '<button class="btn danger small" data-delete-bookmark="' + esc(b.id) +
    '">' + ICONS.trash + "Delete</button>" +
    "</div>" +
    '<label class="switch-row"><span class="switch-text">' +
    "<b>Auto-track latest page</b>" +
    "<span>Library follows you to the newest episode</span></span>" +
    '<span class="switch"><input type="checkbox" data-autotrack="' +
    esc(b.id) + '"' + (auto ? " checked" : "") +
    '><span class="track"></span></span></label>' +
    "</div></div>";
}

function bindBookmarks(container) {
  container.querySelectorAll("[data-open-bookmark]").forEach(function (el) {
    el.addEventListener("click", function () {
      openBookmark(state.bookmarks.find(function (b) {
        return b.id === el.dataset.openBookmark;
      }));
    });
  });
  container.querySelectorAll("[data-edit-bookmark]").forEach(function (el) {
    el.addEventListener("click", function () {
      var b = state.bookmarks.find(function (x) {
        return x.id === el.dataset.editBookmark;
      });
      if (b) showBookmarkEditModal(b);
    });
  });
  container.querySelectorAll("[data-delete-bookmark]").forEach(function (el) {
    el.addEventListener("click", function () {
      var bookmark = state.bookmarks.find(function (x) {
        return x.id === el.dataset.deleteBookmark;
      });
      if (!bookmark) return;
      showConfirm("Delete this bookmark?",
        "\u201C" + bookmark.title + "\u201D will be removed from your " +
        "Library. Your history is not affected.", "Delete bookmark",
        function () {
          state.bookmarks = state.bookmarks.filter(function (x) {
            return x.id !== bookmark.id;
          });
          saveBookmarks();
          toast("Bookmark deleted");
          render();
        });
    });
  });
  container.querySelectorAll("[data-autotrack]").forEach(function (el) {
    el.addEventListener("change", function () {
      var b = state.bookmarks.find(function (x) { return x.id === el.dataset.autotrack; });
      if (!b) return;
      b.autoTrack = el.checked;
      saveBookmarks();
      toast(el.checked
        ? "Auto-track on: Library follows your latest page"
        : "Auto-track off: bookmark stays on this page");
    });
  });
}

function libraryChipsHtml() {
  function countFor(value) {
    if (value === "all") return state.bookmarks.length;
    if (value === "none") {
      return state.bookmarks.filter(function (b) { return !b.categoryId; }).length;
    }
    return state.bookmarks.filter(function (b) {
      return b.categoryId === value;
    }).length;
  }
  function chip(value, label) {
    return '<button class="chip' +
      (state.libraryFilter === value ? " active" : "") +
      '" data-library-filter="' + esc(value) + '">' + esc(label) +
      '<span class="count">' + countFor(value) + "</span></button>";
  }
  var html = '<div class="chip-row">' + chip("all", "All");
  state.categories.forEach(function (category) {
    html += chip(category.id, category.name);
  });
  html += chip("none", "Uncategorized");
  html += '<button class="chip add" id="category-add">' + ICONS.plus +
    "Category</button></div>";
  var selected = state.categories.find(function (c) {
    return c.id === state.libraryFilter;
  });
  if (selected) {
    html += '<div class="category-actions">' +
      '<button class="btn secondary small" id="category-rename">' +
      ICONS.pencil + "Rename category</button>" +
      '<button class="btn danger small" id="category-delete">' +
      ICONS.trash + "Delete category</button>" +
      "</div>";
  }
  return html;
}

function bindLibraryChips(container) {
  container.querySelectorAll("[data-library-filter]").forEach(function (el) {
    el.addEventListener("click", function () {
      state.libraryFilter = el.dataset.libraryFilter;
      renderLibrary();
    });
  });
  var add = document.getElementById("category-add");
  if (add) add.addEventListener("click", function () {
    showRenameModal("New category", "", function (name) {
      var category = findOrCreateCategory(name);
      state.libraryFilter = category.id;
      renderLibrary();
    });
  });
  var rename = document.getElementById("category-rename");
  if (rename) rename.addEventListener("click", function () {
    var category = state.categories.find(function (c) {
      return c.id === state.libraryFilter;
    });
    if (category) showRenameModal("Rename category", category.name, function (name) {
      category.name = name;
      saveCategories();
      renderLibrary();
    });
  });
  var del = document.getElementById("category-delete");
  if (del) del.addEventListener("click", function () {
    var category = state.categories.find(function (c) {
      return c.id === state.libraryFilter;
    });
    if (!category) return;
    showConfirm("Delete \u201C" + category.name + "\u201D?",
      "The category is removed. Its bookmarks are kept and become " +
      "uncategorized.", "Delete category", function () {
        state.categories = state.categories.filter(function (c) {
          return c.id !== category.id;
        });
        state.bookmarks.forEach(function (b) {
          if (b.categoryId === category.id) b.categoryId = "";
        });
        saveCategories();
        saveBookmarks();
        state.libraryFilter = "all";
        toast("Category deleted (bookmarks kept)");
        renderLibrary();
      });
  });
}

function findOrCreateCategory(name) {
  var clean = String(name || "").trim();
  var existing = state.categories.find(function (c) {
    return c.name.toLowerCase() === clean.toLowerCase();
  });
  if (existing) return existing;
  var category = { id: uid("cat"), name: clean };
  state.categories.push(category);
  saveCategories();
  return category;
}

function renderLibrary() {
  var header = '<div class="page-head"><div class="page-title">Library</div>' +
    '<p class="page-sub">Everything you bookmarked, always pointing at ' +
    "the latest page you reached.</p></div>" + libraryChipsHtml();
  if (!state.bookmarks.length) {
    viewEl.innerHTML = header + emptyHtml(ICONS.bookmark,
      "No bookmarks yet",
      "Open a site from My Sites, go to the page you want to keep — " +
      "like the latest episode — and tap Bookmark in the browser toolbar.",
      '<br><button class="btn" data-goto-tab="sites">' + ICONS.globe +
      "Go to My Sites</button>");
    bindSectionHeaders(viewEl);
    bindLibraryChips(viewEl);
    return;
  }
  var visible = state.bookmarks.filter(function (b) {
    if (state.libraryFilter === "all") return true;
    if (state.libraryFilter === "none") return !b.categoryId;
    return b.categoryId === state.libraryFilter;
  });
  if (!visible.length) {
    viewEl.innerHTML = header + emptyHtml(ICONS.layers,
      "Nothing in this category yet",
      "Use Edit on any bookmark to assign it to this category.");
    bindLibraryChips(viewEl);
    return;
  }
  var groups = {};
  var order = [];
  visible.slice()
    .sort(function (a, b) { return (b.updatedAt || 0) - (a.updatedAt || 0); })
    .forEach(function (b) {
      var key = b.siteName || domainOf(b.url);
      if (!groups[key]) { groups[key] = []; order.push(key); }
      groups[key].push(b);
    });
  viewEl.innerHTML = header +
    order.map(function (siteName) {
      return '<h2 class="row-title group-title">' + esc(siteName) + "</h2>" +
        groups[siteName].map(bookmarkRowHtml).join("");
    }).join("");
  bindLibraryChips(viewEl);
  bindBookmarks(viewEl);
}

/* ------------------------------------------------------------------ */
/* History                                                             */
/* ------------------------------------------------------------------ */

function historyRowHtml(entry) {
  return '<div class="bookmark-row">' +
    '<div class="thumb" data-open-history="' + esc(entry.id) + '">' +
    coverHtml(entry.cover, entry.siteName, "") + "</div>" +
    '<div class="bookmark-main">' +
    '<div class="bookmark-title" data-open-history="' + esc(entry.id) + '">' +
    esc(entry.title) + "</div>" +
    '<div class="card-meta">' + esc(entry.siteName || domainOf(entry.url)) +
    " · " + esc(timeAgo(entry.visitedAt)) + "</div>" +
    '<div class="card-meta url-meta">' + esc(entry.url) + "</div>" +
    '<div class="actions">' +
    '<button class="btn small" data-open-history="' + esc(entry.id) + '">' +
    ICONS.play + "Open</button>" +
    '<button class="btn danger small" data-delete-history="' + esc(entry.id) +
    '">' + ICONS.trash + "Remove</button>" +
    "</div></div></div>";
}

function bindHistoryRows(container) {
  container.querySelectorAll("[data-open-history]").forEach(function (el) {
    el.addEventListener("click", function () {
      openHistoryEntry(state.history.find(function (entry) {
        return entry.id === el.dataset.openHistory;
      }));
    });
  });
  container.querySelectorAll("[data-delete-history]").forEach(function (el) {
    el.addEventListener("click", function () {
      state.history = state.history.filter(function (entry) {
        return entry.id !== el.dataset.deleteHistory;
      });
      saveHistory();
      toast("History entry deleted");
      render();
    });
  });
}

function dayLabel(ts) {
  var date = new Date(ts);
  var today = new Date();
  var yesterday = new Date(today.getTime() - 86400000);
  function sameDay(a, b) {
    return a.getFullYear() === b.getFullYear() &&
      a.getMonth() === b.getMonth() && a.getDate() === b.getDate();
  }
  if (sameDay(date, today)) return "Today";
  if (sameDay(date, yesterday)) return "Yesterday";
  return date.toLocaleDateString();
}

function renderHistory() {
  if (!state.history.length) {
    viewEl.innerHTML =
      '<div class="page-head"><div class="page-title">History</div></div>' +
      emptyHtml(ICONS.clock, "Nothing here yet",
        "Pages you open inside OpenReel are recorded here automatically, " +
        "so you can jump straight back to any of them.");
    return;
  }
  var groups = {};
  var order = [];
  state.history.forEach(function (entry) {
    var key = dayLabel(entry.visitedAt);
    if (!groups[key]) { groups[key] = []; order.push(key); }
    groups[key].push(entry);
  });
  viewEl.innerHTML =
    '<div class="section-head"><div><div class="page-title">History</div>' +
    '<p class="page-sub">Every page you opened, newest first.</p></div>' +
    '<button class="btn danger small" id="history-clear">' + ICONS.trash +
    "Clear all</button></div>" +
    order.map(function (day) {
      return '<h2 class="row-title group-title">' + esc(day) + "</h2>" +
        groups[day].map(historyRowHtml).join("");
    }).join("");
  bindHistoryRows(viewEl);
  document.getElementById("history-clear").addEventListener("click", function () {
    showConfirm("Clear all history?",
      "Every recorded page is removed. Your Library bookmarks are " +
      "not affected.", "Clear history", function () {
        state.history = [];
        saveHistory();
        toast("History cleared");
        renderHistory();
      });
  });
}

/* ------------------------------------------------------------------ */
/* Bookmark edit: title, category, manual (pinned) cover               */
/* ------------------------------------------------------------------ */

function seenCovers() {
  var covers = [];
  var seen = {};
  function add(cover) {
    if (cover && !seen[cover]) { seen[cover] = true; covers.push(cover); }
  }
  state.bookmarks.forEach(function (b) { add(b.cover); add(b.autoCover); });
  state.history.forEach(function (entry) { add(entry.cover); });
  return covers.slice(0, 24);
}

function showBookmarkEditModal(bookmark) {
  var pendingCover = bookmark.cover || "";
  var pendingPinned = !!bookmark.coverPinned;
  var overlay = document.createElement("div");
  overlay.className = "modal-overlay";
  var options = '<option value="">No category</option>' +
    state.categories.map(function (category) {
      return '<option value="' + esc(category.id) + '"' +
        (bookmark.categoryId === category.id ? " selected" : "") + ">" +
        esc(category.name) + "</option>";
    }).join("");
  var covers = seenCovers();
  overlay.innerHTML =
    '<div class="modal edit-modal"><div class="sheet-handle"></div>' +
    "<h3>Edit bookmark</h3>" +
    '<p class="modal-sub">' + esc(bookmark.siteName || domainOf(bookmark.url)) +
    " · updated " + esc(timeAgo(bookmark.updatedAt || bookmark.addedAt)) + "</p>" +
    '<label class="field-label">Title</label>' +
    '<input id="edit-title" type="text" value="' + esc(bookmark.title) + '">' +
    '<label class="field-label">Category</label>' +
    '<select id="edit-category">' + options + "</select>" +
    '<div style="height:9px"></div>' +
    '<input id="edit-new-category" type="text" ' +
    'placeholder="…or type a new category">' +
    '<label class="field-label">Cover</label>' +
    '<div class="cover-edit">' +
    '<div class="cover-preview" id="edit-cover-preview"></div>' +
    '<div class="cover-options">' +
    '<div class="search-box"><input id="edit-cover-url" type="url" ' +
    'placeholder="Paste image URL"><button class="btn secondary small" ' +
    'id="edit-cover-use-url">Use</button></div>' +
    '<label class="btn secondary small file-btn">' + ICONS.image +
    "Pick from gallery" +
    '<input id="edit-cover-file" type="file" accept="image/*" hidden></label>' +
    '<button class="btn ghost small" id="edit-cover-auto">' +
    "Reset to auto cover</button>" +
    "</div></div>" +
    (covers.length
      ? '<label class="field-label">Or pick a cover you have seen</label>' +
        '<div class="cover-grid">' + covers.map(function (cover, i) {
            return '<img data-seen-cover="' + i + '" src="' + esc(cover) +
              '" alt="" onerror="this.remove()">';
          }).join("") + "</div>"
      : "") +
    '<label class="switch-row"><span class="switch-text">' +
    "<b>Auto-track latest page</b>" +
    "<span>When on, this bookmark follows you to the newest page " +
    "you reach. A manual cover stays pinned either way.</span></span>" +
    '<span class="switch"><input type="checkbox" id="edit-autotrack"' +
    (bookmark.autoTrack !== false ? " checked" : "") +
    '><span class="track"></span></span></label>' +
    '<div class="actions">' +
    '<button class="btn secondary" id="edit-cancel">Cancel</button>' +
    '<button class="btn" id="edit-save">' + ICONS.check + "Save changes</button>" +
    "</div></div>";
  document.body.appendChild(overlay);

  var preview = overlay.querySelector("#edit-cover-preview");
  function refreshPreview() {
    preview.innerHTML = '<div class="preview-frame">' +
      coverHtml(pendingCover, bookmark.siteName, "preview-cover") + "</div>" +
      '<div class="card-meta">' +
      (pendingPinned
        ? "Manual cover — pinned, auto-track will not overwrite it"
        : "Auto cover from the page") + "</div>";
  }
  refreshPreview();

  overlay.querySelector("#edit-cover-use-url").addEventListener("click", function () {
    var url = overlay.querySelector("#edit-cover-url").value.trim();
    if (!/^https?:\/\//i.test(url)) {
      toast("Paste a valid image URL");
      return;
    }
    pendingCover = url;
    pendingPinned = true;
    refreshPreview();
  });

  overlay.querySelector("#edit-cover-file").addEventListener("change", function (e) {
    var file = e.target.files && e.target.files[0];
    if (!file) return;
    var reader = new FileReader();
    reader.onload = function () {
      var img = new Image();
      img.onload = function () {
        var scale = Math.min(1, 400 / img.width);
        var canvas = document.createElement("canvas");
        canvas.width = Math.max(1, Math.round(img.width * scale));
        canvas.height = Math.max(1, Math.round(img.height * scale));
        canvas.getContext("2d").drawImage(img, 0, 0, canvas.width, canvas.height);
        pendingCover = canvas.toDataURL("image/jpeg", 0.82);
        pendingPinned = true;
        refreshPreview();
      };
      img.onerror = function () { toast("Could not read that image"); };
      img.src = reader.result;
    };
    reader.onerror = function () { toast("Could not read that image"); };
    reader.readAsDataURL(file);
  });

  overlay.querySelectorAll("[data-seen-cover]").forEach(function (el) {
    el.addEventListener("click", function () {
      pendingCover = covers[Number(el.dataset.seenCover)];
      pendingPinned = true;
      refreshPreview();
    });
  });

  overlay.querySelector("#edit-cover-auto").addEventListener("click", function () {
    pendingPinned = false;
    pendingCover = bookmark.autoCover || bookmark.cover || "";
    refreshPreview();
    toast("Cover reset to auto");
  });

  overlay.addEventListener("click", function (e) {
    if (e.target === overlay) overlay.remove();
  });
  overlay.querySelector("#edit-cancel").addEventListener("click", function () {
    overlay.remove();
  });
  overlay.querySelector("#edit-save").addEventListener("click", function () {
    var title = overlay.querySelector("#edit-title").value.trim();
    if (title && title !== bookmark.title) {
      bookmark.title = title;
      bookmark.customTitle = true;
    }
    var newCategory = overlay.querySelector("#edit-new-category").value.trim();
    if (newCategory) {
      bookmark.categoryId = findOrCreateCategory(newCategory).id;
    } else {
      bookmark.categoryId = overlay.querySelector("#edit-category").value;
    }
    bookmark.cover = pendingCover;
    bookmark.coverPinned = pendingPinned;
    bookmark.autoTrack =
      overlay.querySelector("#edit-autotrack").checked;
    if (!saveBookmarks()) {
      toast("Storage is full — try a smaller cover image");
      return;
    }
    overlay.remove();
    toast("Bookmark updated");
    render();
  });
}

/* ------------------------------------------------------------------ */
/* Rename modal                                                        */
/* ------------------------------------------------------------------ */

function showRenameModal(heading, current, onSave) {
  var overlay = document.createElement("div");
  overlay.className = "modal-overlay";
  overlay.innerHTML = '<div class="modal"><div class="sheet-handle"></div>' +
    "<h3>" + esc(heading) + "</h3>" +
    '<label class="field-label">Name</label>' +
    '<input id="rename-input" type="text" value="' + esc(current) + '">' +
    '<div class="actions">' +
    '<button class="btn secondary" id="rename-cancel">Cancel</button>' +
    '<button class="btn" id="rename-save">' + ICONS.check +
    "Save</button></div></div>";
  document.body.appendChild(overlay);
  var input = overlay.querySelector("#rename-input");
  input.focus();
  input.select();
  overlay.addEventListener("click", function (e) {
    if (e.target === overlay) overlay.remove();
  });
  overlay.querySelector("#rename-cancel").addEventListener("click", function () {
    overlay.remove();
  });
  function save() {
    var name = input.value.trim();
    overlay.remove();
    if (name) onSave(name);
  }
  overlay.querySelector("#rename-save").addEventListener("click", save);
  input.addEventListener("keydown", function (e) {
    if (e.key === "Enter") save();
  });
}

/* ------------------------------------------------------------------ */
/* Boot                                                                */
/* ------------------------------------------------------------------ */

syncAdBlockToNative();
render();
