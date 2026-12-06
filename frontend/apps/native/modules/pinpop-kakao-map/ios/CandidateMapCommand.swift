import Foundation
import CoreFoundation

struct CandidateMapCommand {
  struct Marker { let id: String; let latitude: Double; let longitude: Double }
  let session: String
  let revision: Int64
  let markers: [Marker]
  let selected: String?
  var picking = false

  static func parse(_ raw: String) -> CandidateMapCommand? {
    guard raw.utf8.count <= 4096, StrictMapJSON.accepts(raw), let data = raw.data(using: .utf8),
      let value = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { return nil }
    if number(value["schemaVersion"]) == 2 { return parseLocation(value) }
    guard Set(value.keys) == Set(["version", "type", "session", "revision", "markers", "selected"]),
      number(value["version"]) == 1, value["type"] as? String == "render",
      let session = value["session"] as? String,
      session.range(of: "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$", options: .regularExpression) != nil,
      let revision = number(value["revision"]), revision >= 0, revision <= 9007199254740991,
      revision.rounded(.towardZero) == revision,
      let rows = value["markers"] as? [[String: Any]], rows.count <= 5
    else { return nil }
    var markers: [Marker] = []
    for (index, row) in rows.enumerated() {
      guard Set(row.keys) == Set(["id", "latitude", "longitude"]), row["id"] as? String == "m\(index)",
        let latitude = number(row["latitude"]), abs(latitude) <= 90,
        let longitude = number(row["longitude"]), abs(longitude) <= 180 else { return nil }
      markers.append(Marker(id: "m\(index)", latitude: latitude, longitude: longitude))
    }
    let selected = value["selected"] as? String
    guard value["selected"] is NSNull || (selected != nil && markers.contains(where: { $0.id == selected })) else { return nil }
    return CandidateMapCommand(session: session, revision: Int64(revision), markers: markers, selected: selected)
  }
  private static func parseLocation(_ value: [String: Any]) -> CandidateMapCommand? {
    guard Set(value.keys) == Set(["schemaVersion", "sessionId", "revision", "mode", "center"]),
      value["mode"] as? String == "PICK_LOCATION", let session = value["sessionId"] as? String,
      session.range(of: "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$", options: .regularExpression) != nil,
      let revision = number(value["revision"]), revision >= 0, revision <= 9007199254740991,
      revision.rounded(.towardZero) == revision else { return nil }
    var markers: [Marker] = []
    if !(value["center"] is NSNull) {
      guard let center = value["center"] as? [String: Any], Set(center.keys) == Set(["longitude", "latitude"]),
        let lng = number(center["longitude"]), abs(lng) <= 180,
        let lat = number(center["latitude"]), abs(lat) <= 90 else { return nil }
      markers = [Marker(id: "m0", latitude: lat, longitude: lng)]
    }
    var command = CandidateMapCommand(session: session, revision: Int64(revision), markers: markers, selected: markers.isEmpty ? nil : "m0")
    command.picking = true
    return command
  }
  func locationEvent(longitude: Double, latitude: Double) -> String? {
    guard picking, longitude.isFinite, latitude.isFinite, abs(longitude) <= 180, abs(latitude) <= 90,
      let data = try? JSONSerialization.data(withJSONObject: ["schemaVersion": 2, "sessionId": session,
        "revision": revision, "type": "LOCATION_SELECTED", "longitude": longitude, "latitude": latitude]) else { return nil }
    return String(data: data, encoding: .utf8)
  }
  private static func number(_ value: Any?) -> Double? {
    guard let n = value as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID(), n.doubleValue.isFinite else { return nil }
    return n.doubleValue
  }
  func accepts(_ next: CandidateMapCommand) -> Bool { next.session == session && next.picking == picking && next.revision >= revision }
  func event(_ type: String, marker: String? = nil) -> String? {
    guard ["ready", "failed", "select"].contains(type),
      type != "select" || (!picking && markers.contains(where: { $0.id == marker })) else { return nil }
    var value: [String: Any] = ["version": 1, "type": type, "session": session, "revision": type == "ready" ? 0 : revision]
    if let marker = marker { value["markerId"] = marker }
    guard let data = try? JSONSerialization.data(withJSONObject: value) else { return nil }
    return String(data: data, encoding: .utf8)
  }
}

// Foundation permits trailing commas. Keep the same JSON grammar as JSON.parse.
private struct StrictMapJSON {
  private let bytes: [UInt8]
  private var offset = 0
  private init(_ raw: String) { bytes = Array(raw.utf8) }
  static func accepts(_ raw: String) -> Bool {
    var parser = StrictMapJSON(raw)
    guard parser.value(0) else { return false }
    parser.whitespace()
    return parser.offset == parser.bytes.count
  }
  private mutating func whitespace() { while offset < bytes.count && [9,10,13,32].contains(bytes[offset]) { offset += 1 } }
  private mutating func take(_ byte: UInt8) -> Bool {
    if offset < bytes.count && bytes[offset] == byte { offset += 1; return true }
    return false
  }
  private mutating func value(_ depth: Int) -> Bool {
    guard depth < 8 else { return false }
    whitespace()
    guard offset < bytes.count else { return false }
    switch bytes[offset] {
    case 34: return string()
    case 123, 91:
      let object = bytes[offset] == 123
      let close: UInt8 = object ? 125 : 93
      offset += 1; whitespace()
      if take(close) { return true }
      var keys = Set<String>()
      while true {
        whitespace()
        if object {
          let start = offset
          guard string(), let key = try? JSONSerialization.jsonObject(with: Data(bytes[start..<offset]), options: .fragmentsAllowed) as? String,
            keys.insert(key).inserted else { return false }
          whitespace(); guard take(58) else { return false }
        }
        guard value(depth + 1) else { return false }
        whitespace()
        if take(close) { return true }
        guard take(44) else { return false }
      }
    case 116: return literal("true")
    case 102: return literal("false")
    case 110: return literal("null")
    default: return number()
    }
  }
  private mutating func literal(_ value: String) -> Bool {
    for byte in value.utf8 { if !take(byte) { return false } }
    return true
  }
  private mutating func string() -> Bool {
    guard take(34) else { return false }
    while offset < bytes.count {
      let byte = bytes[offset]; offset += 1
      if byte == 34 { return true }
      if byte < 32 { return false }
      if byte == 92 {
        guard offset < bytes.count else { return false }
        let escape = bytes[offset]; offset += 1
        if escape == 117 {
          for _ in 0..<4 {
            guard offset < bytes.count, (48...57).contains(bytes[offset]) || (65...70).contains(bytes[offset]) || (97...102).contains(bytes[offset]) else { return false }
            offset += 1
          }
        } else if ![34,92,47,98,102,110,114,116].contains(escape) { return false }
      }
    }
    return false
  }
  private mutating func digits() -> Bool {
    let start = offset
    while offset < bytes.count && (48...57).contains(bytes[offset]) { offset += 1 }
    return offset > start
  }
  private mutating func number() -> Bool {
    _ = take(45)
    if !take(48) { guard offset < bytes.count, (49...57).contains(bytes[offset]), digits() else { return false } }
    if take(46) && !digits() { return false }
    if take(101) || take(69) { if !take(43) { _ = take(45) }; if !digits() { return false } }
    return true
  }
}
