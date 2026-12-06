package com.pinpop.modelinference.architecture.fixtures.selfregistration.beanfactoryinitializer.infrastructure;

import org.springframework.beans.factory.BeanFactoryInitializer;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;

public final class BeanFactoryInitializerAdapter
		implements BeanFactoryInitializer<ConfigurableListableBeanFactory> {

	@Override
	public void initialize(ConfigurableListableBeanFactory beanFactory) {
	}
}
