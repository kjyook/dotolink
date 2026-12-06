Pod::Spec.new do |s|
  s.name = 'PinPopKakaoLogin'
  s.version = '1.0.0'
  s.summary = 'PinPop transient KakaoTalk authentication bridge'
  s.description = 'Bound app authentication with no SDK credential retention.'
  s.author = 'PinPop'
  s.homepage = 'https://pinpop.example'
  s.platforms = { :ios => '16.4' }
  s.source = { :git => '' }
  s.static_framework = true
  s.dependency 'ExpoModulesCore'
  s.source_files = '**/*.{h,m,mm,swift}'
  s.swift_version = '5.9'
end
