package com.pinpop.runtime.architecture;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.annotation.RabbitListeners;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.annotation.Schedules;
import org.springframework.stereotype.Controller;

final class RuntimeArchitectureRules {

	private static final String ROOT_APPLICATION = "com.pinpop.PinpopBackendApplication";

	private static final String AUTH_DATABASE_CONFIGURATION =
			"com.pinpop.auth.bootstrap.database.AuthDatabaseBootstrapConfiguration";

	private static final String AUTH_PERSISTENCE_CONFIGURATION =
			"com.pinpop.auth.bootstrap.persistence.AuthPersistenceBootstrapConfiguration";

	private static final String RUNTIME_BOOTSTRAP_PACKAGE = "com.pinpop.runtime.bootstrap";

	private static final Set<String> PROVIDER_PIPELINE_CONFIGURATIONS = Set.of(
			"com.pinpop.extraction.bootstrap.ExtractionBootstrapConfiguration",
			"com.pinpop.modelinference.bootstrap.ModelInferenceBootstrapConfiguration",
			"com.pinpop.placeresolution.bootstrap.PlaceResolutionBootstrapConfiguration",
			"com.pinpop.providerconcurrency.bootstrap.ProviderConcurrencyBootstrapConfiguration");

	private RuntimeArchitectureRules() {
	}

	static List<String> violations(JavaClasses classes) {
		List<String> violations = new ArrayList<>();
		for (JavaClass item : classes) {
			if (item.isAnnotation()) {
				continue;
			}

			boolean apiRuntime = hasApiRuntime(item);
			boolean workerRuntime = hasWorkerRuntime(item);
			if (apiRuntime && workerRuntime) {
				violations.add(item.getName() + " selects both API and Worker runtime roles");
			}
			if ((apiRuntime || workerRuntime) && !isBootstrapPackage(item)) {
				violations.add(item.getName() + " uses a runtime role annotation outside bootstrap");
			}

			if (isConfiguration(item)
					&& !isExactConfigurationException(item)
					&& !(isBootstrapPackage(item) && (apiRuntime || workerRuntime))
					&& !PROVIDER_PIPELINE_CONFIGURATIONS.contains(item.getName())) {
				violations.add(item.getName() + " is an unclassified production configuration");
			}

			if (isController(item)) {
				if (!isApiPackage(item)) {
					violations.add(item.getName() + " declares an HTTP controller outside api");
				}
				if (!registeredByRoleBootstrap(classes, item, true)) {
					violations.add(item.getName() + " is not explicitly registered by an API bootstrap");
				}
			}

			if (isWorkerInbound(item)) {
				if (!isWorkerPackage(item)) {
					violations.add(item.getName() + " declares a Worker inbound outside worker");
				}
				if (!registeredByRoleBootstrap(classes, item, false)) {
					violations.add(item.getName() + " is not explicitly registered by a Worker bootstrap");
				}
			}

			for (Dependency dependency : item.getDirectDependenciesFromSelf()) {
				JavaClass target = dependency.getTargetClass();
				if (target.getPackageName().equals(RUNTIME_BOOTSTRAP_PACKAGE)
						&& !item.getPackageName().equals(RUNTIME_BOOTSTRAP_PACKAGE)
						&& !(isBootstrapPackage(item) && isApprovedRuntimeAnnotation(target))) {
					violations.add(dependency.getDescription()
							+ " imports a non-approved runtime bootstrap type");
				}
			}
		}
		return List.copyOf(violations);
	}

	private static boolean registeredByRoleBootstrap(
			JavaClasses classes, JavaClass inbound, boolean api) {
		for (JavaClass candidate : classes) {
			if (!isBootstrapPackage(candidate)
					|| (api ? !hasApiRuntime(candidate) : !hasWorkerRuntime(candidate))) {
				continue;
			}
			boolean imported = candidate.tryGetAnnotationOfType(Import.class)
					.stream()
					.flatMap(annotation -> Arrays.stream(annotation.value()))
					.anyMatch(importedType -> importedType.getName().equals(inbound.getName()));
			boolean declaredAsBean = candidate.getMethods().stream()
					.filter(method -> method.getOwner().equals(candidate))
					.filter(method -> method.isAnnotatedWith(Bean.class)
							|| method.isMetaAnnotatedWith(Bean.class))
					.anyMatch(method -> method.getRawReturnType().equals(inbound));
			if (imported || declaredAsBean) {
				return true;
			}
		}
		return false;
	}

	private static boolean isConfiguration(JavaClass item) {
		return item.isAnnotatedWith(Configuration.class)
				|| item.isMetaAnnotatedWith(Configuration.class);
	}

	private static boolean hasApiRuntime(JavaClass item) {
		return item.isAnnotatedWith(ApiRuntime.class) || item.isMetaAnnotatedWith(ApiRuntime.class);
	}

	private static boolean hasWorkerRuntime(JavaClass item) {
		return item.isAnnotatedWith(WorkerRuntime.class)
				|| item.isMetaAnnotatedWith(WorkerRuntime.class);
	}

	private static boolean isController(JavaClass item) {
		return item.isAnnotatedWith(Controller.class) || item.isMetaAnnotatedWith(Controller.class);
	}

	private static boolean isWorkerInbound(JavaClass item) {
		if (item.isAnnotatedWith(RabbitListener.class)
				|| item.isMetaAnnotatedWith(RabbitListener.class)
				|| item.isAnnotatedWith(RabbitListeners.class)
				|| item.isMetaAnnotatedWith(RabbitListeners.class)) {
			return true;
		}
		for (JavaMethod method : item.getMethods()) {
			if (method.getOwner().equals(item)
					&& (method.isAnnotatedWith(RabbitListener.class)
							|| method.isMetaAnnotatedWith(RabbitListener.class)
							|| method.isAnnotatedWith(RabbitListeners.class)
							|| method.isMetaAnnotatedWith(RabbitListeners.class)
							|| method.isAnnotatedWith(Scheduled.class)
							|| method.isMetaAnnotatedWith(Scheduled.class)
							|| method.isAnnotatedWith(Schedules.class)
							|| method.isMetaAnnotatedWith(Schedules.class))) {
				return true;
			}
		}
		return false;
	}

	private static boolean isApprovedRuntimeAnnotation(JavaClass target) {
		return target.getName().equals(ApiRuntime.class.getName())
				|| target.getName().equals(WorkerRuntime.class.getName())
				|| target.getName().equals(
						"com.pinpop.runtime.bootstrap.ProviderPipelineRuntimeCondition");
	}

	private static boolean isExactConfigurationException(JavaClass item) {
		return item.getName().equals(ROOT_APPLICATION)
				|| item.getName().equals(AUTH_DATABASE_CONFIGURATION)
				|| item.getName().equals(AUTH_PERSISTENCE_CONFIGURATION);
	}

	private static boolean isBootstrapPackage(JavaClass item) {
		return item.getPackageName().matches("com\\.pinpop\\..*\\.bootstrap(?:\\..*)?");
	}

	private static boolean isApiPackage(JavaClass item) {
		return item.getPackageName().matches("com\\.pinpop\\..*\\.api(?:\\..*)?");
	}

	private static boolean isWorkerPackage(JavaClass item) {
		return item.getPackageName().matches("com\\.pinpop\\..*\\.worker(?:\\..*)?");
	}
}
