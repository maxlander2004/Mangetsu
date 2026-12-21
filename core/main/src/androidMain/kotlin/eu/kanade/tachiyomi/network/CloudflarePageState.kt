package eu.kanade.tachiyomi.network

/**
 * JavaScript that reports whether the current WebView page is still a Cloudflare challenge,
 * a firewall block page, an interactive challenge that needs a human tap, or ordinary page
 * content. Returns one of: "blocked", "interactive", "challenge", "loading", "ok".
 *
 * Note: the old "empty" state is intentionally gone; short text bodies (e.g. "0") are "ok".
 */
const val CLOUDFLARE_PAGE_STATE_JS = """(function(){
  try {
    var href = window.location && window.location.href ? window.location.href : '';
    if (!href || href === 'about:blank') return 'loading';
    if (document.readyState !== 'interactive' && document.readyState !== 'complete') return 'loading';
    var title = document.title || '';
    var body = document.body ? (document.body.innerText || '') : '';
    var low = (title + ' ' + body).toLowerCase();
    if (low.indexOf('attention required') >= 0 || low.indexOf('access denied') >= 0 ||
        low.indexOf('sorry, you have been blocked') >= 0 || low.indexOf('why have i been blocked') >= 0) return 'blocked';
    if (low.indexOf('just a moment') >= 0 ||
        low.indexOf('verify you are human') >= 0 ||
        low.indexOf('confirm you are human') >= 0) {
      // A checkbox or an interactive Turnstile widget cannot finish without a tap.
      var boxes = ['#challenge-stage input[type=checkbox]', '.cf-turnstile input[type=checkbox]', 'input[type=checkbox][name^="cf-"]', '#challenge-stage iframe', '.cf-turnstile iframe'];
      for (var b = 0; b < boxes.length; b++) {
        var box = document.querySelector(boxes[b]);
        if (box) {
          var boxStyle = window.getComputedStyle ? window.getComputedStyle(box) : null;
          var boxHidden = boxStyle && (boxStyle.display === 'none' || boxStyle.visibility === 'hidden' || boxStyle.opacity === '0');
          var boxRect = box.getBoundingClientRect ? box.getBoundingClientRect() : {width:0,height:0};
          if (!boxHidden && boxRect.width > 0 && boxRect.height > 0) return 'interactive';
        }
      }
    }
    if (low.indexOf('just a moment') >= 0 ||
        low.indexOf('un instant') >= 0 ||
        low.indexOf('einen moment') >= 0 ||
        low.indexOf('un momento') >= 0 ||
        low.indexOf('один момент') >= 0 ||
        low.indexOf('performing security verification') >= 0 ||
        low.indexOf('checking your browser') >= 0 ||
        low.indexOf('verifying you are human') >= 0 ||
        low.indexOf('enable javascript and cookies') >= 0) return 'challenge';
    var nodes = ['#challenge-running', '#challenge-stage', '#cf-challenge-running', '.cf-browser-verification', '#turnstile-wrapper', '#cf-please-wait', '.cf-turnstile'];
    for (var i = 0; i < nodes.length; i++) {
      var el = document.querySelector(nodes[i]);
      if (el) {
        var style = window.getComputedStyle ? window.getComputedStyle(el) : null;
        var hidden = false;
        if (style) {
          if (style.display === 'none' || style.visibility === 'hidden' || style.opacity === '0') hidden = true;
        }
        if (!hidden) {
          var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : {width:0,height:0};
          if (rect.width > 0 && rect.height > 0) return 'challenge';
        }
      }
    }
    if (document.body && (document.body.children.length > 0 || (document.body.textContent || '').trim().length > 0)) return 'ok';
    return 'loading';
  } catch(e) { return 'loading'; }
})()"""