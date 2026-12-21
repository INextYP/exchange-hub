package dev.exchangehub.emulator;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Standalone emulator of the external execution system (D08). Own process, own database, own configuration file
 * ({@code emulator.yml}, selected via {@code spring.config.name=emulator}) so that it never mixes with the main
 * application's configuration when both run on one test classpath (ADR-0007).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class EmulatorApplication {

    public static final String CONFIG_NAME = "emulator";

    public static void main(String[] args) {
        System.setProperty("spring.config.name", CONFIG_NAME);
        SpringApplication.run(EmulatorApplication.class, args);
    }
}
