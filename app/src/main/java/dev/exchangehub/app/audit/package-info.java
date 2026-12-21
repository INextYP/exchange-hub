/** Append-only audit log: other modules record entries through AuditLog in the same transaction as the change; query API for supervisors. Lowest-level module (depends on common only). */
@org.springframework.modulith.ApplicationModule(allowedDependencies = {"common"})
package dev.exchangehub.app.audit;
