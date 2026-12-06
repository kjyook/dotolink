package com.pinpop.extraction.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;

import java.util.List;

import org.springframework.beans.factory.BeanFactoryInitializer;
import org.springframework.beans.factory.BeanRegistrar;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.ComponentScans;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar;
import org.springframework.context.annotation.ImportResource;
import org.springframework.context.annotation.ImportSelector;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Controller;
import org.springframework.stereotype.Repository;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.ControllerAdvice;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaConstructor;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import com.tngtech.archunit.library.dependencies.SlicesRuleDefinition;

final class ExtractionArchitectureRules {

	private enum Layer {
		API,
		PORT_IN,
		PORT_OUT,
		SERVICE,
		INFRASTRUCTURE,
		BOOTSTRAP,
		UNKNOWN
	}

	private ExtractionArchitectureRules() {
	}

	static List<ArchRule> all(String rootPackage) {
		return List.of(
				packageLayout(rootPackage),
				applicationRootIsEmpty(rootPackage),
				dependencyEdges(rootPackage),
				applicationIsFrameworkIndependent(rootPackage),
				frameworkRegistrationIsOwnedByApiOrBootstrap(rootPackage),
				infrastructureDoesNotSelfRegister(rootPackage),
				publicPortInSignaturesAreClosed(rootPackage),
				layerSlicesAreFreeOfCycles(rootPackage));
	}

	static ArchRule packageLayout(String rootPackage) {
		return classes()
				.that().resideInAPackage(rootPackage + "..")
				.should(new ArchCondition<>("reside in an approved extraction package") {
					@Override
					public void check(JavaClass item, ConditionEvents events) {
						if (!isPackageInfo(item) && layerOf(item.getPackageName(), rootPackage) == Layer.UNKNOWN) {
							events.add(SimpleConditionEvent.violated(
									item,
									item.getName() + " is outside api, application ports/service, infrastructure or bootstrap"));
						}
					}
				})
				.because("the Approved extraction layout has no legacy, root-application or generic layer");
	}

	static ArchRule applicationRootIsEmpty(String rootPackage) {
		return classes()
				.that().resideInAPackage(rootPackage + "..")
				.should(new ArchCondition<>("not declare production types in the application root") {
					@Override
					public void check(JavaClass item, ConditionEvents events) {
						if (!isPackageInfo(item)
								&& item.getPackageName().equals(rootPackage + ".application")) {
							events.add(SimpleConditionEvent.violated(
									item,
									item.getName() + " is an application-root production type"));
						}
					}
				})
				.because("application production types belong to port.in, port.out or service");
	}

	static ArchRule dependencyEdges(String rootPackage) {
		return classes()
				.that().resideInAPackage(rootPackage + "..")
				.should(new ArchCondition<>("follow the approved extraction dependency graph") {
					@Override
					public void check(JavaClass item, ConditionEvents events) {
						Layer source = layerOf(item.getPackageName(), rootPackage);
						for (Dependency dependency : item.getDirectDependenciesFromSelf()) {
							JavaClass targetClass = dependency.getTargetClass();
							String targetPackage = targetClass.getPackageName();
							if (targetClass.equals(item)) {
								continue;
							}
							if (!isInside(targetPackage, rootPackage)) {
								if (isPinpopPackage(targetPackage)
										&& !allowedCrossFeature(source, targetClass)) {
									events.add(SimpleConditionEvent.violated(
											item,
											dependency.getDescription() + " is a prohibited cross-feature dependency"));
								}
								continue;
							}
							Layer target = layerOf(targetClass.getPackageName(), rootPackage);
							if (!allowed(source, target)) {
								events.add(SimpleConditionEvent.violated(
										item,
										dependency.getDescription() + " violates " + source + " -> " + target));
							}
						}
					}
				})
				.because("api calls port.in, services use ports, infrastructure implements port.out and bootstrap composes them");
	}

	static ArchRule applicationIsFrameworkIndependent(String rootPackage) {
		return classes()
				.that().resideInAPackage(rootPackage + ".application..")
				.should(new ArchCondition<>("depend only on the JDK and extraction application types") {
					@Override
					public void check(JavaClass item, ConditionEvents events) {
						Layer source = layerOf(item.getPackageName(), rootPackage);
						for (Dependency dependency : item.getDirectDependenciesFromSelf()) {
							JavaClass targetClass = dependency.getTargetClass();
							String targetPackage = targetClass.getPackageName();
							if (!targetClass.equals(item)
									&& !isJdk(targetClass)
									&& !isInside(targetPackage, rootPackage + ".application")
									&& !allowedCrossFeature(source, targetClass)) {
								events.add(SimpleConditionEvent.violated(
										item,
										dependency.getDescription() + " introduces a framework/provider/transport dependency"));
							}
						}
					}
				})
				.because("application ports and services are framework, HTTP, provider and configuration independent");
	}

	static ArchRule frameworkRegistrationIsOwnedByApiOrBootstrap(String rootPackage) {
		return classes()
				.that().resideInAPackage(rootPackage + "..")
				.should(new ArchCondition<>("register framework objects only from api or bootstrap") {
					@Override
					public void check(JavaClass item, ConditionEvents events) {
						Layer layer = layerOf(item.getPackageName(), rootPackage);
						if (isComponentRegistration(item)
								&& layer != Layer.BOOTSTRAP
								&& (layer != Layer.API || !isApiInboundRegistration(item))) {
							events.add(SimpleConditionEvent.violated(
									item,
									item.getName() + " self-registers outside approved api inbound/bootstrap ownership"));
						}
						if (isImportRegistration(item) && layer != Layer.BOOTSTRAP) {
							events.add(SimpleConditionEvent.violated(
									item,
									item.getName() + " imports or scans framework configuration outside bootstrap"));
						}
						if (isFrameworkRegistrationSpi(item) && layer != Layer.BOOTSTRAP) {
							events.add(SimpleConditionEvent.violated(
									item,
									item.getName() + " uses a framework registration SPI outside bootstrap"));
						}
						for (JavaMethod method : item.getMethods()) {
							if (method.getOwner().equals(item)
									&& isBeanRegistration(method)
									&& layer != Layer.BOOTSTRAP) {
								events.add(SimpleConditionEvent.violated(
										method,
										method.getFullName() + " declares @Bean outside bootstrap"));
							}
						}
					}
				})
				.because("transport stereotypes belong to api and all other production composition belongs to bootstrap");
	}

	static ArchRule infrastructureDoesNotSelfRegister(String rootPackage) {
		return classes()
				.that().resideInAPackage(rootPackage + ".infrastructure..")
				.should(new ArchCondition<>("remain plain, non-registering adapters") {
					@Override
					public void check(JavaClass item, ConditionEvents events) {
						if (isComponentRegistration(item)
								|| isImportRegistration(item)
								|| isFrameworkRegistrationSpi(item)) {
							events.add(SimpleConditionEvent.violated(
									item,
									item.getName() + " is a self-registering infrastructure adapter"));
						}
						for (JavaMethod method : item.getMethods()) {
							if (method.getOwner().equals(item) && isBeanRegistration(method)) {
								events.add(SimpleConditionEvent.violated(
										method,
										method.getFullName() + " registers an infrastructure bean"));
							}
						}
					}
				})
				.because("bootstrap selects exactly one concrete adapter for each outbound port");
	}

	static ArchRule publicPortInSignaturesAreClosed(String rootPackage) {
		String portInPackage = rootPackage + ".application.port.in";
		return classes()
				.that().resideInAPackage(portInPackage + "..")
				.should(new ArchCondition<>("expose only JDK and own port.in types in public signatures") {
					@Override
					public void check(JavaClass item, ConditionEvents events) {
						for (JavaMethod method : item.getMethods()) {
							if (method.getOwner().equals(item)
									&& method.getModifiers().contains(JavaModifier.PUBLIC)) {
								for (JavaClass involvedType : method.getAllInvolvedRawTypes()) {
									checkSignatureType(item, method, involvedType, portInPackage, events);
								}
							}
						}
						for (JavaConstructor constructor : item.getConstructors()) {
							if (constructor.getModifiers().contains(JavaModifier.PUBLIC)) {
								for (JavaClass involvedType : constructor.getAllInvolvedRawTypes()) {
									checkSignatureType(item, constructor, involvedType, portInPackage, events);
								}
							}
						}
						for (JavaField field : item.getFields()) {
							if (field.getOwner().equals(item)
									&& field.getModifiers().contains(JavaModifier.PUBLIC)) {
								for (JavaClass involvedType : field.getAllInvolvedRawTypes()) {
									checkSignatureType(item, field, involvedType, portInPackage, events);
								}
							}
						}
					}
				})
				.because("application.port.in is the only cross-feature synchronous public boundary");
	}

	static ArchRule layerSlicesAreFreeOfCycles(String rootPackage) {
		return SlicesRuleDefinition.slices()
				.matching(rootPackage + ".(**)")
				.should().beFreeOfCycles()
				.because("every extraction subpackage dependency graph must stay acyclic");
	}

	private static void checkSignatureType(
			JavaClass owner,
			Object member,
			JavaClass type,
			String portInPackage,
			ConditionEvents events) {
		if (!isJdk(type)
				&& !isInside(type.getPackageName(), portInPackage)
				&& !isProviderConcurrencyInputPort(type)) {
			events.add(SimpleConditionEvent.violated(
					owner,
					member + " exposes disallowed public signature type " + type.getName()));
		}
	}

	private static boolean isProviderConcurrencyInputPort(JavaClass type) {
		return isInside(type.getPackageName(),
				"com.pinpop.providerconcurrency.application.port.in");
	}

	private static boolean isComponentRegistration(JavaClass item) {
		return item.isAnnotatedWith(Component.class) || item.isMetaAnnotatedWith(Component.class);
	}

	private static boolean isApiInboundRegistration(JavaClass item) {
		return !hasProhibitedApiStereotype(item)
				&& (item.isAnnotatedWith(Component.class)
						|| item.isAnnotatedWith(Controller.class)
						|| item.isMetaAnnotatedWith(Controller.class)
						|| item.isAnnotatedWith(ControllerAdvice.class)
						|| item.isMetaAnnotatedWith(ControllerAdvice.class));
	}

	private static boolean hasProhibitedApiStereotype(JavaClass item) {
		return item.isAnnotatedWith(Configuration.class)
				|| item.isMetaAnnotatedWith(Configuration.class)
				|| item.isAnnotatedWith(Service.class)
				|| item.isMetaAnnotatedWith(Service.class)
				|| item.isAnnotatedWith(Repository.class)
				|| item.isMetaAnnotatedWith(Repository.class);
	}

	private static boolean isImportRegistration(JavaClass item) {
		return item.isAnnotatedWith(Import.class)
				|| item.isMetaAnnotatedWith(Import.class)
				|| item.isAnnotatedWith(ComponentScan.class)
				|| item.isMetaAnnotatedWith(ComponentScan.class)
				|| item.isAnnotatedWith(ComponentScans.class)
				|| item.isMetaAnnotatedWith(ComponentScans.class)
				|| item.isAnnotatedWith(ImportResource.class)
				|| item.isMetaAnnotatedWith(ImportResource.class);
	}

	private static boolean isFrameworkRegistrationSpi(JavaClass item) {
		return item.isAssignableTo(BeanFactoryInitializer.class)
				|| item.isAssignableTo(BeanRegistrar.class)
				|| item.isAssignableTo(ImportBeanDefinitionRegistrar.class)
				|| item.isAssignableTo(ImportSelector.class)
				|| item.isAssignableTo(BeanDefinitionRegistryPostProcessor.class)
				|| item.isAssignableTo(BeanFactoryPostProcessor.class)
				|| item.isAssignableTo(ApplicationContextInitializer.class);
	}

	private static boolean isBeanRegistration(JavaMethod method) {
		return method.isAnnotatedWith(Bean.class) || method.isMetaAnnotatedWith(Bean.class);
	}

	private static boolean allowed(Layer source, Layer target) {
		return switch (source) {
			case API -> target == Layer.API || target == Layer.PORT_IN;
			case PORT_IN -> target == Layer.PORT_IN;
			case PORT_OUT -> target == Layer.PORT_OUT;
			case SERVICE -> target == Layer.SERVICE || target == Layer.PORT_IN || target == Layer.PORT_OUT;
			case INFRASTRUCTURE -> target == Layer.INFRASTRUCTURE || target == Layer.PORT_OUT;
			case BOOTSTRAP -> target != Layer.UNKNOWN;
			case UNKNOWN -> false;
		};
	}

	private static boolean allowedCrossFeature(Layer source, JavaClass targetClass) {
		String targetPackage = targetClass.getPackageName();
		boolean authenticatedPrincipalBoundary = source == Layer.API
				&& targetPackage.equals("com.pinpop.auth.application.port.in.session");
		boolean paidAdmissionBoundary = source == Layer.API
				&& targetPackage.equals(
						"com.pinpop.paidadmission.application.port.in");
		boolean providerConcurrencyPort = targetPackage.equals(
				"com.pinpop.providerconcurrency.application.port.in")
				|| targetPackage.startsWith(
						"com.pinpop.providerconcurrency.application.port.in.");
		boolean applicationPort = (source == Layer.SERVICE || source == Layer.BOOTSTRAP)
				&& targetPackage.matches(
						"com\\.pinpop\\.[A-Za-z0-9_]+\\.application\\.port\\.in(?:\\..*)?");
		boolean runtimeRole = source == Layer.BOOTSTRAP
				&& (targetClass.getName().equals("com.pinpop.runtime.bootstrap.ApiRuntime")
						|| targetClass.getName().equals(
								"com.pinpop.runtime.bootstrap.WorkerRuntime")
						|| targetClass.getName().equals(
								"com.pinpop.runtime.bootstrap.ProviderPipelineRuntimeCondition"));
		return authenticatedPrincipalBoundary || paidAdmissionBoundary
				|| providerConcurrencyPort || applicationPort || runtimeRole;
	}

	private static Layer layerOf(String packageName, String rootPackage) {
		if (inPackage(packageName, rootPackage + ".api")) {
			return Layer.API;
		}
		if (inPackage(packageName, rootPackage + ".application.port.in")) {
			return Layer.PORT_IN;
		}
		if (inPackage(packageName, rootPackage + ".application.port.out")) {
			return Layer.PORT_OUT;
		}
		if (inPackage(packageName, rootPackage + ".application.service")) {
			return Layer.SERVICE;
		}
		if (inPackage(packageName, rootPackage + ".infrastructure")) {
			return Layer.INFRASTRUCTURE;
		}
		if (inPackage(packageName, rootPackage + ".bootstrap")) {
			return Layer.BOOTSTRAP;
		}
		return Layer.UNKNOWN;
	}

	private static boolean inPackage(String actual, String expected) {
		return actual.equals(expected) || actual.startsWith(expected + ".");
	}

	private static boolean isInside(String actual, String rootPackage) {
		return inPackage(actual, rootPackage);
	}

	private static boolean isPinpopPackage(String packageName) {
		return packageName.equals("com.pinpop") || packageName.startsWith("com.pinpop.");
	}

	private static boolean isJdk(JavaClass type) {
		String packageName = type.getPackageName();
		return type.isPrimitive()
				|| type.getName().equals("void")
				|| packageName.equals("java")
				|| packageName.startsWith("java.");
	}

	private static boolean isPackageInfo(JavaClass item) {
		return item.getSimpleName().equals("package-info");
	}
}
