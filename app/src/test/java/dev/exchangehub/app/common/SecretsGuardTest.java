package dev.exchangehub.app.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** Spec §12: empty or example secrets stop the application outside the test profile. */
class SecretsGuardTest {

    private static MockEnvironment good() {
        return new MockEnvironment()
                .withProperty("exchange-hub.inbound.hmac-secret", "0123456789abcdef0123456789abcdef")
                .withProperty("exchange-hub.emulator.client-token", "client-token-value")
                .withProperty("exchange-hub.emulator.admin-token", "admin-token-value");
    }

    @Test
    void validSecretsStart() {
        assertThatCode(() -> SecretsGuard.verify(good())).doesNotThrowAnyException();
    }

    @Test
    void emptyOrMissingSecretRefusesToStartAndNamesTheVariableButNotItsValue() {
        assertThatThrownBy(() -> SecretsGuard.verify(good().withProperty("exchange-hub.inbound.hmac-secret", "")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("INBOUND_HMAC_SECRET");
        assertThatThrownBy(() -> SecretsGuard.verify(new MockEnvironment()))
                .hasMessageContaining("INBOUND_HMAC_SECRET").hasMessageContaining("EMULATOR_CLIENT_TOKEN").hasMessageContaining("EMULATOR_ADMIN_TOKEN");
    }

    @Test
    void exampleValuesAreRefused() {
        assertThatThrownBy(() -> SecretsGuard.verify(good().withProperty("exchange-hub.emulator.admin-token", "change-me-admin")))
                .hasMessageContaining("EMULATOR_ADMIN_TOKEN").hasMessageNotContaining("change-me-admin");
        assertThatThrownBy(() -> SecretsGuard.verify(good().withProperty("exchange-hub.emulator.client-token", "CHANGE-ME")))
                .hasMessageContaining("EMULATOR_CLIENT_TOKEN");
    }

    private static MockEnvironment demoOnly(String... profiles) {
        MockEnvironment env = new MockEnvironment()
                .withProperty("exchange-hub.inbound.hmac-secret", "DEMO-ONLY-hmac-secret-0123456789abcdef")
                .withProperty("exchange-hub.emulator.client-token", "DEMO-ONLY-client-token")
                .withProperty("exchange-hub.emulator.admin-token", "demo-only-admin-token");
        env.setActiveProfiles(profiles);
        return env;
    }

    @Test
    void demoOnlySecretsAreRefusedOutsideTheDemoProfile() {
        assertThatThrownBy(() -> SecretsGuard.verify(demoOnly()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DEMO-ONLY").hasMessageContaining("'demo' profile")
                .hasMessageContaining("INBOUND_HMAC_SECRET").hasMessageContaining("EMULATOR_CLIENT_TOKEN").hasMessageContaining("EMULATOR_ADMIN_TOKEN");
        assertThatThrownBy(() -> SecretsGuard.verify(demoOnly("prod"))).hasMessageContaining("DEMO-ONLY");
        assertThatThrownBy(() -> SecretsGuard.verify(good().withProperty("exchange-hub.inbound.hmac-secret", "xx-changeme-xx")))
                .hasMessageContaining("INBOUND_HMAC_SECRET");
    }

    @Test
    void demoProfileAllowsDemoOnlySecretsButStillNeedsThemNonEmpty() {
        assertThatCode(() -> SecretsGuard.verify(demoOnly("demo"))).doesNotThrowAnyException();
        MockEnvironment empty = demoOnly("demo").withProperty("exchange-hub.emulator.admin-token", "");
        assertThatThrownBy(() -> SecretsGuard.verify(empty)).hasMessageContaining("EMULATOR_ADMIN_TOKEN");
    }

    @Test
    void testProfileIsExempt() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("test");
        assertThat(env.getActiveProfiles()).contains("test");
        assertThatCode(() -> SecretsGuard.verify(env)).doesNotThrowAnyException();
    }

    @Test
    void theGuardIsWiredIntoTheContext() {
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withUserConfiguration(SecretsGuard.class)
                .run(ctx -> assertThat(ctx).hasFailed());
    }
}
