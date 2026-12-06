package com.pinpop.extractionjob.bootstrap;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.ConfigurableApplicationContext;

/** Explicit opt-in test launcher registration, never discovered by production component scanning. */
public final class CapacityComparisonRuntimeComposition implements BeanPostProcessor {
    private final BeanPostProcessor hooks;
    private CapacityComparisonRuntimeComposition(BeanPostProcessor hooks){this.hooks=java.util.Objects.requireNonNull(hooks);}
    public static CapacityComparisonRuntimeComposition install(ConfigurableApplicationContext context,BeanPostProcessor hooks){
        var composition=new CapacityComparisonRuntimeComposition(hooks);context.getBeanFactory().addBeanPostProcessor(composition);return composition;
    }
    @Override public Object postProcessAfterInitialization(Object bean,String name){return hooks.postProcessAfterInitialization(bean,name);}
}
