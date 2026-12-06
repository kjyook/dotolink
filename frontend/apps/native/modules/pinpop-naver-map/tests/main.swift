import Foundation
let data = try Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))
let fixtures = try JSONSerialization.jsonObject(with: data) as! [[String: Any]]
for fixture in fixtures {
  let actual = CandidateMapCommand.parse(fixture["raw"] as! String)
  precondition((actual != nil) == (fixture["valid"] as! Bool), "Failed: \(fixture["name"]!)")
}
let first = CandidateMapCommand.parse(fixtures[1]["raw"] as! String)!
precondition(first.accepts(first))
let raw = fixtures[1]["raw"] as! String
precondition(!first.accepts(CandidateMapCommand.parse(raw.replacingOccurrences(of: "\"revision\":2", with: "\"revision\":1"))!))
precondition(!first.accepts(CandidateMapCommand.parse(raw.replacingOccurrences(of: "000000000210", with: "000000000211"))!))
precondition(first.event("select", marker: "m8") == nil)
precondition(first.event("save") == nil)
let ready = try JSONSerialization.jsonObject(with: first.event("ready")!.data(using: .utf8)!) as! [String: Any]
precondition(ready["revision"] as? Int == 0)
let pickerRaw = "{\"schemaVersion\":2,\"sessionId\":\"00000000-0000-4000-8000-000000000210\",\"revision\":2,\"mode\":\"PICK_LOCATION\",\"center\":null}"
let picker = CandidateMapCommand.parse(pickerRaw)!
precondition(!first.accepts(picker) && !picker.accepts(first))
precondition(first.locationEvent(longitude: 127, latitude: 37) == nil)
precondition(picker.event("select", marker: "m0") == nil)
precondition(picker.locationEvent(longitude: .infinity, latitude: 37) == nil)
precondition(picker.locationEvent(longitude: 127, latitude: 91) == nil)
let point = try JSONSerialization.jsonObject(with: picker.locationEvent(longitude: 127.2, latitude: 37.1)!.data(using: .utf8)!) as! [String: Any]
precondition(Set(point.keys) == Set(["schemaVersion", "sessionId", "revision", "type", "longitude", "latitude"]))
precondition(point["type"] as? String == "LOCATION_SELECTED" && point["schemaVersion"] as? Int == 2)
precondition(point["revision"] as? Int == 2 && point["longitude"] as? Double == 127.2)
print("Swift command parser: \(fixtures.count) fixtures + session/revision/event fences passed")
