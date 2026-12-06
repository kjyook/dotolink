package com.pinpop.modelinference.architecture.fixtures.selfregistration.metabean.infrastructure;

public final class MetaBeanRegistrationAdapter {

	@ComposedBean
	public Object registeredBean() {
		return new Object();
	}
}
