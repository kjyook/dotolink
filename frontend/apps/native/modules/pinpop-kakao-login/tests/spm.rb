require 'xcodeproj'
require 'tmpdir'
require_relative '../ios/kakao-sdk-spm'

def assert(value, message)
  raise message unless value
end

def rejects
  begin
    yield
  rescue RuntimeError
    return
  end
  raise 'Expected a closed failure'
end

Dir.mktmpdir('pinpop-kakao-spm-') do |directory|
  pods = Xcodeproj::Project.new(File.join(directory, 'Pods.xcodeproj'))
  pod = pods.new_target(:static_library, 'PinPopKakaoLogin', :ios, '16.4')
  user = Xcodeproj::Project.new(File.join(directory, 'App.xcodeproj'))
  app = user.new_target(:application, 'app', :ios, '16.4')
  share = user.new_target(:app_extension, 'ShareExtension', :ios, '16.4')
  existing = user.new(Xcodeproj::Project::Object::XCRemoteSwiftPackageReference)
  existing.repositoryURL = 'https://github.com/maplibre/maplibre-gl-native-distribution'
  existing.requirement = { 'kind' => 'exactVersion', 'version' => '6.26.0-pinpop.1' }
  user.root_object.package_references << existing
  original_map = existing.to_hash.dup
  app.build_configurations.each { |c| c.build_settings['OTHER_LDFLAGS'] = ['$(inherited)', '-ObjC'] }
  aggregate = Struct.new(:pod_targets, :user_project, :user_targets).new([Struct.new(:name).new('PinPopKakaoLogin')], user, [app, share])
  installer = Struct.new(:pods_project, :aggregate_targets).new(pods, [aggregate])
  PinPopKakaoSPM.post_install(installer)
  first_pods = pods.to_hash
  first_app = user.to_hash
  PinPopKakaoSPM.post_install(installer)
  assert(pods.to_hash == first_pods && user.to_hash == first_app, 'Second integration changed the project')
  assert(existing.to_hash == original_map, 'MapLibre modified')
  assert(share.package_product_dependencies.empty?, 'Share target modified')
  [app, pod].each do |target|
    products = target.package_product_dependencies + target.dependencies.filter_map(&:product_ref)
    assert(products.length == 1, 'Product absent or duplicated')
    product = products.first
    assert(product.product_name == 'KakaoSDKUser', 'Unexpected product')
    assert(product.package.requirement == PinPopKakaoSPM::REQUIREMENT, 'Version changed')
    expected_links = target == app ? 1 : 0
    assert(target.frameworks_build_phase.files.count { |f| f.product_ref == product } == expected_links,
      'SDK must link exactly once through the application, not the static module archive')
  end
  assert(pod.package_product_dependencies.empty?, 'Static archive must have only a build dependency')
  assert(app.build_configurations.all? { |c| c.build_settings['OTHER_LDFLAGS'] == ['$(inherited)', '-ObjC'] }, 'Global linker flags changed')
  package = app.package_product_dependencies.first.package
  package.requirement = { 'kind' => 'exactVersion', 'version' => '2.29.0' }
  rejects { PinPopKakaoSPM.post_install(installer) }
  package.requirement = PinPopKakaoSPM::REQUIREMENT.dup
  extra = user.new_target(:application, 'other', :ios, '16.4')
  aggregate.user_targets << extra
  rejects { PinPopKakaoSPM.post_install(installer) }
  aggregate.user_targets.delete(extra)
  original_name = pod.name
  pod.name = 'missing'
  rejects { PinPopKakaoSPM.post_install(installer) }
  pod.name = original_name
  pods.new_target(:static_library, 'PinPopKakaoLogin', :ios, '16.4')
  rejects { PinPopKakaoSPM.post_install(installer) }
end
puts 'Kakao SPM target, link, idempotence, coexistence and conflict checks passed'
