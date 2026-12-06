import Foundation
import ObjectiveC

// Only linked by the isolated verification checkout. Redirects transport, never API/photo bytes.
final class PinPopVerificationTransport: URLProtocol {
  static func install() {
    URLProtocol.registerClass(PinPopVerificationTransport.self)
    for (original, replacement) in [("defaultSessionConfiguration", "pinpopVerificationDefault"), ("ephemeralSessionConfiguration", "pinpopVerificationEphemeral")] {
      guard let first=class_getClassMethod(URLSessionConfiguration.self,NSSelectorFromString(original)),
        let second=class_getClassMethod(URLSessionConfiguration.self,NSSelectorFromString(replacement)) else { preconditionFailure("Verification transport unavailable") }
      method_exchangeImplementations(first,second)
    }
  }
  private var forwardedTask: URLSessionDataTask?
  private var session: URLSession?
  override class func canInit(with request: URLRequest) -> Bool {
    guard let url=request.url else {return false}
    return ["api.example.test","images.pinpop.test","api.pinpop-local.test"].contains(url.host ?? "")
  }
  override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
  override func startLoading() {
    guard let original=request.url,original.scheme == "https",original.port == nil,
      var components=URLComponents(url:original,resolvingAgainstBaseURL:false) else {
      client?.urlProtocol(self,didFailWithError:URLError(.badURL));return
    }
    components.host="localhost";components.port=19127
    var local=request;local.url=components.url
    let config=URLSessionConfiguration.ephemeral;config.protocolClasses=[]
    let session=URLSession(configuration:config);self.session=session
    forwardedTask=session.dataTask(with:local){[weak self] data,response,error in
      guard let self else {return}
      defer {session.finishTasksAndInvalidate()}
      if let error {self.client?.urlProtocol(self,didFailWithError:error);return}
      guard let response=response as? HTTPURLResponse,let data,
        let mapped=HTTPURLResponse(url:original,statusCode:response.statusCode,httpVersion:"HTTP/1.1",headerFields:response.allHeaderFields as? [String:String]) else {
        self.client?.urlProtocol(self,didFailWithError:URLError(.badServerResponse));return
      }
      self.client?.urlProtocol(self,didReceive:mapped,cacheStoragePolicy:.notAllowed)
      self.client?.urlProtocol(self,didLoad:data)
      self.client?.urlProtocolDidFinishLoading(self)
    };forwardedTask?.resume()
  }
  override func stopLoading(){forwardedTask?.cancel();session?.invalidateAndCancel()}
}

// URLSession clients (including React Native and Expo Image) create their own configurations.
// Install only in the verification app, before these clients are initialized.
extension URLSessionConfiguration {
  @objc dynamic class func pinpopVerificationDefault() -> URLSessionConfiguration {
    let config=pinpopVerificationDefault()
    config.protocolClasses=[PinPopVerificationTransport.self]+(config.protocolClasses ?? [])
    return config
  }
  @objc dynamic class func pinpopVerificationEphemeral() -> URLSessionConfiguration {
    let config=pinpopVerificationEphemeral()
    config.protocolClasses=[PinPopVerificationTransport.self]+(config.protocolClasses ?? [])
    return config
  }
}
