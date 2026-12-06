Pod::Spec.new do |s|
  s.name           = 'PinPopShareIngestion'
  s.version        = '1.0.0'
  s.summary        = 'PinPop share-ingestion credential boundary'
  s.description    = 'Maintains the ingestion-only shared grant and installation fence.'
  s.author         = 'PinPop'
  s.homepage       = 'https://pinpop.example'
  s.platforms      = { :ios => '16.4' }
  s.source         = { :git => '' }
  s.static_framework = true
  s.module_name = 'PinPopShareIngestionBridge'
  s.dependency 'ExpoModulesCore'
  s.source_files = '**/*.{h,m,mm,swift}'
  s.swift_version = '5.9'
end
