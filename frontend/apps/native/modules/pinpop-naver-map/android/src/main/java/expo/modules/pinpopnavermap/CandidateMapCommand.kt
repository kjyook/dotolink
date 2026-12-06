package expo.modules.pinpopnavermap

import org.json.JSONObject
import org.json.JSONTokener

data class CandidateMapCommand(val session: String, val revision: Long, val markers: List<Marker>, val selected: String?, val picking: Boolean = false) {
  data class Marker(val id: String, val latitude: Double, val longitude: Double)
  fun accepts(next: CandidateMapCommand) = next.session == session && next.picking == picking && next.revision >= revision
  fun event(type: String, marker: String? = null): String? {
    if (type !in listOf("ready", "failed", "select") || (type == "select" && (picking || markers.none { it.id == marker }))) return null
    return JSONObject().put("version", 1).put("type", type).put("session", session)
      .put("revision", if (type == "ready") 0 else revision).also { if (marker != null) it.put("markerId", marker) }.toString()
  }
  fun locationEvent(longitude: Double, latitude: Double): String? {
    if (!picking || !longitude.isFinite() || !latitude.isFinite() || longitude !in -180.0..180.0 || latitude !in -90.0..90.0) return null
    return JSONObject().put("schemaVersion", 2).put("sessionId", session).put("revision", revision)
      .put("type", "LOCATION_SELECTED").put("longitude", longitude).put("latitude", latitude).toString()
  }
  companion object {
    private val uuid = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private fun number(value: Any?): Double? = (value as? Number)?.toDouble()?.takeIf { it.isFinite() }
    private fun keys(value: JSONObject) = value.keys().asSequence().toSet()
    private fun parseLocation(v: JSONObject): CandidateMapCommand? {
      val session = v.opt("sessionId") as? String
      val revision = number(v.opt("revision"))
      if (keys(v) != setOf("schemaVersion", "sessionId", "revision", "mode", "center") ||
        v.opt("mode") != "PICK_LOCATION" || session == null || !uuid.matches(session) ||
        revision == null || revision < 0 || revision > 9007199254740991.0 || revision % 1.0 != 0.0) return null
      val markers = if (v.isNull("center")) emptyList() else {
        val center = v.optJSONObject("center") ?: return null
        val lng = number(center.opt("longitude")); val lat = number(center.opt("latitude"))
        if (keys(center) != setOf("longitude", "latitude") || lng == null || lng !in -180.0..180.0 || lat == null || lat !in -90.0..90.0) return null
        listOf(Marker("m0", lat, lng))
      }
      return CandidateMapCommand(session, revision.toLong(), markers, if (markers.isEmpty()) null else "m0", true)
    }
    fun parse(raw: String): CandidateMapCommand? { return try {
      if (raw.length > 4096 || raw.toByteArray(Charsets.UTF_8).size > 4096 || !StrictMapJSON.accepts(raw)) null else {
        val tokenizer = JSONTokener(raw)
        val v = tokenizer.nextValue() as? JSONObject ?: return null
        if (tokenizer.nextClean() != 0.toChar()) return null
        if (number(v.opt("schemaVersion")) == 2.0) return parseLocation(v)
        val revision = number(v.opt("revision"))
        val session = v.opt("session") as? String
        val rows = v.optJSONArray("markers")
        if (keys(v) != setOf("version", "type", "session", "revision", "markers", "selected") ||
          number(v.opt("version")) != 1.0 || v.opt("type") != "render" || session == null || !uuid.matches(session) ||
          revision == null || revision < 0 || revision > 9007199254740991.0 || revision % 1.0 != 0.0 || rows == null || rows.length() > 5) null
        else {
          val markers = (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            val lat = number(row.opt("latitude")); val lng = number(row.opt("longitude"))
            require(keys(row) == setOf("id", "latitude", "longitude") && row.opt("id") == "m$index" && lat != null && lat in -90.0..90.0 && lng != null && lng in -180.0..180.0)
            Marker("m$index", lat!!, lng!!)
          }
          val selected = v.opt("selected") as? String
          if (!v.isNull("selected") && (selected == null || markers.none { it.id == selected })) null
          else CandidateMapCommand(session, revision.toLong(), markers, selected)
        }
      }
    } catch (_: Exception) { null }
    }
  }
}

// Android JSONTokener is lenient. Admit exactly JSON syntax before decoding values.
private class StrictMapJSON(private val raw: String) {
  private var offset = 0
  companion object {
    fun accepts(raw: String): Boolean {
      val parser = StrictMapJSON(raw)
      if (!parser.value(0)) return false
      parser.whitespace()
      return parser.offset == raw.length
    }
  }
  private fun whitespace() { while (offset < raw.length && raw[offset] in "\t\n\r ") offset++ }
  private fun take(char: Char): Boolean {
    if (offset < raw.length && raw[offset] == char) { offset++; return true }
    return false
  }
  private fun value(depth: Int): Boolean {
    if (depth >= 8) return false
    whitespace()
    if (offset >= raw.length) return false
    return when (raw[offset]) {
      '"' -> string()
      '{', '[' -> {
        val obj = raw[offset++] == '{'
        val close = if (obj) '}' else ']'
        whitespace()
        if (take(close)) true else {
          val keys = mutableSetOf<String>()
          while (true) {
            whitespace()
            if (obj) {
              val start = offset
              if (!string()) return false
              val key = JSONTokener(raw.substring(start, offset)).nextValue() as? String ?: return false
              if (!keys.add(key)) return false
              whitespace(); if (!take(':')) return false
            }
            if (!value(depth + 1)) return false
            whitespace()
            if (take(close)) return true
            if (!take(',')) return false
          }
          @Suppress("UNREACHABLE_CODE") false
        }
      }
      't' -> literal("true")
      'f' -> literal("false")
      'n' -> literal("null")
      else -> number()
    }
  }
  private fun literal(value: String): Boolean { for (char in value) if (!take(char)) return false; return true }
  private fun string(): Boolean {
    if (!take('"')) return false
    while (offset < raw.length) {
      val char = raw[offset++]
      if (char == '"') return true
      if (char.code < 32) return false
      if (char == '\\') {
        if (offset >= raw.length) return false
        val escape = raw[offset++]
        if (escape == 'u') {
          repeat(4) { if (offset >= raw.length || raw[offset++] !in "0123456789abcdefABCDEF") return false }
        } else if (escape !in "\"\\/bfnrt") return false
      }
    }
    return false
  }
  private fun digits(): Boolean {
    val start = offset
    while (offset < raw.length && raw[offset] in '0'..'9') offset++
    return offset > start
  }
  private fun number(): Boolean {
    take('-')
    if (!take('0') && (offset >= raw.length || raw[offset] !in '1'..'9' || !digits())) return false
    if (take('.') && !digits()) return false
    if (take('e') || take('E')) { if (!take('+')) take('-'); if (!digits()) return false }
    return true
  }
}
