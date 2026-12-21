/** Operator API: problem queue, task details, retry, manual close, discrepancy resolution, quarantine review. */
@org.springframework.modulith.ApplicationModule(allowedDependencies = {"tasks", "dispatch", "inbound", "identity", "audit", "common"})
package dev.exchangehub.app.operator;
