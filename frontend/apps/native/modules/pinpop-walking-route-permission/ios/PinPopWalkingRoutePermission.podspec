Pod::Spec.new do |s|
  s.name = 'PinPopWalkingRoutePermission'
  s.version = '1.0.0'
  s.summary = 'PinPop foreground authorization reader'
  s.description = 'Reads current foreground authorization without requesting permission or location.'
  s.author = 'PinPop'
  s.homepage = 'https://pinpop.example'
  s.platforms = { :ios => '16.4' }
  s.source = { :git => '' }
  s.static_framework = true
  s.dependency 'ExpoModulesCore'
  s.frameworks = 'CoreLocation'
  s.source_files = '**/*.{h,m,mm,swift}'
  s.swift_version = '5.9'
end
