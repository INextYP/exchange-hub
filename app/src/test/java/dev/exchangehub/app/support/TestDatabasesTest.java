package dev.exchangehub.app.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** TEST_DB_SUFFIX: parallel worktrees get their own test databases without renaming them in code. */
class TestDatabasesTest {

    @Test
    void noSuffixKeepsTheNames() {
        assertThat(TestDatabases.suffixed("exchange_hub_test", null)).isEqualTo("exchange_hub_test");
        assertThat(TestDatabases.suffixed("exchange_hub_test", "")).isEqualTo("exchange_hub_test");
    }

    @Test
    void aSuffixIsAppended() {
        assertThat(TestDatabases.suffixed("exchange_hub_test", "_op")).isEqualTo("exchange_hub_test_op");
    }

    @Test
    void anUnsafeSuffixIsRefusedBecauseItGoesIntoDropDatabase() {
        assertThatThrownBy(() -> TestDatabases.suffixed("exchange_hub_test", "; drop database postgres"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("TEST_DB_SUFFIX");
        assertThatThrownBy(() -> TestDatabases.suffixed("exchange_hub_test", "_Upper")).isInstanceOf(IllegalArgumentException.class);
    }
}
