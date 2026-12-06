package expo.modules.pinpopnavermap

import org.junit.Test
import org.junit.Assert.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class CandidateMapCommandTest {
  @Test fun boundariesAndFences() {
    val fixtures = JSONArray(File(System.getProperty("pinpop.map.fixtures")).readText())
    for (index in 0 until fixtures.length()) {
      val fixture = fixtures.getJSONObject(index)
      assertEquals(fixture.getString("name"), fixture.getBoolean("valid"), CandidateMapCommand.parse(fixture.getString("raw")) != null)
    }
    val raw = fixtures.getJSONObject(1).getString("raw")
    val first = CandidateMapCommand.parse(raw)!!
    assertTrue(first.accepts(first))
    assertFalse(first.accepts(CandidateMapCommand.parse(raw.replace("\"revision\":2", "\"revision\":1"))!!))
    assertFalse(first.accepts(CandidateMapCommand.parse(raw.replace("000000000210", "000000000211"))!!))
    assertNull(first.event("select", "m8"))
    assertNull(first.event("save"))
    assertEquals(0, JSONObject(first.event("ready")!!).getInt("revision"))
    val picker = CandidateMapCommand.parse("""{"schemaVersion":2,"sessionId":"00000000-0000-4000-8000-000000000210","revision":2,"mode":"PICK_LOCATION","center":null}""")!!
    assertFalse(first.accepts(picker))
    assertFalse(picker.accepts(first))
    assertNull(first.locationEvent(127.0, 37.0))
    assertNull(picker.event("select", "m0"))
    assertNull(picker.locationEvent(Double.POSITIVE_INFINITY, 37.0))
    assertNull(picker.locationEvent(127.0, 91.0))
    val point = JSONObject(picker.locationEvent(127.2, 37.1)!!)
    assertEquals(setOf("schemaVersion", "sessionId", "revision", "type", "longitude", "latitude"), point.keys().asSequence().toSet())
    assertEquals("LOCATION_SELECTED", point.getString("type"))
    assertEquals(2, point.getInt("schemaVersion"))
    assertEquals(2, point.getInt("revision"))
    assertEquals(127.2, point.getDouble("longitude"), 0.0)
  }
}
