package com.pinpop.modelinference.architecture.fixtures.selfregistration.importselector.infrastructure;

import org.springframework.context.annotation.ImportSelector;
import org.springframework.core.type.AnnotationMetadata;

public final class ImportSelectorAdapter implements ImportSelector {

	@Override
	public String[] selectImports(AnnotationMetadata importingClassMetadata) {
		return new String[0];
	}
}
