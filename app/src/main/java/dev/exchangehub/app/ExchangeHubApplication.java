package dev.exchangehub.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.modulith.Modulithic;

/**
 * Exchange Hub main application. Application modules (Spring Modulith, ADR-0001): tasks, dispatch, inbound,
 * operator, reconciliation, audit, identity, demo; shared kernel: common.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@Modulithic(sharedModules = "common")
public class ExchangeHubApplication {

    public static void main(String[] args) {
        SpringApplication.run(ExchangeHubApplication.class, args);
    }
}
