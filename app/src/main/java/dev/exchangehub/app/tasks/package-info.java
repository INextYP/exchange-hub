/** Task aggregate, the single TaskStateMachine, idempotent creation, result ordering policy, initiator API. */
@org.springframework.modulith.ApplicationModule(allowedDependencies = {"identity", "audit", "common"})
package dev.exchangehub.app.tasks;
