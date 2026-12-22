package dev.exchangehub.app.common;

import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Time and randomness are injected everywhere (PROMPT §4): tests register their own {@link Clock}
 * (a shared MutableClock for app and emulator, ADR-0007) and {@link RandomSource} before refresh.
 */
@Configuration(proxyBeanMethods = false)
public class TimeConfig {

    @Bean
    @ConditionalOnMissingBean(Clock.class)
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    @ConditionalOnMissingBean(RandomSource.class)
    RandomSource randomSource() {
        return () -> ThreadLocalRandom.current().nextDouble();
    }

    @Bean
    @ConditionalOnMissingBean(IdGenerator.class)
    IdGenerator idGenerator() {
        return UUID::randomUUID;
    }
}
