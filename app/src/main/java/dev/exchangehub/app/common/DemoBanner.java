package dev.exchangehub.app.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Loud startup warning in the {@code demo} profile (H08): demo secrets and demo users are not for production. */
@Component
@Profile("demo")
class DemoBanner implements ApplicationRunner {

    static final String MESSAGE = "DEMO MODE: demo secrets and demo users — not for production use";

    private static final Logger LOG = LoggerFactory.getLogger(DemoBanner.class);

    @Override
    public void run(ApplicationArguments args) {
        String bar = "!".repeat(MESSAGE.length() + 8);
        LOG.warn("\n{}\n!!! {} !!!\n{}", bar, MESSAGE, bar);
    }
}
