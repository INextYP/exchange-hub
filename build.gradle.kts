// Root build: plugin versions only. Modules: app (main service), emulator (external system emulator).
// Frontend lives in web/ (pnpm) and is wired into app in phase 4.
plugins {
    java
    id("org.springframework.boot") version "4.2.1" apply false
    id("io.spring.dependency-management") version "1.1.7" apply false
}

subprojects {
    group = "dev.exchangehub"
    version = "0.1.0-SNAPSHOT"
}
