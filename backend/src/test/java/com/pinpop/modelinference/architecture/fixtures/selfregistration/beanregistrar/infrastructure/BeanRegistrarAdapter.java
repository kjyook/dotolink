package com.pinpop.modelinference.architecture.fixtures.selfregistration.beanregistrar.infrastructure;

import org.springframework.beans.factory.BeanRegistrar;
import org.springframework.beans.factory.BeanRegistry;
import org.springframework.core.env.Environment;

public final class BeanRegistrarAdapter implements BeanRegistrar {

	@Override
	public void register(BeanRegistry registry, Environment environment) {
	}
}
