Pod::Spec.new do |s|
  s.name = 'PinPopNaverMap'
  s.version = '1.0.0'
  s.summary = 'PinPop bounded candidate map'
  s.description = 'Official Naver map display for ephemeral candidate coordinates.'
  s.author = 'PinPop'
  s.homepage = 'https://pinpop.example'
  s.platforms = { :ios => '16.4' }
  s.source = { :git => '' }
  s.static_framework = true
  s.dependency 'ExpoModulesCore'
  s.dependency 'NMapsMap', '3.24.0'
  s.source_files = '*.swift'
  s.swift_version = '5.9'
end
