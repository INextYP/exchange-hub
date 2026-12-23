package dev.exchangehub.app.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.common.WorkGate;
import dev.exchangehub.app.demo.DemoSeedRaceScenario;
import dev.exchangehub.app.support.TestSystem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Review PR8 #5030728438 (H29): the race of the seed itself, reproduced (see {@link DemoSeedRaceScenario}). The dispatcher must claim
 * nothing between the app's rows and the in-flight operations of the emulator; without the gate the same moment would turn the due
 * tasks into "not found" discrepancies.
 */
@Tag("acceptance")
class DemoSeedRaceTest {

    private final TestSystem system = TestSystem.get();

    @AfterEach
    void releaseTheGate() {
        system.app().getBean(WorkGate.class).release();
    }

    @Test
    void theDispatcherClaimsNothingBetweenTheAppRowsAndTheInFlightOperationsOfTheEmulator() {
        DemoSeedRaceScenario.Outcome o = DemoSeedRaceScenario.run(system);

        assertThat(o.startupFailure()).as("the seed itself worked").isNull();
        assertThat(o.claimsInTheWindow()).as("the window was reached").isNotNegative();
        assertThat(o.pendingInTheWindow()).as("tasks that would be due were there: the test is not vacuous").isPositive();
        assertThat(o.claimsInTheWindow()).as("claims by the dispatcher while the emulator lacked the in-flight operations").isZero();
        assertThat(o.pendingAfter()).isEqualTo(o.pendingInTheWindow());
        assertThat(o.gateOpen()).isTrue();
    }
}
