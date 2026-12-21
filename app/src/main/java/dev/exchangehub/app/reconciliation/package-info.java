/** Reconciliation runs: compare our state with the external system and act through the state machine. */
@org.springframework.modulith.ApplicationModule(allowedDependencies = {"tasks", "dispatch", "identity", "audit", "common"})
package dev.exchangehub.app.reconciliation;
