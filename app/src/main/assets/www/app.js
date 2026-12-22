
(function () {
  "use strict";

  const Native = window.OpenReelNative || null;

  let state = {
    sites: [],
    bookmarks: [],
    categories: [],
    history: [],
    adReports: [],
    settings: {
      adBlockGlobal: true,
      adBlockDisabledDomains: [],
      autoUpdateLists: true,
      desktopModeDefault: false,
      onboardingDone: false
    }
  };

  let filterStatus = {
    isUpdating: false,
    totalRules: 0,
    domainRules: 0,
    urlRules: 0,
    cosmeticRules: 0,
    lists: []
  };

  let activeTab = "home";
  let librarySearch = "";
  let libraryCategory = "all";
  let libraryGroupBy = "none"; // none | category | site
  let historySearch = "";
  let toastTimer = null;

  const screenHost = document.getElementById("screenHost");
  const sheetBackdrop = document.getElementById("sheetBackdrop");
  const sheetContent = document.getElementById("sheetContent");
  const toastEl = document.getElementById("toast");
  const headerShieldBtn = document.getElementById("btnHeaderShield");
  const headerShieldText = document.getElementById("headerShieldText");
  const headerSubtitle = document.getElementById("headerSubtitle");

  function esc(str) {
    return String(str || "")
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;")
      .replace(/'/g, "&#39;");
  }

  function showToast(msg) {
    toastEl.textContent = msg;
    toastEl.classList.add("show");
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => toastEl.classList.remove("show"), 2200);
  }

  function formatRelativeTime(ts) {
    if (!ts) return "Never";
    const diff = Date.now() - ts;
    if (diff < 60000) return "Just now";
    if (diff < 3600000) return Math.floor(diff / 60000) + "m ago";
    if (diff < 86400000) return Math.floor(diff / 3600000) + "h ago";
    return new Date(ts).toLocaleDateString(undefined, { month: "short", day: "numeric" });
  }

  function formatDayGroup(ts) {
    const d = new Date(ts);
    const today = new Date();
    const yesterday = new Date(Date.now() - 86400000);
    if (d.toDateString() === today.toDateString()) return "Today";
    if (d.toDateString() === yesterday.toDateString()) return "Yesterday";
    return d.toLocaleDateString(undefined, { weekday: "short", month: "short", day: "numeric" });
  }

  function gradientForText(seed) {
    const pairs = [
      ["#252A41", "#141724"],
      ["#2E223B", "#15121F"],
      ["#1C2F38", "#101A21"],
      ["#35261A", "#191310"],
      ["#1E2E2B", "#101918"],
      ["#2D1F2E", "#161118"]
    ];
    let h = 0;
    const s = String(seed || "openreel");
    for (let i = 0; i < s.length; i++) h = ((h << 5) - h) + s.charCodeAt(i);
    const pair = pairs[Math.abs(h) % pairs.length];
    return `linear-gradient(155deg, ${pair[0]}, ${pair[1]})`;
  }

  function loadState() {
    if (Native) {
      try {
        state = JSON.parse(Native.getState());
      } catch (e) {}
      try {
        filterStatus = JSON.parse(Native.getFilterStatus());
      } catch (e) {}
    }
    updateHeader();
    render();
    if (!state.settings.onboardingDone) {
      openOnboardingSheet();
    }
  }

  window.onNativeStateUpdated = function () {
    if (Native) {
      try { state = JSON.parse(Native.getState()); } catch (e) {}
    }
    updateHeader();
    render();
  };

  window.onNativeFilterStatusUpdated = function () {
    if (Native) {
      try { filterStatus = JSON.parse(Native.getFilterStatus()); } catch (e) {}
    }
    updateHeader();
    if (activeTab === "settings") render();
  };

  window.__openReelHandleBack = function () {
    if (!sheetBackdrop.hidden) {
      closeSheet();
      return true;
    }
    if (activeTab !== "home") {
      switchTab("home");
      return true;
    }
    return false;
  };

  function updateHeader() {
    const on = !!state.settings.adBlockGlobal;
    headerShieldBtn.classList.toggle("off", !on);
    headerShieldText.textContent = on ? "Shield ON" : "Shield OFF";
    const subtitles = {
      home: "Personal Cinema Library",
      library: `${state.bookmarks.length} Saved Titles`,
      sites: `${state.sites.length} Websites`,
      history: `${state.history.length} Recent Pages`,
      settings: `${(filterStatus.totalRules || 0).toLocaleString()} Shield Rules`
    };
    headerSubtitle.textContent = subtitles[activeTab] || "Personal Cinema Library";
  }

  function openSheet(html) {
    sheetContent.innerHTML = html;
    sheetBackdrop.hidden = false;
  }

  function closeSheet() {
    sheetBackdrop.hidden = true;
    sheetContent.innerHTML = "";
  }

  sheetBackdrop.addEventListener("click", (e) => {
    if (e.target === sheetBackdrop) closeSheet();
  });

  function switchTab(tab) {
    activeTab = tab;
    document.querySelectorAll(".nav-item").forEach((btn) => {
      btn.classList.toggle("active", btn.dataset.tab === tab);
    });
    updateHeader();
    render();
    window.scrollTo({ top: 0, behavior: "instant" });
  }

  document.querySelectorAll(".nav-item").forEach((btn) => {
    btn.addEventListener("click", () => switchTab(btn.dataset.tab));
  });

  document.getElementById("btnHeaderAddSite").addEventListener("click", () => openAddSiteSheet());
  headerShieldBtn.addEventListener("click", () => {
    const next = !state.settings.adBlockGlobal;
    if (Native) Native.updateSettings(JSON.stringify({ adBlockGlobal: next }));
    state.settings.adBlockGlobal = next;
    updateHeader();
    showToast(next ? "Global Ad Shield enabled" : "Global Ad Shield paused");
    if (activeTab === "settings") render();
  });

  function openInBrowser(url, bookmarkId) {
    if (!url) return;
    if (Native) {
      Native.openUrl(url, bookmarkId || "");
    } else {
      window.open(url, "_blank");
    }
  }

  function renderPosterCard(item, opts) {
    const isBookmark = !!opts.isBookmark;
    const title = item.title || item.domain || "Untitled";
    const siteLabel = item.siteName || item.domain || "";
    const monogram = (title.trim()[0] || "O").toUpperCase();
    const coverHtml = item.coverUrl
      ? `<img class="poster-img" src="${esc(item.coverUrl)}" alt="" loading="lazy" onerror="this.style.display='none';this.nextElementSibling.style.display='flex';" />
         <div class="poster-fallback" style="display:none;background:${gradientForText(title)}"><div class="poster-monogram">${esc(monogram)}</div></div>`
      : `<div class="poster-fallback" style="background:${gradientForText(title)}"><div class="poster-monogram">${esc(monogram)}</div></div>`;

    const menuBtn = isBookmark
      ? `<button class="card-menu-btn" data-edit-bm="${esc(item.id)}" type="button" aria-label="Edit bookmark">
           <svg viewBox="0 0 24 24" width="16" height="16" fill="currentColor"><circle cx="12" cy="5" r="2"/><circle cx="12" cy="12" r="2"/><circle cx="12" cy="19" r="2"/></svg>
         </button>`
      : "";

    const trackHtml = isBookmark && item.autoTrack
      ? `<span class="track-dot" title="Auto-tracking enabled"></span><span>Tracking</span>`
      : `<span>${esc(formatRelativeTime(item.updatedAt || item.visitedAt))}</span>`;

    return `
      <div class="poster-card" data-open-url="${esc(item.url)}" data-open-bm="${isBookmark ? esc(item.id) : ""}">
        ${coverHtml}
        <div class="poster-overlay">
          <div class="poster-top">
            <span class="site-chip">${esc(siteLabel)}</span>
            ${menuBtn}
          </div>
          <div class="poster-bottom">
            <div class="poster-title">${esc(title)}</div>
            <div class="poster-meta">${trackHtml}</div>
          </div>
        </div>
      </div>
    `;
  }

  function renderHome() {
    // Continue watching: merge recent bookmarks + history, dedupe by URL
    const seen = new Set();
    const continueItems = [];
    const combined = [
      ...state.bookmarks.map((b) => ({ ...b, _ts: b.updatedAt || b.createdAt, _isBm: true })),
      ...state.history.map((h) => ({ ...h, _ts: h.visitedAt, _isBm: false }))
    ].sort((a, b) => (b._ts || 0) - (a._ts || 0));

    for (const it of combined) {
      const key = (it.url || "").toLowerCase();
      if (!seen.has(key)) {
        seen.add(key);
        continueItems.push(it);
      }
      if (continueItems.length >= 12) break;
    }

    if (state.sites.length === 0 && state.bookmarks.length === 0 && state.history.length === 0) {
      screenHost.innerHTML = `
        <div class="empty-state">
          <div class="empty-icon">
            <svg viewBox="0 0 24 24" width="28" height="28" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
              <circle cx="12" cy="12" r="9"/>
              <polygon points="10 8 16 12 10 16 10 8" fill="currentColor"/>
            </svg>
          </div>
          <h2 class="empty-title">Welcome to OpenReel</h2>
          <p class="empty-desc">Add the video websites you already use. OpenReel blocks ads, popups, and redirects while tracking your latest episodes.</p>
          <button class="btn btn-primary" id="btnEmptyAddSite" type="button">Add Your First Website</button>
        </div>
      `;
      document.getElementById("btnEmptyAddSite").addEventListener("click", () => openAddSiteSheet());
      return;
    }

    let html = "";

    // 1. Continue Watching Shelf
    if (continueItems.length > 0) {
      html += `
        <section class="section">
          <div class="section-header">
            <h2 class="section-title">Continue Watching</h2>
          </div>
          <div class="shelf">
            ${continueItems.map((it) => renderPosterCard(it, { isBookmark: it._isBm })).join("")}
          </div>
        </section>
      `;
    }

    // 2. My Sites Shelf
    html += `
      <section class="section">
        <div class="section-header">
          <h2 class="section-title">My Sites <span class="count-pill">${state.sites.length}</span></h2>
          <button class="link-btn" data-goto="sites" type="button">Manage</button>
        </div>
        <div class="shelf">
          ${state.sites.map((s) => `
            <div class="site-tile" data-open-url="${esc(s.url)}">
              <div class="site-avatar" style="background:${esc(s.accentColor)}">
                <span>${esc((s.name[0] || "S").toUpperCase())}</span>
              </div>
              <div class="site-name">${esc(s.name)}</div>
              <div class="site-domain">${esc(s.domain)}</div>
            </div>
          `).join("")}
          <div class="site-tile" id="tileQuickAddSite" style="border-style:dashed;">
            <div class="site-avatar" style="background:var(--bg-interactive);color:var(--accent);">+</div>
            <div class="site-name">Add Site</div>
            <div class="site-domain">Any URL</div>
          </div>
        </div>
      </section>
    `;

    // 3. Library Shelf
    if (state.bookmarks.length > 0) {
      html += `
        <section class="section">
          <div class="section-header">
            <h2 class="section-title">Library <span class="count-pill">${state.bookmarks.length}</span></h2>
            <button class="link-btn" data-goto="library" type="button">View All</button>
          </div>
          <div class="shelf">
            ${state.bookmarks.slice(0, 12).map((b) => renderPosterCard(b, { isBookmark: true })).join("")}
          </div>
        </section>
      `;
    }

    // 4. Recent History Shelf
    if (state.history.length > 0) {
      html += `
        <section class="section">
          <div class="section-header">
            <h2 class="section-title">Recent History</h2>
            <button class="link-btn" data-goto="history" type="button">See All</button>
          </div>
          <div class="shelf">
            ${state.history.slice(0, 10).map((h) => renderPosterCard(h, { isBookmark: false })).join("")}
          </div>
        </section>
      `;
    }

    screenHost.innerHTML = html;
    bindCommonCardEvents();
    const quickAdd = document.getElementById("tileQuickAddSite");
    if (quickAdd) quickAdd.addEventListener("click", () => openAddSiteSheet());
  }

  function renderLibrary() {
    const q = librarySearch.trim().toLowerCase();
    const filtered = state.bookmarks.filter((b) => {
      if (libraryCategory !== "all") {
        if (libraryCategory === "uncategorized") {
          if (b.categoryId) return false;
        } else if (b.categoryId !== libraryCategory) {
          return false;
        }
      }
      if (q) {
        return (b.title || "").toLowerCase().includes(q) ||
          (b.siteName || "").toLowerCase().includes(q) ||
          (b.domain || "").toLowerCase().includes(q);
      }
      return true;
    });

    const catCounts = {};
    let uncatCount = 0;
    for (const b of state.bookmarks) {
      if (b.categoryId) catCounts[b.categoryId] = (catCounts[b.categoryId] || 0) + 1;
      else uncatCount++;
    }

    let contentHtml = "";
    if (filtered.length === 0) {
      contentHtml = `
        <div class="empty-state">
          <div class="empty-icon">
            <svg viewBox="0 0 24 24" width="26" height="26" fill="none" stroke="currentColor" stroke-width="2">
              <path d="M6 3h12a1 1 0 0 1 1 1v17l-7-4-7 4V4a1 1 0 0 1 1-1z"/>
            </svg>
          </div>
          <h3 class="empty-title">${state.bookmarks.length === 0 ? "Your Library is Empty" : "No Matching Titles"}</h3>
          <p class="empty-desc">${state.bookmarks.length === 0 ? "Open a site and tap the Bookmark icon in the browser toolbar to save and auto-track shows." : "Try another search term or category filter."}</p>
          ${state.bookmarks.length === 0 ? `<button class="btn btn-primary" data-goto="sites" type="button">Open My Sites</button>` : ""}
        </div>
      `;
    } else if (libraryGroupBy === "category") {
      const catMap = new Map(state.categories.map((c) => [c.id, c.name]));
      const groups = new Map();
      for (const b of filtered) {
        const key = b.categoryId ? (catMap.get(b.categoryId) || "Uncategorized") : "Uncategorized";
        if (!groups.has(key)) groups.set(key, []);
        groups.get(key).push(b);
      }
      for (const [gName, items] of groups.entries()) {
        contentHtml += `
          <div class="section">
            <div class="section-header"><h3 class="section-title">${esc(gName)} <span class="count-pill">${items.length}</span></h3></div>
            <div class="poster-grid">${items.map((b) => renderPosterCard(b, { isBookmark: true })).join("")}</div>
          </div>
        `;
      }
    } else if (libraryGroupBy === "site") {
      const groups = new Map();
      for (const b of filtered) {
        const key = b.siteName || b.domain || "Other";
        if (!groups.has(key)) groups.set(key, []);
        groups.get(key).push(b);
      }
      for (const [gName, items] of groups.entries()) {
        contentHtml += `
          <div class="section">
            <div class="section-header"><h3 class="section-title">${esc(gName)} <span class="count-pill">${items.length}</span></h3></div>
            <div class="poster-grid">${items.map((b) => renderPosterCard(b, { isBookmark: true })).join("")}</div>
          </div>
        `;
      }
    } else {
      contentHtml = `<div class="poster-grid">${filtered.map((b) => renderPosterCard(b, { isBookmark: true })).join("")}</div>`;
    }

    screenHost.innerHTML = `
      <div class="search-box">
        <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="var(--text-muted)" stroke-width="2"><circle cx="11" cy="11" r="7"/><line x1="21" y1="21" x2="16.65" y2="16.65"/></svg>
        <input id="inpLibSearch" type="search" placeholder="Search bookmarks..." value="${esc(librarySearch)}" />
      </div>

      <div class="chip-row">
        <button class="chip ${libraryCategory === "all" ? "active" : ""}" data-cat="all" type="button">All (${state.bookmarks.length})</button>
        ${state.categories.map((c) => `
          <button class="chip ${libraryCategory === c.id ? "active" : ""}" data-cat="${esc(c.id)}" type="button">${esc(c.name)} (${catCounts[c.id] || 0})</button>
        `).join("")}
        ${uncatCount > 0 ? `<button class="chip ${libraryCategory === "uncategorized" ? "active" : ""}" data-cat="uncategorized" type="button">Uncategorized (${uncatCount})</button>` : ""}
        <button class="chip" id="btnManageCats" type="button" style="border-style:dashed;color:var(--accent);">+ Categories</button>
      </div>

      <div class="section-header">
        <div class="segmented">
          <button class="${libraryGroupBy === "none" ? "active" : ""}" data-group="none" type="button">Grid</button>
          <button class="${libraryGroupBy === "category" ? "active" : ""}" data-group="category" type="button">By Category</button>
          <button class="${libraryGroupBy === "site" ? "active" : ""}" data-group="site" type="button">By Site</button>
        </div>
        <span class="count-pill">${filtered.length} shown</span>
      </div>

      ${contentHtml}
    `;

    const searchInp = document.getElementById("inpLibSearch");
    searchInp.addEventListener("input", (e) => {
      librarySearch = e.target.value;
      renderLibrary();
      const el = document.getElementById("inpLibSearch");
      if (el) { el.focus(); el.setSelectionRange(el.value.length, el.value.length); }
    });

    screenHost.querySelectorAll("[data-cat]").forEach((btn) => {
      btn.addEventListener("click", () => {
        libraryCategory = btn.dataset.cat;
        renderLibrary();
      });
    });

    screenHost.querySelectorAll("[data-group]").forEach((btn) => {
      btn.addEventListener("click", () => {
        libraryGroupBy = btn.dataset.group;
        renderLibrary();
      });
    });

    document.getElementById("btnManageCats").addEventListener("click", () => openCategoriesSheet());
    bindCommonCardEvents();
  }

  function renderSites() {
    if (state.sites.length === 0) {
      screenHost.innerHTML = `
        <div class="empty-state">
          <div class="empty-icon">
            <svg viewBox="0 0 24 24" width="26" height="26" fill="none" stroke="currentColor" stroke-width="2">
              <circle cx="12" cy="12" r="9"/><line x1="3" y1="12" x2="21" y2="12"/>
            </svg>
          </div>
          <h3 class="empty-title">No Websites Added Yet</h3>
          <p class="empty-desc">Add any streaming or video website you use. Nothing is preloaded — everything stays private on your device.</p>
          <button class="btn btn-primary" id="btnSitesEmptyAdd" type="button">Add Website</button>
        </div>
      `;
      document.getElementById("btnSitesEmptyAdd").addEventListener("click", () => openAddSiteSheet());
      return;
    }

    screenHost.innerHTML = `
      <div class="section-header">
        <h2 class="section-title">My Websites</h2>
        <button class="btn btn-primary" id="btnSitesAdd" type="button" style="min-height:38px;padding:0 14px;font-size:13px;">+ Add Site</button>
      </div>
      <div class="sites-grid">
        ${state.sites.map((s) => `
          <div class="site-card-full" data-open-url="${esc(s.url)}">
            <div class="site-avatar" style="background:${esc(s.accentColor)}">
              <span>${esc((s.name[0] || "S").toUpperCase())}</span>
            </div>
            <div style="flex:1;min-width:0;">
              <div class="site-name">${esc(s.name)}</div>
              <div class="site-domain">${esc(s.domain)}</div>
            </div>
            <button class="card-menu-btn" data-edit-site="${esc(s.id)}" type="button" aria-label="Edit site">
              <svg viewBox="0 0 24 24" width="16" height="16" fill="currentColor"><circle cx="12" cy="5" r="2"/><circle cx="12" cy="12" r="2"/><circle cx="12" cy="19" r="2"/></svg>
            </button>
          </div>
        `).join("")}
      </div>
    `;

    document.getElementById("btnSitesAdd").addEventListener("click", () => openAddSiteSheet());
    screenHost.querySelectorAll("[data-edit-site]").forEach((btn) => {
      btn.addEventListener("click", (e) => {
        e.stopPropagation();
        const site = state.sites.find((s) => s.id === btn.dataset.editSite);
        if (site) openEditSiteSheet(site);
      });
    });
    bindCommonCardEvents();
  }

  function renderHistory() {
    const q = historySearch.trim().toLowerCase();
    const filtered = state.history.filter((h) => {
      if (!q) return true;
      return (h.title || "").toLowerCase().includes(q) ||
        (h.siteName || "").toLowerCase().includes(q) ||
        (h.domain || "").toLowerCase().includes(q);
    });

    if (state.history.length === 0) {
      screenHost.innerHTML = `
        <div class="empty-state">
          <div class="empty-icon">
            <svg viewBox="0 0 24 24" width="26" height="26" fill="none" stroke="currentColor" stroke-width="2">
              <circle cx="12" cy="12" r="9"/><polyline points="12 7 12 12 15.5 14"/>
            </svg>
          </div>
          <h3 class="empty-title">No Browsing History</h3>
          <p class="empty-desc">Pages you watch inside OpenReel are automatically recorded here so you can jump back in anytime.</p>
          <button class="btn btn-primary" data-goto="sites" type="button">Browse My Sites</button>
        </div>
      `;
      bindCommonCardEvents();
      return;
    }

    const groups = new Map();
    for (const h of filtered) {
      const day = formatDayGroup(h.visitedAt);
      if (!groups.has(day)) groups.set(day, []);
      groups.get(day).push(h);
    }

    let listHtml = "";
    for (const [day, items] of groups.entries()) {
      listHtml += `<div class="day-heading">${esc(day)}</div>`;
      for (const h of items) {
        const timeStr = new Date(h.visitedAt).toLocaleTimeString(undefined, { hour: "2-digit", minute: "2-digit" });
        const thumb = h.coverUrl
          ? `<div class="history-thumb"><img src="${esc(h.coverUrl)}" alt="" loading="lazy" onerror="this.remove();" /></div>`
          : `<div class="history-thumb" style="background:${gradientForText(h.title)}">${esc((h.title[0] || "H").toUpperCase())}</div>`;
        listHtml += `
          <div class="history-row" data-open-url="${esc(h.url)}">
            ${thumb}
            <div class="history-info">
              <div class="history-title">${esc(h.title)}</div>
              <div class="history-sub">${esc(h.siteName || h.domain)} · ${esc(timeStr)}</div>
            </div>
            <button class="icon-btn" style="width:36px;height:36px;" data-del-hist="${esc(h.id)}" type="button" aria-label="Delete history item">
              <svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="2"><line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/></svg>
            </button>
          </div>
        `;
      }
    }

    screenHost.innerHTML = `
      <div class="section-header">
        <div class="search-box" style="flex:1;margin:0 10px 0 0;">
          <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="var(--text-muted)" stroke-width="2"><circle cx="11" cy="11" r="7"/><line x1="21" y1="21" x2="16.65" y2="16.65"/></svg>
          <input id="inpHistSearch" type="search" placeholder="Search history..." value="${esc(historySearch)}" />
        </div>
        <button class="btn btn-danger" id="btnClearHistory" type="button" style="min-height:46px;padding:0 14px;font-size:13px;">Clear</button>
      </div>
      ${listHtml || `<p style="color:var(--text-secondary);text-align:center;margin-top:32px;">No matching history entries.</p>`}
    `;

    const inp = document.getElementById("inpHistSearch");
    inp.addEventListener("input", (e) => {
      historySearch = e.target.value;
      renderHistory();
      const el = document.getElementById("inpHistSearch");
      if (el) { el.focus(); el.setSelectionRange(el.value.length, el.value.length); }
    });

    document.getElementById("btnClearHistory").addEventListener("click", () => {
      if (Native) Native.clearHistory();
      state.history = [];
      showToast("History cleared");
      renderHistory();
    });

    screenHost.querySelectorAll("[data-del-hist]").forEach((btn) => {
      btn.addEventListener("click", (e) => {
        e.stopPropagation();
        const id = btn.dataset.delHist;
        if (Native) Native.deleteHistory(id);
        state.history = state.history.filter((x) => x.id !== id);
        renderHistory();
      });
    });

    bindCommonCardEvents();
  }

  function renderSettings() {
    const s = state.settings;
    const lists = filterStatus.lists || [];
    const disabledDomains = s.adBlockDisabledDomains || [];

    screenHost.innerHTML = `
      <div class="card">
        <h3 class="card-title">Ad Shield Engine</h3>
        <div class="stat-grid">
          <div class="stat-box">
            <div class="stat-val">${(filterStatus.domainRules || 0).toLocaleString()}</div>
            <div class="stat-lbl">Domains</div>
          </div>
          <div class="stat-box">
            <div class="stat-val">${(filterStatus.urlRules || 0).toLocaleString()}</div>
            <div class="stat-lbl">URL Rules</div>
          </div>
          <div class="stat-box">
            <div class="stat-val">${(filterStatus.cosmeticRules || 0).toLocaleString()}</div>
            <div class="stat-lbl">Cosmetic</div>
          </div>
        </div>

        <div class="setting-row">
          <div>
            <div class="setting-label">Global Ad Blocker</div>
            <div class="setting-desc">Block ads, popups, popunders, and external redirects</div>
          </div>
          <label class="switch">
            <input type="checkbox" id="swAdGlobal" ${s.adBlockGlobal ? "checked" : ""} />
            <span class="slider"></span>
          </label>
        </div>

        <div class="setting-row">
          <div>
            <div class="setting-label">Auto-Update Filter Lists</div>
            <div class="setting-desc">Refresh enabled lists every 24 hours in background</div>
          </div>
          <label class="switch">
            <input type="checkbox" id="swAutoUpdate" ${s.autoUpdateLists ? "checked" : ""} />
            <span class="slider"></span>
          </label>
        </div>

        <div style="margin-top:12px;" class="btn-row">
          <button class="btn btn-primary" id="btnUpdateLists" type="button">
            ${filterStatus.isUpdating ? "Updating Lists..." : "Update Filter Lists"}
          </button>
          <button class="btn" id="btnViewReports" type="button">Ad Reports (${state.adReports.length})</button>
        </div>
      </div>

      <div class="card">
        <h3 class="card-title">Filter Subscriptions</h3>
        <div class="setting-row">
          <div>
            <div class="setting-label">OpenReel Built-in Shield</div>
            <div class="setting-desc">Curated streaming ad, popunder & push-ad blocklist · Always active</div>
          </div>
          <span class="count-pill" style="color:var(--teal);">Active</span>
        </div>
        ${lists.map((l) => `
          <div class="setting-row">
            <div>
              <div class="setting-label">${esc(l.name)}</div>
              <div class="setting-desc">${esc(l.status)} · ${(l.ruleCount || 0).toLocaleString()} rules · Updated ${esc(formatRelativeTime(l.lastUpdated))}</div>
            </div>
            <label class="switch">
              <input type="checkbox" data-list-toggle="${esc(l.id)}" ${l.enabled ? "checked" : ""} />
              <span class="slider"></span>
            </label>
          </div>
        `).join("")}
      </div>

      ${disabledDomains.length > 0 ? `
        <div class="card">
          <h3 class="card-title">Shield Paused On</h3>
          ${disabledDomains.map((d) => `
            <div class="setting-row">
              <div class="setting-label">${esc(d)}</div>
              <button class="btn" style="min-height:34px;padding:0 12px;font-size:12px;" data-reenable-dom="${esc(d)}" type="button">Re-enable</button>
            </div>
          `).join("")}
        </div>
      ` : ""}

      <div class="card">
        <h3 class="card-title">Browser Preferences</h3>
        <div class="setting-row">
          <div>
            <div class="setting-label">Desktop Mode by Default</div>
            <div class="setting-desc">Request desktop versions of sites unless toggled in toolbar</div>
          </div>
          <label class="switch">
            <input type="checkbox" id="swDesktopDefault" ${s.desktopModeDefault ? "checked" : ""} />
            <span class="slider"></span>
          </label>
        </div>
      </div>

      <div class="card">
        <h3 class="card-title">Backup & Privacy</h3>
        <p class="setting-desc" style="margin:0 0 12px;">All sites, bookmarks, categories, covers, and history are stored 100% locally on your device.</p>
        <div class="btn-row">
          <button class="btn" id="btnExportBackup" type="button">Export JSON</button>
          <button class="btn" id="btnImportBackup" type="button">Import JSON</button>
        </div>
      </div>

      <div class="card">
        <h3 class="card-title">About OpenReel</h3>
        <div class="setting-row">
          <div class="setting-label">Version</div>
          <div class="setting-desc">1.1.0 (Build 3)</div>
        </div>
        <div class="setting-row">
          <div class="setting-label">Package</div>
          <div class="setting-desc">com.mahanoriginal.openreel</div>
        </div>
      </div>
    `;

    document.getElementById("swAdGlobal").addEventListener("change", (e) => {
      state.settings.adBlockGlobal = e.target.checked;
      if (Native) Native.updateSettings(JSON.stringify({ adBlockGlobal: e.target.checked }));
      updateHeader();
    });

    document.getElementById("swAutoUpdate").addEventListener("change", (e) => {
      state.settings.autoUpdateLists = e.target.checked;
      if (Native) Native.updateSettings(JSON.stringify({ autoUpdateLists: e.target.checked }));
    });

    document.getElementById("swDesktopDefault").addEventListener("change", (e) => {
      state.settings.desktopModeDefault = e.target.checked;
      if (Native) Native.updateSettings(JSON.stringify({ desktopModeDefault: e.target.checked }));
    });

    document.getElementById("btnUpdateLists").addEventListener("click", () => {
      if (Native) Native.updateFilterLists();
      showToast("Downloading filter lists...");
    });

    document.getElementById("btnViewReports").addEventListener("click", () => openAdReportsSheet());

    screenHost.querySelectorAll("[data-list-toggle]").forEach((el) => {
      el.addEventListener("change", () => {
        if (Native) Native.setFilterListEnabled(el.dataset.listToggle, el.checked);
        showToast("Rebuilding filter index...");
      });
    });

    screenHost.querySelectorAll("[data-reenable-dom]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const dom = btn.dataset.reenableDom;
        if (Native) Native.toggleDomainAdBlock(dom);
        state.settings.adBlockDisabledDomains = state.settings.adBlockDisabledDomains.filter((d) => d !== dom);
        showToast(`Ad Shield enabled for ${dom}`);
        renderSettings();
      });
    });

    document.getElementById("btnExportBackup").addEventListener("click", () => {
      if (Native) Native.exportBackup();
    });
    document.getElementById("btnImportBackup").addEventListener("click", () => {
      if (Native) Native.importBackup();
    });
  }

  function bindCommonCardEvents() {
    screenHost.querySelectorAll("[data-open-url]").forEach((el) => {
      el.addEventListener("click", () => {
        openInBrowser(el.dataset.openUrl, el.dataset.openBm || "");
      });
    });
    screenHost.querySelectorAll("[data-edit-bm]").forEach((btn) => {
      btn.addEventListener("click", (e) => {
        e.stopPropagation();
        const bm = state.bookmarks.find((b) => b.id === btn.dataset.editBm);
        if (bm) openEditBookmarkSheet(bm);
      });
    });
    screenHost.querySelectorAll("[data-goto]").forEach((btn) => {
      btn.addEventListener("click", () => switchTab(btn.dataset.goto));
    });
  }

  // Sheets
  function openAddSiteSheet() {
    openSheet(`
      <h3 class="sheet-title">Add Website</h3>
      <div class="field">
        <label for="inpSiteUrl">Website URL</label>
        <input id="inpSiteUrl" type="url" placeholder="example.com" autocomplete="off" />
      </div>
      <div class="field">
        <label for="inpSiteName">Display Name (optional)</label>
        <input id="inpSiteName" type="text" placeholder="Auto-filled from domain" />
      </div>
      <div class="btn-row">
        <button class="btn" id="btnCancelSite" type="button">Cancel</button>
        <button class="btn btn-primary" id="btnSaveSite" type="button">Add Website</button>
      </div>
    `);
    document.getElementById("btnCancelSite").addEventListener("click", closeSheet);
    document.getElementById("btnSaveSite").addEventListener("click", () => {
      const url = document.getElementById("inpSiteUrl").value.trim();
      const name = document.getElementById("inpSiteName").value.trim();
      if (!url) { showToast("Enter a website URL"); return; }
      if (Native) {
        Native.addSite(url, name);
        state = JSON.parse(Native.getState());
      }
      closeSheet();
      showToast("Website added");
      updateHeader();
      render();
    });
  }

  function openEditSiteSheet(site) {
    const adDisabled = (state.settings.adBlockDisabledDomains || []).some((d) => site.domain.endsWith(d));
    openSheet(`
      <h3 class="sheet-title">Edit Website</h3>
      <div class="field">
        <label for="inpEditSiteName">Name</label>
        <input id="inpEditSiteName" type="text" value="${esc(site.name)}" />
      </div>
      <div class="field">
        <label for="inpEditSiteUrl">URL</label>
        <input id="inpEditSiteUrl" type="url" value="${esc(site.url)}" />
      </div>
      <div class="setting-row" style="margin-bottom:14px;">
        <div>
          <div class="setting-label">Ad Shield for ${esc(site.domain)}</div>
          <div class="setting-desc">Toggle protection for this site</div>
        </div>
        <label class="switch">
          <input type="checkbox" id="swSiteShield" ${adDisabled ? "" : "checked"} />
          <span class="slider"></span>
        </label>
      </div>
      <div class="btn-row" style="margin-bottom:10px;">
        <button class="btn btn-danger" id="btnDelSite" type="button">Delete</button>
        <button class="btn btn-primary" id="btnSaveEditSite" type="button">Save Changes</button>
      </div>
    `);

    document.getElementById("swSiteShield").addEventListener("change", () => {
      if (Native) {
        Native.toggleDomainAdBlock(site.domain);
        state = JSON.parse(Native.getState());
      }
    });

    document.getElementById("btnDelSite").addEventListener("click", () => {
      if (Native) {
        Native.deleteSite(site.id);
        state = JSON.parse(Native.getState());
      }
      closeSheet();
      showToast("Website removed");
      updateHeader();
      render();
    });

    document.getElementById("btnSaveEditSite").addEventListener("click", () => {
      const name = document.getElementById("inpEditSiteName").value.trim();
      const url = document.getElementById("inpEditSiteUrl").value.trim();
      if (Native) {
        Native.updateSite(site.id, name, url);
        state = JSON.parse(Native.getState());
      }
      closeSheet();
      showToast("Website updated");
      render();
    });
  }

  function openEditBookmarkSheet(bm) {
    // Collect unique seen covers from Library & History
    const seenCovers = Array.from(new Set([
      ...state.bookmarks.map((b) => b.coverUrl),
      ...state.history.map((h) => h.coverUrl)
    ].filter((u) => u && u.trim()))).slice(0, 20);

    openSheet(`
      <h3 class="sheet-title">Edit Bookmark</h3>
      <div class="field">
        <label for="inpBmTitle">Title (custom title stays locked during auto-track)</label>
        <input id="inpBmTitle" type="text" value="${esc(bm.title)}" />
      </div>
      <div class="field">
        <label for="selBmCat">Category</label>
        <select id="selBmCat">
          <option value="">Uncategorized</option>
          ${state.categories.map((c) => `<option value="${esc(c.id)}" ${bm.categoryId === c.id ? "selected" : ""}>${esc(c.name)}</option>`).join("")}
        </select>
      </div>
      <div class="setting-row" style="margin-bottom:12px;">
        <div>
          <div class="setting-label">Auto-Track Latest Episode</div>
          <div class="setting-desc">Automatically update URL & title when navigating</div>
        </div>
        <label class="switch">
          <input type="checkbox" id="swBmTrack" ${bm.autoTrack ? "checked" : ""} />
          <span class="slider"></span>
        </label>
      </div>
      <div class="field">
        <label for="inpBmCover">Cover Image URL ${bm.coverPinned ? "(Pinned)" : "(Auto)"}</label>
        <input id="inpBmCover" type="url" value="${esc(bm.coverUrl && !bm.coverUrl.startsWith("data:") ? bm.coverUrl : "")}" placeholder="Paste image URL or pick below" />
      </div>
      <div class="btn-row" style="margin-bottom:12px;">
        <button class="btn" id="btnPickGallery" type="button" style="font-size:13px;">Device Gallery</button>
        <button class="btn" id="btnResetCover" type="button" style="font-size:13px;">Reset to Auto</button>
      </div>
      ${seenCovers.length > 0 ? `
        <div class="field">
          <label>Pick from Seen Covers</label>
          <div class="cover-picker-grid">
            ${seenCovers.map((u) => `
              <div class="cover-thumb-opt ${bm.coverUrl === u ? "selected" : ""}" data-pick-cover="${esc(u)}">
                <img src="${esc(u)}" alt="" loading="lazy" />
              </div>
            `).join("")}
          </div>
        </div>
      ` : ""}
      <div class="btn-row" style="margin-top:14px;">
        <button class="btn btn-danger" id="btnDelBm" type="button">Delete</button>
        <button class="btn btn-primary" id="btnSaveBm" type="button">Save</button>
      </div>
    `);

    let selectedCover = null;
    let resetCover = false;

    sheetContent.querySelectorAll("[data-pick-cover]").forEach((el) => {
      el.addEventListener("click", () => {
        selectedCover = el.dataset.pickCover;
        resetCover = false;
        sheetContent.querySelectorAll("[data-pick-cover]").forEach((x) => x.classList.remove("selected"));
        el.classList.add("selected");
        if (!selectedCover.startsWith("data:")) {
          document.getElementById("inpBmCover").value = selectedCover;
        }
      });
    });

    document.getElementById("btnPickGallery").addEventListener("click", () => {
      closeSheet();
      if (Native) Native.pickCoverFromGallery(bm.id);
    });

    document.getElementById("btnResetCover").addEventListener("click", () => {
      resetCover = true;
      selectedCover = null;
      document.getElementById("inpBmCover").value = "";
      showToast("Cover unpinned — will auto-update on next visit");
    });

    document.getElementById("btnDelBm").addEventListener("click", () => {
      if (Native) {
        Native.deleteBookmark(bm.id);
        state = JSON.parse(Native.getState());
      }
      closeSheet();
      showToast("Bookmark deleted");
      updateHeader();
      render();
    });

    document.getElementById("btnSaveBm").addEventListener("click", () => {
      const title = document.getElementById("inpBmTitle").value.trim();
      const categoryId = document.getElementById("selBmCat").value;
      const autoTrack = document.getElementById("swBmTrack").checked;
      const typedCover = document.getElementById("inpBmCover").value.trim();

      const patch = { categoryId, autoTrack };
      if (title && title !== bm.title) patch.title = title;
      if (resetCover) {
        patch.resetCover = true;
      } else if (selectedCover) {
        patch.coverUrl = selectedCover;
        patch.coverPinned = true;
      } else if (typedCover && typedCover !== bm.coverUrl) {
        patch.coverUrl = typedCover;
        patch.coverPinned = true;
      }

      if (Native) {
        Native.editBookmark(bm.id, JSON.stringify(patch));
        state = JSON.parse(Native.getState());
      }
      closeSheet();
      showToast("Bookmark saved");
      render();
    });
  }

  function openCategoriesSheet() {
    openSheet(`
      <h3 class="sheet-title">Manage Categories</h3>
      <div class="btn-row" style="margin-bottom:14px;">
        <input id="inpNewCat" type="text" placeholder="New category name" style="flex:1;min-height:44px;padding:0 12px;border-radius:12px;border:1px solid var(--border-strong);background:var(--bg-canvas);color:var(--text-primary);" />
        <button class="btn btn-primary" id="btnAddCat" type="button" style="flex:0 0 auto;">Add</button>
      </div>
      <div id="catListHost">
        ${state.categories.length === 0 ? `<p class="setting-desc">No categories yet. Create categories like Anime, Series, or Movies.</p>` : state.categories.map((c) => `
          <div class="setting-row">
            <div class="setting-label">${esc(c.name)}</div>
            <div style="display:flex;gap:8px;">
              <button class="btn" style="min-height:34px;padding:0 10px;font-size:12px;" data-ren-cat="${esc(c.id)}" data-ren-name="${esc(c.name)}" type="button">Rename</button>
              <button class="btn btn-danger" style="min-height:34px;padding:0 10px;font-size:12px;" data-del-cat="${esc(c.id)}" type="button">Delete</button>
            </div>
          </div>
        `).join("")}
      </div>
      <button class="btn btn-block" id="btnCloseCats" type="button" style="margin-top:14px;">Done</button>
    `);

    document.getElementById("btnCloseCats").addEventListener("click", closeSheet);
    document.getElementById("btnAddCat").addEventListener("click", () => {
      const name = document.getElementById("inpNewCat").value.trim();
      if (!name) return;
      if (Native) {
        Native.addCategory(name);
        state = JSON.parse(Native.getState());
      }
      openCategoriesSheet();
      render();
    });

    sheetContent.querySelectorAll("[data-ren-cat]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const next = window.prompt("Rename category:", btn.dataset.renName);
        if (next && next.trim()) {
          if (Native) {
            Native.renameCategory(btn.dataset.renCat, next.trim());
            state = JSON.parse(Native.getState());
          }
          openCategoriesSheet();
          render();
        }
      });
    });

    sheetContent.querySelectorAll("[data-del-cat]").forEach((btn) => {
      btn.addEventListener("click", () => {
        if (Native) {
          Native.deleteCategory(btn.dataset.delCat);
          state = JSON.parse(Native.getState());
        }
        if (libraryCategory === btn.dataset.delCat) libraryCategory = "all";
        openCategoriesSheet();
        render();
      });
    });
  }

  function openAdReportsSheet() {
    const reports = state.adReports || [];
    const dumpText = JSON.stringify(reports, null, 2);
    openSheet(`
      <h3 class="sheet-title">Local Ad Reports</h3>
      ${reports.length === 0 ? `<p class="setting-desc">No ad reports logged yet. Use the browser overflow menu → "Report Ad on This Page" when an ad slips through.</p>` : reports.map((r) => `
        <div class="report-box">
          <div style="color:var(--text-primary);font-weight:700;margin-bottom:4px;">${esc(r.domain)} · ${esc(formatRelativeTime(r.timestamp))}</div>
          <div>URL: ${esc(r.url)}</div>
          <div>Blocked hosts (${(r.blockedHosts || []).length}): ${esc((r.blockedHosts || []).slice(0, 8).join(", ") || "None")}</div>
          <div>Suspicious elements (${(r.suspiciousElements || []).length}): ${esc((r.suspiciousElements || []).slice(0, 4).join(" | ") || "None")}</div>
        </div>
      `).join("")}
      <div class="btn-row" style="margin-top:12px;">
        ${reports.length > 0 ? `<button class="btn" id="btnCopyReports" type="button">Copy Log</button>` : ""}
        ${reports.length > 0 ? `<button class="btn btn-danger" id="btnClearReports" type="button">Clear</button>` : ""}
        <button class="btn btn-primary" id="btnCloseReports" type="button">Close</button>
      </div>
    `);
    document.getElementById("btnCloseReports").addEventListener("click", closeSheet);
    const copyBtn = document.getElementById("btnCopyReports");
    if (copyBtn) copyBtn.addEventListener("click", () => { if (Native) Native.copyText(dumpText); });
    const clearBtn = document.getElementById("btnClearReports");
    if (clearBtn) clearBtn.addEventListener("click", () => {
      if (Native) Native.clearAdReports();
      state.adReports = [];
      closeSheet();
      showToast("Ad reports cleared");
      render();
    });
  }

  function openOnboardingSheet() {
    openSheet(`
      <h3 class="sheet-title">Welcome to OpenReel</h3>
      <div class="setting-row">
        <div>
          <div class="setting-label">1. Bring Your Own Websites</div>
          <div class="setting-desc">Add the video sites you use. Zero preloaded sites, zero scraping, 100% local storage.</div>
        </div>
      </div>
      <div class="setting-row">
        <div>
          <div class="setting-label">2. Aggressive Ad & Popup Shield</div>
          <div class="setting-desc">Blocks popunders, click-catcher overlays, ad subdomains, push prompts, and external app redirects.</div>
        </div>
      </div>
      <div class="setting-row">
        <div>
          <div class="setting-label">3. Auto-Tracking Library</div>
          <div class="setting-desc">Bookmark a show once — OpenReel automatically updates it to the latest episode you reach.</div>
        </div>
      </div>
      <button class="btn btn-primary btn-block" id="btnFinishOnboarding" type="button" style="margin-top:16px;">Get Started</button>
    `);
    document.getElementById("btnFinishOnboarding").addEventListener("click", () => {
      state.settings.onboardingDone = true;
      if (Native) Native.updateSettings(JSON.stringify({ onboardingDone: true }));
      closeSheet();
    });
  }

  function render() {
    switch (activeTab) {
      case "home": renderHome(); break;
      case "library": renderLibrary(); break;
      case "sites": renderSites(); break;
      case "history": renderHistory(); break;
      case "settings": renderSettings(); break;
    }
  }

  loadState();
})();
