package com.mahanoriginal.openreel.adblock

import org.json.JSONArray
import org.json.JSONObject

object CosmeticScriptBuilder {

    fun buildEarlyShieldScript(
        selectors: List<String>,
        scriptlets: List<String>,
        adBlockEnabled: Boolean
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

    if (window.__openReelShieldV2) return;
    window.__openReelShieldV2 = true;

    var adTokenRe = /(^|[-_\s])(ad|ads|advert|banner|popunder|popup-ad|sponsor|interstitial|clickunder|vast|exo|mgid|taboola|outbrain|adsterra|propeller)([-_\s]|$)/i;
    var lastSweep = 0;
    var sweepTimer = null;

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
      var textLen = (el.innerText || '').trim().length;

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
      if (now - lastSweep < 120) return;
      lastSweep = now;
      var hiddenCount = 0;
      try {
        var candidates = document.querySelectorAll('a[target="_blank"], div[style*="z-index"], div[style*="position: fixed"], div[style*="position:fixed"], iframe');
        var limit = Math.min(candidates.length, 140);
        for (var i = 0; i < limit; i++) {
          var el = candidates[i];
          if (el.dataset && el.dataset.orHidden) continue;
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
      if (sweepTimer) clearTimeout(sweepTimer);
      sweepTimer = setTimeout(sweepDom, 150);
    }

    if (AD_ENABLED) {
      document.addEventListener('click', function(ev) {
        try {
          var t = ev.target;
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
            if ((a.innerText || '').trim().length === 0 && rect.width > 180 && rect.height > 120) {
              ev.preventDefault();
              ev.stopImmediatePropagation();
              a.style.setProperty('display', 'none', 'important');
              if (window.OpenReelBridge) window.OpenReelBridge.onPopupBlocked();
            }
          }
        } catch(e){}
      }, true);

      var obs = new MutationObserver(scheduleSweep);
      obs.observe(document.documentElement || document, { childList: true, subtree: true });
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
          'link[rel="apple-touch-icon"]',
          'link[rel="apple-touch-icon-precomposed"]',
          'link[rel="icon"]',
          'link[rel="shortcut icon"]'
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
      return res;
    };
    var origReplace = history.replaceState;
    history.replaceState = function() {
      var res = origReplace.apply(this, arguments);
      setTimeout(notifyMeta, 250);
      return res;
    };
    window.addEventListener('popstate', function(){ setTimeout(notifyMeta, 250); });
    window.addEventListener('hashchange', function(){ setTimeout(notifyMeta, 250); });
    window.addEventListener('load', function(){ setTimeout(notifyMeta, 300); setTimeout(scheduleSweep, 400); });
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
  } catch(err){}
})();
""".trimIndent()
    }
}
