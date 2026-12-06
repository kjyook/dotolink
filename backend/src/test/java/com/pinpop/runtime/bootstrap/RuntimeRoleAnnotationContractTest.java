package com.pinpop.runtime.bootstrap;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import com.pinpop.runtime.application.fixture.RuntimeRoleMisuseFixtures;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

class RuntimeRoleAnnotationContractTest {

	private static final ArchRule BOOTSTRAP_ONLY = classes()
			.that().areAnnotatedWith(ApiRuntime.class)
			.or().areAnnotatedWith(WorkerRuntime.class)
			.should().resideInAPackage("..bootstrap..")
			.allowEmptyShould(true);

	@Test
	void apiRuntimeHasTheExactComposedContract() {
		assertAnnotationContract(ApiRuntime.class, "!worker");
	}

	@Test
	void workerRuntimeHasTheExactComposedContract() {
		assertAnnotationContract(WorkerRuntime.class, "worker & !api");
	}

	@Test
	void productionRuntimeAnnotationsStayInBootstrap() {
		JavaClasses production = new ClassFileImporter()
				.withImportOption(new ImportOption.DoNotIncludeTests())
				.importPackages("com.pinpop");

		BOOTSTRAP_ONLY.check(production);
	}

	@Test
	void rejectsRuntimeAnnotationsOutsideBootstrap() {
		JavaClasses fixtures = new ClassFileImporter().importClasses(
				RuntimeRoleMisuseFixtures.ApiMisuse.class,
				RuntimeRoleMisuseFixtures.WorkerMisuse.class);

		assertThatThrownBy(() -> BOOTSTRAP_ONLY.check(fixtures))
				.isInstanceOf(AssertionError.class)
				.hasMessageContaining("bootstrap");
	}

	private static void assertAnnotationContract(Class<?> annotationType, String profileExpression) {
		assertThat(annotationType.getAnnotation(Target.class).value()).containsExactly(ElementType.TYPE);
		assertThat(annotationType.getAnnotation(Retention.class).value()).isEqualTo(RetentionPolicy.RUNTIME);
		assertThat(annotationType).hasAnnotation(Documented.class);
		assertThat(annotationType.getAnnotation(Configuration.class).proxyBeanMethods()).isFalse();
		assertThat(annotationType.getAnnotation(Profile.class).value()).containsExactly(profileExpression);
	}
}
