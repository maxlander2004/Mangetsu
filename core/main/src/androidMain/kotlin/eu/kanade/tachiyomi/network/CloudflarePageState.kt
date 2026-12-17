package eu.kanade.tachiyomi.network

/**
 * JavaScript that reports whether the current WebView page is still a Cloudflare challenge,
 * a firewall block page, or ordinary page content. Returns one of:
 * "blocked", "challenge", "loading", "empty", "ok".
 */
const val CLOUDFLARE_PAGE_STATE_JS = """(function(){
  try {
    var title = document.title || '';
    var body = document.body ? document.body.innerText : '';
    var low = (title + ' ' + body).toLowerCase();
    if (low.indexOf('sorry, you have been blocked') >= 0 || low.indexOf('why have i been blocked') >= 0) return 'blocked';
    if (low.indexOf('just a moment') >= 0 ||
        low.indexOf('performing security verification') >= 0 ||
        low.indexOf('checking your browser') >= 0 ||
        low.indexOf('verifying you are human') >= 0 ||
        low.indexOf('verify you are human') >= 0 ||
        low.indexOf('enable javascript and cookies') >= 0 ||
        document.querySelector('#challenge-form,#cf-challenge-running,#challenge-error-title,#challenge-error-text,.cf-turnstile') != null) return 'challenge';
    if (document.readyState !== 'complete') return 'loading';
    if (body.trim().length < 20) return 'empty';
    return 'ok';
  } catch(e) { return 'loading'; }
})()"""
