Pod::Spec.new do |s|
  s.name = 'PinPopKakaoMap'
  s.version = '1.0.0'
  s.summary = 'PinPop candidate map display'
  s.description = 'Official Kakao SDK view for bounded candidate coordinates.'
  s.author = 'PinPop'
  s.homepage = 'https://pinpop.example'
  s.platforms = { :ios => '16.4' }
  s.source = { :git => '' }
  s.static_framework = true
  s.dependency 'ExpoModulesCore'
  s.dependency 'KakaoMapsSDK', '2.12.19'
  s.source_files = '*.swift'
  s.swift_version = '5.9'
end
