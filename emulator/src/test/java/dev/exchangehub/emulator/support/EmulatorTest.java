package dev.exchangehub.emulator.support;

import org.junit.jupiter.api.BeforeEach;

/** Base class: shared emulator instance, clean database and default (all off, immediate execution) faults. */
public abstract class EmulatorTest {

    protected Emulator emu;

    @BeforeEach
    void resetEmulator() {
        emu = Emulator.get();
        emu.ensureDefaultConfig();
        emu.reset();
        emu.setFaults();
    }
}
