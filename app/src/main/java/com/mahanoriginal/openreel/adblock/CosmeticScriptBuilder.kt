package com.mahanoriginal.openreel.adblock

import org.json.JSONArray
import org.json.JSONObject

object CosmeticScriptBuilder {

    fun buildEarlyShieldScript(
        selectors: List<String>,
        scriptlets: List<String>,
        adBlockEnabled: Boolean,
        isTrackedPage: Boolean = false,
        learnedRuleFieldsJson: String? = null
    ): String {
        val cssText = if (adBlockEnabled && selectors.isNotEmpty()) {
            selectors.joinToString(",") +
                "{display:none!important;visibility:hidden!important;height:0!important;min-height:0!important;max-height:0!important;margin:0!important;padding:0!important;overflow:hidden!important;pointer-events:none!important;}"
        } else {
            ""
        }

        val cssLiteral = JSONObject.quote(cssText)
        val scriptletsJson = JSONArray(scriptlets).toString()
        val enabledFlag = if (adBlockEnabled) "true" else "false"
        val trackedFlag = if (isTrackedPage) "true" else "false"
        val ruleLiteral = JSONObject.quote(learnedRuleFieldsJson ?: "")

        return """
(function(){
  try {
    try {
      if (navigator.webdriver) {
        Object.defineProperty(navigator, 'webdriver', { get: function(){ return false; }, configurable: true });
      }
      if (!window.chrome) {
        Object.defineProperty(window, 'chrome', { value: { runtime: {} }, writable: false, configurable: true });
      }
    } catch(e){}

    var AD_ENABLED = $enabledFlag;

    if (AD_ENABLED) {
      try {
        window.canRunAds = true;
        window.isAdBlockActive = false;
        window.adblock = false;
        window.adblockEnabled = false;
        window.google_ad_status = 1;
      } catch(e){}

      try {
        var fakeWin = {
          closed: false,
          focus: function(){},
          blur: function(){},
          close: function(){},
          postMessage: function(){},
          document: { write: function(){}, open: function(){}, close: function(){} },
          location: { href: 'about:blank', replace: function(){} }
        };
        var blockedOpen = function(){
          try { if (window.OpenReelBridge) window.OpenReelBridge.onPopupBlocked(); } catch(e){}
          return fakeWin;
        };
        Object.defineProperty(window, 'open', {
          value: blockedOpen,
          writable: false,
          configurable: false
        });
      } catch(e){}

      try {
        window.alert = function(){};
        window.confirm = function(){ return false; };
        window.prompt = function(){ return null; };
      } catch(e){}

      try {
        if (window.Notification) {
          Object.defineProperty(window.Notification, 'permission', { get: function(){ return 'denied'; }, configurable: true });
          window.Notification.requestPermission = function(){ return Promise.resolve('denied'); };
        }
      } catch(e){}

      try {
        window.onbeforeunload = null;
        var origAdd = EventTarget.prototype.addEventListener;
        if (!window.__orPatchedAdd) {
          window.__orPatchedAdd = true;
          EventTarget.prototype.addEventListener = function(type, fn, opts) {
            if (type === 'beforeunload') return;
            return origAdd.call(this, type, fn, opts);
          };
        }
      } catch(e){}

      try {
        var scriptlets = $scriptletsJson;
        for (var i = 0; i < scriptlets.length; i++) {
          var parts = scriptlets[i].split(',').map(function(s){ return s.trim(); });
          var cmd = parts[0];
          if ((cmd === 'set' || cmd === 'set-constant') && parts.length >= 3) {
            var prop = parts[1];
            var val = parts[2] === 'true' ? true : (parts[2] === 'false' ? false : (parts[2] === 'undefined' ? undefined : (parts[2] === 'noopFunc' ? function(){} : parts[2])));
            if (prop && prop.indexOf('.') === -1) {
              Object.defineProperty(window, prop, { value: val, writable: false, configurable: true });
            }
          }
        }
      } catch(e){}

      var css = $cssLiteral;
      if (css) {
        var styleId = 'openreel-cosmetic-css';
        var existing = document.getElementById(styleId);
        if (!existing) {
          var st = document.createElement('style');
          st.id = styleId;
          st.textContent = css;
          (document.head || document.documentElement).appendChild(st);
        }
      }
    }

    window.__openReelRuleFields = $ruleLiteral;
    window.__openReelIsTracked = $trackedFlag;

    if (!window.__openReelShieldV2) {
      window.__openReelShieldV2 = true;

      var adTokenRe = /(^|[-_\s])(ad|ads|advert|banner|popunder|popup-ad|sponsor|interstitial|clickunder|vast|exo|mgid|taboola|outbrain|adsterra|propeller)([-_\s]|${'$'})/i;
      var lastSweep = 0;
      var sweepTimer = null;
      var sweepArmUntil = Date.now() + 20000;
      var sweepChecked = (typeof WeakSet !== 'undefined') ? new WeakSet() : null;

      function isLikelyClickCatcher(el) {
        if (!el || el.nodeType !== 1) return false;
        var tag = el.tagName;
        if (tag === 'VIDEO' || tag === 'AUDIO' || tag === 'BODY' || tag === 'HTML' || tag === 'SCRIPT' || tag === 'STYLE') return false;
        if (el.querySelector && el.querySelector('video, audio')) return false;
        var cs = window.getComputedStyle(el);
        if (!cs || cs.display === 'none' || cs.visibility === 'hidden') return false;
        var pos = cs.position;
        if (pos !== 'fixed' && pos !== 'absolute') return false;
        var z = parseInt(cs.zIndex, 10) || 0;
        var rect = el.getBoundingClientRect();
        if (rect.width < 120 || rect.height < 120) return false;
        var vw = window.innerWidth || 360;
        var vh = window.innerHeight || 640;
        var coversLarge = (rect.width >= vw * 0.65 && rect.height >= vh * 0.45);
        var opacity = parseFloat(cs.opacity);
        var bg = cs.backgroundColor || '';
        var isTransparent = opacity <= 0.08 || bg === 'transparent' || bg === 'rgba(0, 0, 0, 0)';
        var textLen = (el.textContent || '').trim().length;

        if (isTransparent && z >= 50 && textLen === 0 && (coversLarge || el.tagName === 'A' || el.onclick)) {
          return true;
        }
        if (tag === 'A' && coversLarge && textLen < 4 && el.href && el.hostname && el.hostname !== location.hostname) {
          return true;
        }
        return false;
      }

      function sweepDom() {
        if (!AD_ENABLED) return;
        var now = Date.now();
        if (now > sweepArmUntil) return;
        if (now - lastSweep < 400) return;
        lastSweep = now;
        var hiddenCount = 0;
        try {
          var candidates = document.querySelectorAll('a[target="_blank"], div[style*="z-index"], div[style*="position: fixed"], div[style*="position:fixed"], iframe');
          var limit = Math.min(candidates.length, 140);
          for (var i = 0; i < limit; i++) {
            var el = candidates[i];
            if (el.dataset && el.dataset.orHidden) continue;
            if (sweepChecked && sweepChecked.has(el)) continue;
            if (sweepChecked) sweepChecked.add(el);
            if (el.tagName === 'IFRAME') {
              var src = (el.getAttribute('src') || '').toLowerCase();
              var cls = (el.className || '') + ' ' + (el.id || '');
              if ((src === '' || src === 'about:blank') && adTokenRe.test(cls)) {
                el.style.setProperty('display', 'none', 'important');
                el.dataset.orHidden = '1';
                hiddenCount++;
              }
            } else if (isLikelyClickCatcher(el)) {
              el.style.setProperty('display', 'none', 'important');
              el.style.setProperty('pointer-events', 'none', 'important');
              el.dataset.orHidden = '1';
              hiddenCount++;
            }
          }
          if (hiddenCount > 0 && window.OpenReelBridge) {
            window.OpenReelBridge.onCosmeticBlocked(hiddenCount);
          }
        } catch(e){}
      }

      function scheduleSweep() {
        if (!AD_ENABLED) return;
        if (Date.now() > sweepArmUntil) return;
        if (sweepTimer) clearTimeout(sweepTimer);
        sweepTimer = setTimeout(sweepDom, 500);
      }

      if (AD_ENABLED) {
        document.addEventListener('click', function(ev) {
          try {
            var t = ev.target;
            if (!t || t.nodeType !== 1) return;
            var ttag = t.tagName;
            if (ttag === 'VIDEO' || ttag === 'AUDIO' || ttag === 'BUTTON' || ttag === 'INPUT' ||
                ttag === 'SELECT' || ttag === 'TEXTAREA' || ttag === 'LABEL') return;
            if (t && isLikelyClickCatcher(t)) {
              ev.preventDefault();
              ev.stopImmediatePropagation();
              t.style.setProperty('display', 'none', 'important');
              t.style.setProperty('pointer-events', 'none', 'important');
              if (window.OpenReelBridge) window.OpenReelBridge.onPopupBlocked();
              return;
            }
            var a = t && t.closest ? t.closest('a[target="_blank"]') : null;
            if (a && a.hostname && a.hostname !== location.hostname) {
              var rect = a.getBoundingClientRect();
              if ((a.textContent || '').trim().length === 0 && rect.width > 180 && rect.height > 120) {
                ev.preventDefault();
                ev.stopImmediatePropagation();
                a.style.setProperty('display', 'none', 'important');
                if (window.OpenReelBridge) window.OpenReelBridge.onPopupBlocked();
              }
            }
          } catch(e){}
        }, true);

        var obs = new MutationObserver(function() {
          if (Date.now() > sweepArmUntil) { obs.disconnect(); return; }
          scheduleSweep();
        });
        obs.observe(document.documentElement || document, { childList: true, subtree: true });
        setTimeout(function(){ try { obs.disconnect(); } catch(e){} }, 21000);
        if (document.readyState === 'loading') {
          document.addEventListener('DOMContentLoaded', scheduleSweep, { once: true });
        } else {
          scheduleSweep();
        }
      }

      function extractCover() {
        try {
          var sels = [
            'meta[property="og:image"]',
            'meta[property="og:image:secure_url"]',
            'meta[name="twitter:image"]',
            'meta[name="twitter:image:src"]',
            'link[rel="image_src"]'
          ];
          for (var i = 0; i < sels.length; i++) {
            var el = document.querySelector(sels[i]);
            if (el) {
              var v = el.getAttribute('content') || el.getAttribute('href') || '';
              if (v && v.trim()) {
                return new URL(v.trim(), location.href).href;
              }
            }
          }
        } catch(e){}
        return '';
      }

      var lastReportedUrl = '';
      var lastReportedTitle = '';
      function notifyMeta() {
        try {
          if (window.__openReelIsTracked) {
            return;
          }
          var u = location.href;
          var t = document.title || '';
          if (u !== lastReportedUrl || t !== lastReportedTitle) {
            lastReportedUrl = u;
            lastReportedTitle = t;
            if (window.OpenReelBridge) {
              window.OpenReelBridge.onPageMetadata(u, t, extractCover());
            }
          }
        } catch(e){}
      }

      var origPush = history.pushState;
      history.pushState = function() {
        var res = origPush.apply(this, arguments);
        setTimeout(notifyMeta, 250);
        if (window.__openReelOnRoute) window.__openReelOnRoute();
        return res;
      };
      var origReplace = history.replaceState;
      history.replaceState = function() {
        var res = origReplace.apply(this, arguments);
        setTimeout(notifyMeta, 250);
        if (window.__openReelOnRoute) window.__openReelOnRoute();
        return res;
      };
      window.addEventListener('popstate', function(){
        setTimeout(notifyMeta, 250);
        if (window.__openReelOnRoute) window.__openReelOnRoute();
      });
      window.addEventListener('hashchange', function(){
        setTimeout(notifyMeta, 250);
        if (window.__openReelOnRoute) window.__openReelOnRoute();
      });
      window.addEventListener('load', function(){
        setTimeout(notifyMeta, 300);
        setTimeout(scheduleSweep, 400);
      });
      setTimeout(notifyMeta, 600);

      setInterval(function() {
        notifyMeta();
        try {
          var vids = document.getElementsByTagName('video');
          for (var i = 0; i < vids.length; i++) {
            var v = vids[i];
            if (!v.paused && v.currentTime > 3 && window.OpenReelBridge) {
              window.OpenReelBridge.onVideoProgress(location.href, v.currentTime);
              break;
            }
          }
        } catch(e){}
      }, 4000);

      window.__openReelCollectAdSnapshot = function() {
        var items = [];
        try {
          var iframes = document.querySelectorAll('iframe[src]');
          for (var i = 0; i < Math.min(iframes.length, 20); i++) {
            items.push('iframe: ' + iframes[i].getAttribute('src'));
          }
          var scripts = document.querySelectorAll('script[src]');
          for (var j = 0; j < Math.min(scripts.length, 25); j++) {
            var s = scripts[j].getAttribute('src') || '';
            if (s.indexOf(location.hostname) === -1) items.push('script: ' + s);
          }
        } catch(e){}
        return JSON.stringify(items);
      };

      window.__openReelSeekVideo = function(sec) {
        try {
          var v = document.querySelector('video');
          if (v && sec > 3) {
            var applySeek = function() {
              if (v.duration && sec < v.duration - 5) v.currentTime = sec;
            };
            if (v.readyState >= 1) applySeek();
            else v.addEventListener('loadedmetadata', applySeek, { once: true });
          }
        } catch(e){}
      };
    }

    // --- OpenReel v1.2.0 Read-Only Rule Executor & Tracked-Page Collector ---
    if (!window.__openReelTrackerV1 && window.__openReelIsTracked) {
      window.__openReelTrackerV1 = true;

      var __orLastExtractTs = 0;
      var __orExtractCount = 0;
      var __orLastFp = '';
      var __orSameFpCount = 0;
      var __orObs = null;
      var __orObsTimer = null;
      var __orObsArmUntil = 0;
      var __orScrolling = false;
      var __orScrollTimer = null;

      function __orAbsUrl(u) {
        try {
          if (!u || typeof u !== 'string') return '';
          var t = u.trim();
          if (!t || t.indexOf('data:') === 0 || t.indexOf('javascript:') === 0) return '';
          return new URL(t, document.baseURI || location.href).href;
        } catch(e) { return ''; }
      }

      function __orApplyTransform(val, tr) {
        if (!val) return '';
        if (tr === 'trim') return val.trim();
        if (tr === 'collapseWhitespace') return val.replace(/\s+/g, ' ').trim();
        if (tr === 'stripEpisodeSuffix') return val.replace(/\s*[-:|]\s*(?:episode|ep\.?|s\d+e\d+).*${'$'}/i, '').trim();
        if (tr === 'toAbsoluteUrl') return __orAbsUrl(val);
        if (tr === 'firstSrcsetUrl') {
          var parts = val.split(',');
          var best = parts[parts.length - 1] || parts[0] || '';
          return __orAbsUrl(best.trim().split(/\s+/)[0] || '');
        }
        return val;
      }

      function __orGetJsonLdBlocks() {
        var out = [];
        try {
          var scripts = document.querySelectorAll('script[type="application/ld+json"]');
          for (var i = 0; i < Math.min(scripts.length, 6); i++) {
            try {
              var ldText = scripts[i].textContent || '';
              if (ldText.length > 32768) continue;
              var parsed = JSON.parse(ldText);
              var list = Array.isArray(parsed) ? parsed : (parsed && Array.isArray(parsed['@graph']) ? parsed['@graph'] : [parsed]);
              for (var j = 0; j < list.length; j++) {
                var item = list[j];
                if (!item || typeof item !== 'object') continue;
                var target = item.mainEntity && typeof item.mainEntity === 'object' ? item.mainEntity : item;
                var tp = String(target['@type'] || '');
                if (/VideoObject|TVEpisode|Episode|Movie|TVSeries|CreativeWork/i.test(tp)) {
                  var img = target.thumbnailUrl || target.image || '';
                  if (Array.isArray(img)) img = img[0] || '';
                  if (img && typeof img === 'object') img = img.url || img.contentUrl || '';
                  out.push({
                    type: tp,
                    name: String(target.name || target.alternateName || '').slice(0, 140),
                    seriesName: String((target.partOfSeries && target.partOfSeries.name) || '').slice(0, 120),
                    seasonNumber: Number(target.seasonNumber || (target.partOfSeason && target.partOfSeason.seasonNumber) || 0) || 0,
                    episodeNumber: Number(target.episodeNumber || 0) || 0,
                    image: __orAbsUrl(String(img || ''))
                  });
                }
              }
            } catch(e){}
          }
        } catch(e){}
        return out.slice(0, 3);
      }

      window.__openReelRunRule = function(fieldsJsonStr) {
        var res = { title: '', season: '', episode: '', cover: '', matchedSelectors: 0, totalSelectors: 0 };
        try {
          if (!fieldsJsonStr) return JSON.stringify(res);
          var fields = typeof fieldsJsonStr === 'string' ? JSON.parse(fieldsJsonStr) : fieldsJsonStr;
          var ldBlocks = null;
          var keys = ['title', 'season', 'episode', 'cover'];
          for (var k = 0; k < keys.length; k++) {
            var fn = keys[k];
            var cands = fields[fn];
            if (!Array.isArray(cands)) continue;
            for (var i = 0; i < Math.min(cands.length, 3); i++) {
              var c = cands[i];
              if (!c || !c.type) continue;
              var val = '';
              try {
              if (c.type === 'selector' && c.selector) {
                if (/input|form|textarea|select|password/i.test(c.selector)) continue;
                res.totalSelectors++;
                var el = document.querySelector(c.selector);
                if (el) {
                  res.matchedSelectors++;
                  var attr = c.attr || 'textContent';
                  val = attr === 'textContent' ? (el.textContent || '') : (el.getAttribute(attr) || '');
                }
              } else if (c.type === 'meta' && c.name) {
                var metas = document.getElementsByTagName('meta');
                for (var mi = 0; mi < metas.length; mi++) {
                  if (metas[mi].getAttribute('property') === c.name ||
                      metas[mi].getAttribute('name') === c.name) {
                    val = metas[mi].getAttribute('content') || '';
                    break;
                  }
                }
              } else if (c.type === 'jsonld' && c.path) {
                if (!ldBlocks) ldBlocks = __orGetJsonLdBlocks();
                if (ldBlocks.length > 0) {
                  var p = c.path.replace(/^@graph\[\d+\]\./, '');
                  var ld0 = ldBlocks[0];
                  if (p === 'name' || p === 'headline') val = String(ld0.name || '');
                  else if (p === 'partOfSeries.name' || p === 'partOfTVSeries.name') val = String(ld0.seriesName || '');
                  else if (p === 'seasonNumber' || p === 'partOfSeason.seasonNumber') val = String(ld0.seasonNumber || '');
                  else if (p === 'episodeNumber') val = String(ld0.episodeNumber || '');
                  else if (p === 'image' || p === 'thumbnailUrl' || p === 'image.url') val = String(ld0.image || '');
                  else {
                    var cur = ld0;
                    var segs = p.split('.');
                    for (var sg = 0; sg < segs.length && cur && typeof cur === 'object'; sg++) cur = cur[segs[sg]];
                    val = (cur === undefined || cur === null) ? '' : String(cur);
                  }
                }
              } else if (c.type === 'regex_url') {
                val = location.href.slice(0, 500);
              } else if (c.type === 'regex_title') {
                val = (document.title || '').slice(0, 500);
              }

              if (val && c.regex) {
                try {
                  var rx = new RegExp(c.regex, 'i');
                  var mm = val.slice(0, 500).match(rx);
                  var grp = typeof c.group === 'number' ? c.group : 1;
                  val = (mm && mm[grp]) ? mm[grp] : '';
                } catch(e) { val = ''; }
              }
              if (val && Array.isArray(c.transforms)) {
                for (var t = 0; t < c.transforms.length; t++) {
                  val = __orApplyTransform(val, c.transforms[t]);
                }
              }
              } catch(e) { continue; }
              val = (val || '').trim();
              if (!val) continue;
              if (fn === 'title' && val.length < 2) continue;
              if ((fn === 'episode' || fn === 'season') && !/[0-9]/.test(val)) continue;
              if (fn === 'cover' && val.indexOf('http') !== 0) continue;
              res[fn] = val.slice(0, 240);
              break;
            }
          }
        } catch(e){}
        return JSON.stringify(res);
      };

      function __orBuildUniqueSelector(el) {
        try {
          if (!el || el.nodeType !== 1) return '';
          if (el.id && /^[A-Za-z][\w-]{1,40}${'$'}/.test(el.id) && document.querySelectorAll('#' + el.id).length === 1) {
            return '#' + el.id;
          }
          var parts = [];
          var cur = el;
          for (var depth = 0; depth < 5 && cur && cur.nodeType === 1 && cur !== document.body; depth++) {
            var tag = cur.tagName.toLowerCase();
            var cls = (typeof cur.className === 'string' ? cur.className : '').trim().split(/\s+/).filter(function(c){
              return c && c.length <= 28 && !/\d{4,}|active|selected|hover|focus/i.test(c);
            }).slice(0, 2);
            var seg = tag + (cls.length ? '.' + cls.join('.') : '');
            var parent = cur.parentElement;
            if (parent) {
              var sibs = parent.children;
              var same = 0, idx = 0;
              for (var s = 0; s < sibs.length; s++) {
                if (sibs[s].tagName === cur.tagName) {
                  same++;
                  if (sibs[s] === cur) idx = same;
                }
              }
              if (same > 1 && !cls.length) seg += ':nth-of-type(' + idx + ')';
            }
            parts.unshift(seg);
            var sel = parts.join(' > ');
            if (document.querySelectorAll(sel).length === 1) return sel;
            cur = parent;
          }
          return parts.join(' > ');
        } catch(e) { return ''; }
      }

      function __orCollectSnapshot() {
        var t0 = Date.now();
        var meta = {};
        function getMeta(sel) {
          var el = document.querySelector(sel);
          return el ? (el.getAttribute('content') || el.getAttribute('href') || '').trim() : '';
        }
        meta.ogTitle = getMeta('meta[property="og:title"]').slice(0, 160);
        meta.ogSiteName = getMeta('meta[property="og:site_name"]').slice(0, 80);
        meta.ogType = getMeta('meta[property="og:type"]').slice(0, 40);
        meta.ogDesc = getMeta('meta[property="og:description"]').slice(0, 300);
        meta.twitterTitle = getMeta('meta[name="twitter:title"]').slice(0, 160);
        meta.desc = getMeta('meta[name="description"]').slice(0, 300);
        var microName = document.querySelector('[itemprop="name"]');
        if (microName) meta.microdataName = (microName.getAttribute('content') || microName.textContent || '').trim().slice(0, 140);

        var jsonLd = __orGetJsonLdBlocks();

        var mediaSession = null;
        try {
          if (navigator.mediaSession && navigator.mediaSession.metadata) {
            var m = navigator.mediaSession.metadata;
            var artUrl = '';
            if (m.artwork && m.artwork.length) {
              var bestArt = null, bestArtSize = -1;
              for (var ai = 0; ai < m.artwork.length; ai++) {
                var sz = 0;
                var szm = String(m.artwork[ai].sizes || '').match(/(\d+)x(\d+)/);
                if (szm) sz = parseInt(szm[1], 10) * parseInt(szm[2], 10);
                if (sz >= bestArtSize) { bestArtSize = sz; bestArt = m.artwork[ai]; }
              }
              artUrl = __orAbsUrl((bestArt && bestArt.src) || '');
            }
            mediaSession = {
              title: String(m.title || '').slice(0, 140),
              artist: String(m.artist || '').slice(0, 100),
              album: String(m.album || '').slice(0, 120),
              artwork: artUrl
            };
          }
        } catch(e){}

        var headings = [];
        var candidates = [];
        var hNodes = document.querySelectorAll('h1, h2');
        for (var i = 0; i < Math.min(hNodes.length, 8); i++) {
          var txt = (hNodes[i].textContent || '').replace(/\s+/g, ' ').trim();
          if (txt.length >= 2 && txt.length <= 140) {
            headings.push(hNodes[i].tagName.toLowerCase() + ': ' + txt);
            if (candidates.length < 14) {
              var sel = __orBuildUniqueSelector(hNodes[i]);
              if (sel) candidates.push({ sel: sel, tag: hNodes[i].tagName.toLowerCase(), text: txt.slice(0, 100), attr: 'textContent' });
            }
          }
        }

        var breadcrumb = '';
        var bcEl = document.querySelector('[aria-label*="breadcrumb" i], .breadcrumb, .breadcrumbs, nav ol');
        if (bcEl) breadcrumb = (bcEl.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 200);

        var active = [];
        var actNodes = document.querySelectorAll('[aria-current], .episode.active, .ep.active, [class*="episode" i] .active, [class*="episode" i] .current, [class*="episode" i] .selected');
        for (var a = 0; a < Math.min(actNodes.length, 5); a++) {
          var at = (actNodes[a].textContent || '').replace(/\s+/g, ' ').trim();
          if (at && at.length <= 80 && active.indexOf(at) === -1) {
            active.push(at);
            if (candidates.length < 18) {
              var asel = __orBuildUniqueSelector(actNodes[a]);
              if (asel) candidates.push({ sel: asel, tag: actNodes[a].tagName.toLowerCase(), text: at, attr: 'textContent' });
            }
          }
        }

        // Video info (largest visible)
        var videoInfo = {};
        var mainVid = null;
        var vids = document.getElementsByTagName('video');
        var bestArea = -1;
        for (var v = 0; v < Math.min(vids.length, 4); v++) {
          var r = vids[v].getBoundingClientRect();
          var area = r.width * r.height;
          if (!vids[v].paused) area += 1000000;
          if (area > bestArea) { bestArea = area; mainVid = vids[v]; }
          if (!vids[v].dataset.orTrk) {
            vids[v].dataset.orTrk = '1';
            vids[v].addEventListener('loadedmetadata', function(){ window.__openReelCollectAndSend('video'); }, { passive: true });
            vids[v].addEventListener('play', function(){
              __orExtractCount = 0;
              __orSameFpCount = 0;
              setTimeout(function(){ window.__openReelCollectAndSend('play'); }, 1200);
            }, { passive: true });
          }
        }
        if (mainVid) {
          var vsrc = mainVid.currentSrc || mainVid.src || '';
          if (vsrc && vsrc.indexOf('blob:') !== 0) {
            var fn = vsrc.split('?')[0].split('/').pop() || '';
            if (fn) videoInfo.file = fn.slice(0, 120);
          }
          if (mainVid.duration && isFinite(mainVid.duration)) {
            videoInfo.durationMin = Math.round(mainVid.duration / 60);
          }
        }

        // Cover candidates (top 8)
        var images = [];
        var seenImg = {};
        var badImgRe = /avatar|logo|icon|sprite|ads?|banner|favicon|pixel|tracker/i;
        function pushImg(url, w, h, alt, kind, aboveFold) {
          var abs = __orAbsUrl(url);
          if (!abs || seenImg[abs] || /\.svg(\?|${'$'})/i.test(abs)) return;
          if (kind !== 'og' && kind !== 'twitter' && kind !== 'jsonld' && kind !== 'mediasession' && kind !== 'poster' && kind !== 'favicon') {
            if ((w > 0 && h > 0 && (w < 120 || h < 120)) || badImgRe.test(alt || '')) return;
            if (w > 0 && h > 0) {
              var asp = w / h;
              if (asp > 3 || asp < 0.3) return;
            }
          }
          seenImg[abs] = 1;
          images.push({ i: images.length, fullUrl: abs, src: abs.split('?')[0].slice(0, 140), w: w || 0, h: h || 0, alt: (alt || '').slice(0, 100), kind: kind, aboveFold: !!aboveFold });
        }

        pushImg(getMeta('meta[property="og:image"]') || getMeta('meta[property="og:image:secure_url"]'), 0, 0, '', 'og', true);
        pushImg(getMeta('link[rel="image_src"]'), 0, 0, '', 'og', true);
        pushImg(getMeta('meta[name="twitter:image"]') || getMeta('meta[name="twitter:image:src"]'), 0, 0, '', 'twitter', true);
        for (var li = 0; li < jsonLd.length; li++) { if (jsonLd[li].image) pushImg(jsonLd[li].image, 0, 0, jsonLd[li].name, 'jsonld', true); }
        if (mediaSession && mediaSession.artwork) pushImg(mediaSession.artwork, 0, 0, mediaSession.title, 'mediasession', true);
        if (mainVid && mainVid.poster) pushImg(mainVid.poster, 0, 0, '', 'poster', true);

        var imgEls = document.querySelectorAll('img');
        for (var im = 0; im < Math.min(imgEls.length, 30) && images.length < 8; im++) {
          if (Date.now() - t0 > 40) break;
          var ie = imgEls[im];
          var clsId = (ie.className || '') + ' ' + (ie.id || '') + ' ' + (ie.alt || '');
          if (badImgRe.test(clsId)) continue;
          var ir = ie.getBoundingClientRect();
          var iw = ie.naturalWidth || Math.round(ir.width);
          var ih = ie.naturalHeight || Math.round(ir.height);
          var srcset = ie.getAttribute('srcset') || ie.getAttribute('data-srcset') || '';
          var srcsetUrl = '';
          if (srcset) {
            var ssParts = srcset.split(',');
            srcsetUrl = (ssParts[ssParts.length - 1] || '').trim().split(/\s+/)[0] || '';
          }
          var src = ie.currentSrc || ie.getAttribute('data-src') || ie.getAttribute('data-original') || ie.getAttribute('data-lazy-src') || srcsetUrl || ie.getAttribute('src') || '';
          pushImg(src, iw, ih, ie.alt || '', 'img', ir.top >= 0 && ir.top < (window.innerHeight || 700));
          if (candidates.length < 20 && iw >= 150 && ih >= 150) {
            var isel = __orBuildUniqueSelector(ie);
            if (isel) candidates.push({ sel: isel, tag: 'img', text: (ie.alt || '').slice(0, 60), attr: ie.getAttribute('data-src') ? 'data-src' : 'src' });
          }
        }

        // Signals & targeted text excerpt (no body.innerText)
        var signals = [];
        var sigRe = /(?:S\d{1,2}\s*E\d{1,3}|season\s*\d+[^.\n]{0,20}episode\s*\d+|episode\s*[-:#]?\s*\d+|فصل\s*[۰-۹\d]+[^.\n]{0,20}قسمت\s*[۰-۹\d]+|قسمت\s*[۰-۹\d]+)/i;
        var textParts = [];
        var textLen = 0;
        var roots = document.querySelectorAll('main, [role="main"], article, [class*="detail" i], [class*="info" i], [class*="episode" i], [class*="title" i]');
        var badSubtreeRe = /comment|related|recommend|similar|sidebar|menu|cookie|popup|modal|advert|social|share/i;
        var usedRoots = [];
        for (var rt = 0; rt < Math.min(roots.length, 12) && textLen < 2400; rt++) {
          if (Date.now() - t0 > 45) break;
          var rEl = roots[rt];
          if (badSubtreeRe.test((rEl.className || '') + ' ' + (rEl.id || ''))) continue;
          var nested = false;
          for (var ur = 0; ur < usedRoots.length; ur++) {
            if (usedRoots[ur].contains(rEl) || rEl.contains(usedRoots[ur])) { nested = true; break; }
          }
          if (nested) continue;
          usedRoots.push(rEl);
          var rawTxt = (rEl.textContent || '').slice(0, 6000).replace(/\s+/g, ' ').trim();
          if (rawTxt.length < 3) continue;
          var sm = rawTxt.match(sigRe);
          if (sm && signals.length < 10 && signals.indexOf(sm[0]) === -1) signals.push(sm[0].slice(0, 100));
          var slice = rawTxt.slice(0, 2400 - textLen);
          textParts.push(slice);
          textLen += slice.length;
        }

        var hasPassword = !!document.querySelector('input[type="password"]');
        var ruleResult = null;
        if (window.__openReelRuleFields) {
          try { ruleResult = JSON.parse(window.__openReelRunRule(window.__openReelRuleFields)); } catch(e){}
        }

        return {
          v: 1,
          host: location.hostname || '',
          url: location.href,
          title: (document.title || '').slice(0, 200),
          lang: (document.documentElement && document.documentElement.lang) || '',
          meta: meta,
          jsonLd: jsonLd,
          mediaSession: mediaSession,
          headings: headings,
          breadcrumb: breadcrumb,
          active: active,
          signals: signals,
          video: videoInfo,
          images: images.slice(0, 8),
          text: textParts.join('\n').slice(0, 2500),
          candidates: candidates.slice(0, 20),
          hasPasswordField: hasPassword,
          ruleResult: ruleResult
        };
      }

      window.__openReelCollectAndSend = function(reason) {
        try {
          if (!window.__openReelIsTracked || !window.OpenReelBridge || !window.OpenReelBridge.onTrackerSnapshot) return;
          if (__orScrolling && reason === 'mutation') return;
          var now = Date.now();
          if (reason !== 'manual' && now - __orLastExtractTs < 2000) return;
          if (reason !== 'manual' && __orExtractCount >= 7) return;
          var cheapFp = '';
          try {
            var h1 = document.querySelector('h1');
            var ogT = document.querySelector('meta[property="og:title"]');
            var ogI = document.querySelector('meta[property="og:image"]');
            var vid0 = document.querySelector('video');
            var ifr0 = document.querySelector('iframe[src]');
            cheapFp = location.href + '|' + (document.title || '') + '|' +
              (h1 ? (h1.textContent || '').trim().slice(0, 120) : '') + '|' +
              (ogT ? (ogT.getAttribute('content') || '') : '') + '|' +
              (ogI ? (ogI.getAttribute('content') || '') : '') + '|' +
              (vid0 ? ((vid0.currentSrc || vid0.src || '').split('?')[0] + ':' + Math.round(vid0.duration || 0)) : '') + '|' +
              (ifr0 ? (ifr0.getAttribute('src') || '').split('?')[0] : '');
          } catch(e) {}
          if (reason !== 'manual' && cheapFp && cheapFp === __orLastFp) {
            __orSameFpCount++;
            __orLastExtractTs = now;
            return;
          }
          var snap = __orCollectSnapshot();
          var fp = cheapFp || (snap.url + '|' + snap.title);
          __orLastFp = fp;
          __orSameFpCount = 0;
          __orLastExtractTs = now;
          __orExtractCount++;
          var payload = JSON.stringify(snap);
          if (payload.length > 12288) {
            snap.text = (snap.text || '').slice(0, 800);
            snap.candidates = (snap.candidates || []).slice(0, 10);
            payload = JSON.stringify(snap);
          }
          window.OpenReelBridge.onTrackerSnapshot(payload);
        } catch(e){}
      };

      function __orArmObserver() {
        __orObsArmUntil = Date.now() + 15000;
        __orExtractCount = 0;
        __orSameFpCount = 0;
        if (!__orObs) {
          __orObs = new MutationObserver(function() {
            if (Date.now() > __orObsArmUntil) {
              __orObs.disconnect();
              return;
            }
            if (__orObsTimer) clearTimeout(__orObsTimer);
            __orObsTimer = setTimeout(function(){ window.__openReelCollectAndSend('mutation'); }, 400);
          });
        }
        try {
          __orObs.observe(document.documentElement || document, { childList: true, subtree: true });
        } catch(e){}
      }

      window.__openReelOnRoute = function() {
        __orLastFp = '';
        __orArmObserver();
        setTimeout(function(){ window.__openReelCollectAndSend('route'); }, 800);
      };

      window.addEventListener('scroll', function() {
        __orScrolling = true;
        if (__orScrollTimer) clearTimeout(__orScrollTimer);
        __orScrollTimer = setTimeout(function(){ __orScrolling = false; }, 300);
      }, { passive: true });

      window.addEventListener('pagehide', function() {
        if (__orObs) __orObs.disconnect();
      });

      __orArmObserver();
      setTimeout(function(){ window.__openReelCollectAndSend('initial'); }, 800);
    }
  } catch(err){}
})();
""".trimIndent()
    }
}
