/** Demo scenarios: proxy to the emulator admin API (token stays server-side), enabled by DEMO_ENABLED. */
@org.springframework.modulith.ApplicationModule(allowedDependencies = {"tasks", "dispatch", "identity", "audit", "common"})
package dev.exchangehub.app.demo;
