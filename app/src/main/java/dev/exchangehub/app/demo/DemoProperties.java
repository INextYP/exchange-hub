package dev.exchangehub.app.demo;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code exchange-hub.demo.enabled} ({@code DEMO_ENABLED}): without it every {@code /api/demo} route answers 404.
 * {@code seed-tasks}: how many tasks the demo profile seeds into an empty database at startup (0 = none, PR8).
 * {@code seed-random}: seed of the fixture generator. It is configuration on purpose, not a random source: after an interrupted seed
 * the next start must generate the same content for the keys the emulator already has (CLAUDE.md: randomness comes from an injected source).
 */
@ConfigurationProperties("exchange-hub.demo")
record DemoProperties(@DefaultValue("false") boolean enabled, @DefaultValue("0") int seedTasks, @DefaultValue("20261221") long seedRandom) { }
