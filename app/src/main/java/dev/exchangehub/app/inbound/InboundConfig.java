package dev.exchangehub.app.inbound;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class InboundConfig {

    @Bean
    @ConditionalOnMissingBean(InboundFaultInjector.class)
    InboundFaultInjector inboundFaultInjector() {
        return InboundFaultInjector.NONE;
    }

    @Bean
    SignatureVerifier signatureVerifier(InboundProperties props) {
        return new SignatureVerifier(props.hmacSecret(), props.signatureWindow());
    }
}
