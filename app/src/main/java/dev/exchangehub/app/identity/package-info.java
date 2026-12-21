/** Users, roles, authentication (session + CSRF, ADR-0005), current user. */
@org.springframework.modulith.ApplicationModule(allowedDependencies = {"audit", "common"})
package dev.exchangehub.app.identity;
