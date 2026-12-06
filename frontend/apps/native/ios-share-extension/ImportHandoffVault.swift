import Foundation

struct ImportHandoffVault {
  let appGroup: String

  func publish(_ url: String) throws {
    try PinPopImportHandoffStore(appGroup: appGroup).publish(url: url)
  }
}
