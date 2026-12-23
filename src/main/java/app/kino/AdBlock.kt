package app.kino

import java.io.BufferedReader

/** Silnik reguł w formacie Adblock Plus / uBlock Origin. Bez zależności od Androida, żeby dało się go testować. */
class AdBlock {
  companion object {
    const val SCRIPT = 1; const val IMAGE = 2; const val STYLE = 4; const val FRAME = 8
    const val XHR = 16; const val MEDIA = 32; const val FONT = 64; const val OTHER = 128
    const val POPUP = 256; const val ANY = 255
    private val TYPES = mapOf("script" to SCRIPT, "image" to IMAGE, "stylesheet" to STYLE, "css" to STYLE, "subdocument" to FRAME, "frame" to FRAME,
      "xmlhttprequest" to XHR, "xhr" to XHR, "media" to MEDIA, "font" to FONT, "object" to OTHER, "other" to OTHER, "ping" to OTHER, "beacon" to OTHER,
      "websocket" to OTHER, "webrtc" to OTHER, "popup" to POPUP, "popunder" to POPUP, "all" to (ANY or POPUP))
    private val IGNORED = setOf("important", "match-case", "document", "doc", "genericblock", "")
    private val COMMON = setOf("http", "https", "www", "com", "net", "org", "js")
    private val SECOND = setOf("com", "co", "net", "org", "gov", "edu", "ac", "info", "biz", "waw")
    private val HOST = Regex("[a-z0-9._-]+")
    private val OPTIONS = Regex("^[~a-z0-9_-]+(=|,|$)", RegexOption.IGNORE_CASE)
    private val EXTENDED = listOf(":-abp-", ":has-text(", ":matches-", ":upward(", ":xpath(", ":remove", ":watch-attr(", ":min-text-length(",
      ":others(", ":contains(", ":nth-ancestor(", ":style(", ":if", "+js(", "{", "}")

    fun host(url: String): String {
      val s = url.indexOf("://"); if (s < 0) return ""
      var end = s + 3; while (end < url.length && url[end] !in "/?#") end++
      return url.substring(s + 3, end).substringAfterLast('@').substringBefore(':').lowercase()
    }
    /** Domena główna: a.b.example.co.uk -> example.co.uk */
    fun base(host: String): String {
      val p = host.split('.')
      if (p.size < 3 || p.last().all { it.isDigit() }) return host
      return p.takeLast(if (p.last().length == 2 && p[p.size - 2] in SECOND) 3 else 2).joinToString(".")
    }
    private fun within(host: String, domain: String): Boolean {
      if (domain.endsWith(".*")) return entities(host).any { it == domain }
      return host == domain || (host.endsWith(domain) && host[host.length - domain.length - 1] == '.')
    }
    private fun suffixes(host: String) = generateSequence(host) { h -> h.substringAfter('.', "").takeIf { it.isNotEmpty() } }
    private fun entities(host: String): List<String> {
      val name = base(host).substringBefore('.'); val front = host.substringBefore(".$name.", "")
      return suffixes(if (front.isEmpty() || front == host) name else "$front.$name").map { "$it.*" }.toList()
    }
    private fun word(c: Char) = c in 'a'..'z' || c in '0'..'9' || c == '%'
    private fun separator(c: Char) = !(c in 'a'..'z' || c in '0'..'9' || c == '_' || c == '-' || c == '.' || c == '%')
  }

  private class Rule(val text: String, val start: Int, val end: Boolean, val types: Int, val third: Int,
                     val on: List<String>?, val off: List<String>?, val regex: Regex?) {
    fun fits(url: String, page: String, type: Int, isThird: Boolean): Boolean {
      if (types and type == 0 || (third == 1 && !isThird) || (third == -1 && isThird)) return false
      if (on != null && on.none { within(page, it) }) return false
      if (off != null && off.any { within(page, it) }) return false
      if (regex != null) return regex.containsMatchIn(url)
      if (start == 1) return at(url, 0)
      if (start == 2) {
        var i = url.indexOf("://") + 3
        while (i < url.length) {
          if (at(url, i)) return true
          while (i < url.length && url[i] != '.') { if (url[i] == '/' || url[i] == '?') return false; i++ }
          i++
        }
        return false
      }
      return (0..url.length).any { at(url, it) }
    }
    private fun at(u: String, from: Int): Boolean {
      var i = from; var p = 0; var star = -1; var mark = 0
      while (true) {
        if (p == text.length) { if (!end || i == u.length) return true }
        else if (text[p] == '*') { star = ++p; mark = i; continue }
        else if (i < u.length && (text[p] == u[i] || (text[p] == '^' && separator(u[i])))) { p++; i++; continue }
        else if (i == u.length && text[p] == '^') { p++; continue }
        if (star < 0 || mark >= u.length) return false
        p = star; i = ++mark
      }
    }
  }

  private class Index {
    val hosts = HashSet<String>(); val thirdHosts = HashSet<String>()
    val byToken = HashMap<String, MutableList<Rule>>(); val rest = ArrayList<Rule>()
    fun add(r: Rule) {
      if (r.regex == null && r.start == 2 && r.text.endsWith('^') && r.on == null && r.off == null && r.types == ANY && r.third >= 0) {
        val h = r.text.dropLast(1)
        if (HOST.matches(h)) { (if (r.third == 1) thirdHosts else hosts).add(h); return }
      }
      val key = if (r.regex == null) token(r) else null
      if (key == null) rest.add(r) else byToken.getOrPut(key) { ArrayList(1) }.add(r)
    }
    private fun token(r: Rule): String? {
      val t = r.text; var best: String? = null; var i = 0
      while (i < t.length) {
        if (!word(t[i])) { i++; continue }
        val s = i; while (i < t.length && word(t[i])) i++
        val left = if (s == 0) r.start > 0 else t[s - 1] != '*'
        val right = if (i == t.length) r.end else t[i] != '*'
        if (left && right && i - s > 1) { val w = t.substring(s, i); if (w !in COMMON && w.length > (best?.length ?: 0)) best = w }
      }
      return best
    }
    fun hit(url: String, tokens: Set<String>, host: String, page: String, type: Int, third: Boolean): Boolean {
      if (suffixes(host).any { it in hosts || (third && it in thirdHosts) }) return true
      return tokens.any { t -> byToken[t]?.any { it.fits(url, page, type, third) } == true } || rest.any { it.fits(url, page, type, third) }
    }
  }

  private val block = Index(); private val allow = Index()
  private val generic = LinkedHashSet<String>()
  private val special = HashMap<String, MutableList<String>>(); private val shown = HashMap<String, MutableSet<String>>()
  private val noGeneric = HashSet<String>(); private val noHide = HashSet<String>()
  var rules = 0; private set
  private val genericCss by lazy { css(generic) }

  fun read(reader: BufferedReader) {
    var skip = 0
    reader.forEachLine { raw ->
      val line = raw.trim()
      when {
        line.startsWith("!#if") -> skip++
        line.startsWith("!#endif") -> if (skip > 0) skip--
        skip > 0 || line.length < 4 || line[0] == '!' || (line[0] == '[' && line.endsWith("]")) || line.startsWith("# ") -> {}
        else -> runCatching { if (!hiding(line)) network(line) }
      }
    }
  }

  private fun hiding(line: String): Boolean {
    val i = line.indexOf('#'); if (i < 0 || i + 1 >= line.length) return false
    val rest = line.substring(i)
    val unhide = rest.startsWith("#@#")
    if (!unhide && !rest.startsWith("##")) return Regex("^#@?[?$%]+#").containsMatchIn(rest)
    val selector = rest.substring(if (unhide) 3 else 2).trim()
    if (selector.isEmpty() || selector[0] == '^' || EXTENDED.any { it in selector }) return true
    val domains = line.substring(0, i).lowercase().split(',').map { it.trim() }.filter { it.isNotEmpty() }
    val (off, on) = domains.partition { it[0] == '~' }
    if (unhide) { if (on.isEmpty()) generic.remove(selector) else on.forEach { shown.getOrPut(it) { HashSet() }.add(selector) } }
    else {
      if (on.isEmpty()) generic.add(selector) else on.forEach { special.getOrPut(it) { ArrayList(2) }.add(selector) }
      off.forEach { shown.getOrPut(it.drop(1)) { HashSet() }.add(selector) }
    }
    rules++
    return true
  }

  private fun network(line: String) {
    val except = line.startsWith("@@")
    var t = if (except) line.drop(2) else line
    var types = 0; var not = 0; var third = 0
    var on: List<String>? = null; var off: List<String>? = null
    val cut = t.lastIndexOf('$')
    if (cut >= 0 && OPTIONS.containsMatchIn(t.substring(cut + 1))) {
      val options = t.substring(cut + 1).split(','); t = t.substring(0, cut)
      for (o in options) {
        val name = o.substringBefore('=').lowercase().trim(); val negated = name.startsWith("~"); val key = name.removePrefix("~")
        when {
          key == "third-party" || key == "3p" -> third = if (negated) -1 else 1
          key == "first-party" || key == "1p" -> third = if (negated) 1 else -1
          key == "domain" || key == "from" -> {
            val (n, y) = o.substringAfter('=').lowercase().split('|').partition { it.startsWith("~") }
            on = y.ifEmpty { null }; off = n.map { it.drop(1) }.ifEmpty { null }
          }
          key in TYPES -> if (negated) not = not or TYPES[key]!! else types = types or TYPES[key]!!
          except && key in setOf("generichide", "ghide") -> { noGeneric.add(ruleHost(t)); return }
          except && key in setOf("elemhide", "ehide") -> { noHide.add(ruleHost(t)); return }
          key in IGNORED || (key.startsWith("redirect") && key != "redirect-rule") -> {}
          else -> return
        }
      }
    }
    if (types == 0) types = ANY
    types = types and not.inv()
    if (t.length > 2 && t.startsWith("/") && t.endsWith("/")) {
      (if (except) allow else block).add(Rule("", 0, false, types, third, on, off, Regex(t.substring(1, t.length - 1), RegexOption.IGNORE_CASE)))
      rules++; return
    }
    val start = if (t.startsWith("||")) 2 else if (t.startsWith("|")) 1 else 0
    t = t.drop(start); val end = t.endsWith("|"); if (end) t = t.dropLast(1)
    t = t.lowercase(); if (start == 0) t = t.trimStart('*'); if (!end) t = t.trimEnd('*')
    if (t.length < 2 && on == null) return
    (if (except) allow else block).add(Rule(t, start, end, types, third, on, off, null)); rules++
  }
  private fun ruleHost(t: String) = t.trimStart('|', '*', '.').lowercase().takeWhile { it !in "/^*|" }

  fun blocks(address: String, page: String, type: Int): Boolean {
    val url = address.take(4000).lowercase(); val host = host(url)
    if (host.isEmpty()) return false
    val third = base(host) != base(page)
    val tokens = HashSet<String>(); var i = 0
    while (i < url.length) {
      if (!word(url[i])) { i++; continue }
      val s = i; while (i < url.length && word(url[i])) i++
      if (i - s > 1) tokens.add(url.substring(s, i))
    }
    return block.hit(url, tokens, host, page, type, third) && !allow.hit(url, tokens, host, page, type, third)
  }

  /** Arkusz stylów ukrywający miejsca po reklamach na danej stronie. */
  fun hide(host: String, top: Boolean): String {
    val up = suffixes(host).toList()
    if (up.any { it in noHide }) return ""
    val keys = up + entities(host)
    val visible = keys.flatMapTo(HashSet()) { shown[it] ?: emptySet() }
    val own = css(keys.flatMap { special[it] ?: emptyList() }.filter { it !in visible })
    if (!top || up.any { it in noGeneric }) return own
    return own + if (visible.none { it in generic }) genericCss else css(generic.filter { it !in visible })
  }
  private fun css(list: Collection<String>) = buildString { list.forEach { append(it).append("{display:none!important}\n") } }
}
