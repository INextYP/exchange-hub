package dev.exchangehub.app.dispatch;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class DispatchConfig {

    @Bean
    @ConditionalOnMissingBean(DispatchFaultInjector.class)
    DispatchFaultInjector dispatchFaultInjector() {
        return DispatchFaultInjector.NONE;
    }
}
