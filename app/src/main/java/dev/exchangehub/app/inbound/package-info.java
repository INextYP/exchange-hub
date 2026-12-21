/** Signed result webhook: raw storage before parsing, HMAC, dedup via processed_message, quarantine. */
@org.springframework.modulith.ApplicationModule(allowedDependencies = {"tasks", "audit", "common"})
package dev.exchangehub.app.inbound;
