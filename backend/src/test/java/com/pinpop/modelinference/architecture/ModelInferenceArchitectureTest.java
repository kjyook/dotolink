package com.pinpop.modelinference.architecture;

import org.junit.jupiter.api.Test;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.core.domain.JavaClasses;

class ModelInferenceArchitectureTest {

	private static final String MODEL_INFERENCE_PACKAGE = "com.pinpop.modelinference";

	private static final JavaClasses PRODUCTION_CLASSES = new ClassFileImporter()
			.withImportOption(new ImportOption.DoNotIncludeTests())
			.importPackages(MODEL_INFERENCE_PACKAGE);

	@Test
	void productionModelInferenceGraphSatisfiesEveryFailClosedRule() {
		ModelInferenceArchitectureRules.all(MODEL_INFERENCE_PACKAGE)
				.forEach(rule -> rule.check(PRODUCTION_CLASSES));
	}
}
