require 'securerandom'

module PinPopKakaoSPM
  URL = 'https://github.com/kakao/kakao-ios-sdk'.freeze
  REQUIREMENT = { 'kind' => 'exactVersion', 'version' => '2.30.0' }.freeze
  PRODUCT = 'KakaoSDKUser'.freeze
  POD = 'PinPopKakaoLogin'.freeze

  def self.object(project, klass)
    loop do
      uuid = SecureRandom.hex(12).upcase
      next if project.objects_by_uuid.key?(uuid)
      value = klass.new(project, uuid)
      project.objects_by_uuid[uuid] = value
      return value
    end
  end

  def self.validate(project, target)
    packages = project.root_object.package_references.select do |p|
      p.respond_to?(:repositoryURL) && p.repositoryURL.to_s.sub(/\.git\z/, '').downcase == URL
    end
    raise 'Conflicting Kakao SDK package references' if packages.length > 1
    if packages.any? { |p| p.repositoryURL != URL || p.requirement != REQUIREMENT }
      raise 'Conflicting Kakao SDK version or repository'
    end
    products = (target.package_product_dependencies + target.dependencies.filter_map(&:product_ref)).uniq
      .select { |p| p.product_name.to_s.start_with?('KakaoSDK') }
    if products.length > 1 || products.any? { |p| p.product_name != PRODUCT || !packages.include?(p.package) }
      raise 'Conflicting Kakao SDK target products'
    end
    products.each do |product|
      if target.frameworks_build_phase.files.count { |file| file.product_ref == product } > 1
        raise 'Duplicate Kakao SDK framework link'
      end
    end
  end

  def self.attach(project, target, link:)
    pkg = project.root_object.package_references.find { |p| p.respond_to?(:repositoryURL) && p.repositoryURL == URL }
    unless pkg
      pkg = object(project, Xcodeproj::Project::Object::XCRemoteSwiftPackageReference)
      pkg.repositoryURL = URL
      pkg.requirement = REQUIREMENT.dup
      project.root_object.package_references << pkg
    end
    product = (target.package_product_dependencies + target.dependencies.filter_map(&:product_ref))
      .find { |p| p.product_name == PRODUCT && p.package == pkg }
    unless product
      product = object(project, Xcodeproj::Project::Object::XCSwiftPackageProductDependency)
      product.product_name = PRODUCT
      product.package = pkg
    end
    # The module pod is a static archive. Embedding SwiftPM objects there and
    # also linking the application would define every SDK symbol twice.
    # A product in package_product_dependencies also contributes to LinkFileList,
    # even without a frameworks build file. Use a build-only target dependency
    # for the module; only the app owns the package product's link.
    if link
      target.package_product_dependencies << product unless target.package_product_dependencies.include?(product)
    else
      unless target.dependencies.any? { |dependency| dependency.product_ref == product }
        dependency = object(project, Xcodeproj::Project::Object::PBXTargetDependency)
        dependency.product_ref = product
        target.dependencies << dependency
      end
      target.package_product_dependencies.delete(product)
      target.frameworks_build_phase.files.select { |file| file.product_ref == product }.each(&:remove_from_project)
    end
    if link && !target.frameworks_build_phase.files.any? { |file| file.product_ref == product }
      file = object(project, Xcodeproj::Project::Object::PBXBuildFile)
      file.product_ref = product
      target.frameworks_build_phase.files << file
    end
    target.build_configurations.each do |configuration|
      # SwiftPM's compiled modules live beside the package products, outside Pods.
      paths = configuration.build_settings['SWIFT_INCLUDE_PATHS']
      paths = paths.nil? ? ['$(inherited)'] : Array(paths)
      configuration.build_settings['SWIFT_INCLUDE_PATHS'] = (paths + ['$(BUILD_DIR)/$(CONFIGURATION)$(EFFECTIVE_PLATFORM_NAME)']).uniq
    end
  end

  def self.post_install(installer)
    pods = installer.pods_project.targets.select { |target| target.name == POD }
    raise 'Expected exactly one PinPop Kakao module pod target' unless pods.length == 1
    consumers = installer.aggregate_targets.select { |aggregate| aggregate.pod_targets.any? { |pod| pod.name == POD } }
    applications = consumers.flat_map do |aggregate|
      aggregate.user_targets.select { |target| target.product_type == 'com.apple.product-type.application' }
        .map { |target| [aggregate.user_project, target] }
    end.uniq { |project, target| [project.path.to_s, target.uuid] }
    raise 'Expected exactly one application consuming PinPop Kakao module' unless applications.length == 1
    bindings = [[installer.pods_project, pods.first]] + applications
    bindings.each { |project, target| validate(project, target) }
    attach(installer.pods_project, pods.first, link: false)
    applications.each { |project, target| attach(project, target, link: true) }
    # CocoaPods owns saving Pods; user projects must be persisted explicitly.
    applications.map(&:first).uniq.each(&:save)
  end
end
