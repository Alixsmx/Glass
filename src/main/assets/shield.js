(function () {
  var api = window.kinoShield, top = window === window.top
  if (!api || window.__kinoShield) return
  Object.defineProperty(window, '__kinoShield', { value: true })
  var css = api.css(location.hostname, top)
  if (css == null) return // tarcza wyłączona na tej stronie

  function paint() {
    try {
      var s = new CSSStyleSheet(); s.replaceSync(css)
      document.adoptedStyleSheets = Array.prototype.concat.call([], Array.from(document.adoptedStyleSheets), s)
    } catch (e) {
      var t = document.createElement('style'); t.textContent = css; (document.head || document.documentElement).appendChild(t)
    }
  }
  if (css) paint()

  // Zablokowana ramka prosi o ukrycie samej siebie, żeby nie została biała dziura.
  addEventListener('message', function (e) {
    if (e.data !== 'kino-blocked') return
    document.querySelectorAll('iframe').forEach(function (f) { if (f.contentWindow === e.source) f.style.setProperty('display', 'none', 'important') })
  })

  // Udajemy, że reklamy się wczytały, żeby strony nie blokowały filmu.
  window.adsbygoogle = { loaded: true, push: function () {} }
  window.canRunAds = true

  if (!/(^|\.)(youtube|youtube-nocookie)\.com$/.test(location.hostname)) return
  var KEYS = ['adPlacements', 'playerAds', 'adSlots', 'adBreakHeartbeatParams']
  function prune(o) {
    if (o && typeof o === 'object') {
      KEYS.forEach(function (k) { if (k in o) delete o[k] })
      if (o.playerResponse) prune(o.playerResponse)
      if (Array.isArray(o)) o.forEach(function (x) { if (x && x.playerResponse) prune(x.playerResponse) })
    }
    return o
  }
  var parse = JSON.parse, json = Response.prototype.json, first
  JSON.parse = function () { return prune(parse.apply(this, arguments)) }
  Response.prototype.json = function () { return json.apply(this, arguments).then(prune) }
  Object.defineProperty(window, 'ytInitialPlayerResponse', { configurable: true, get: function () { return first }, set: function (v) { first = prune(v) } })
  setInterval(function () {
    var b = document.querySelector('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button'); if (b) b.click()
    var v = document.querySelector('.ad-showing video'); if (v && v.duration > 0 && v.currentTime < v.duration - 0.2) v.currentTime = v.duration
  }, 300)
})()
