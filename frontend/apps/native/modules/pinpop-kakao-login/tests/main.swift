import Foundation
let key = String(repeating: "a", count: 32)
func url(_ text: String) -> URL { URL(string: text)! }
precondition(PinPopKakaoCallback.admits(url("kakao" + key + "://oauth?code=synthetic"), key: key))
for value in ["kakao" + key + "://oauth/", "kakao" + key + "://oauth:80", "kakao" + key + "://user@oauth", "kakao" + key + "://oauth#fragment", "kakao" + key + "://elsewhere", "KAKAO" + key + "://OAUTH"] {
  precondition(PinPopKakaoCallback.owns(url(value), key: key))
  precondition(!PinPopKakaoCallback.admits(url(value), key: key))
}
precondition(!PinPopKakaoCallback.owns(url("pinpop-dev://auth/kakao/callback"), key: key))
precondition(!PinPopKakaoCallback.owns(url("https://dotolink.example/auth/kakao/native"), key: key))
for value in [nil, "", key + "\n", key.uppercased(), String(repeating: "a", count: 31)] as [String?] {
  precondition(PinPopKakaoCallback.validKey(value) == nil)
}
let active = PinPopKakaoLease(id: "first")
precondition(active.forward())
precondition(!active.forward())
active.cancel()
precondition(active.cancelled && active.forwarded)
precondition(!active.forward())
let cancelled = PinPopKakaoLease(id: "second")
cancelled.cancel()
precondition(!cancelled.forward())
print("Kakao callback admission and physical lease checks passed")
