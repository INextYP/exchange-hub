/** Transactional outbox, dispatcher (SKIP LOCKED + lease), external system client, error classification, backoff. */
@org.springframework.modulith.ApplicationModule(allowedDependencies = {"tasks", "audit", "common"})
package dev.exchangehub.app.dispatch;
