package dev.exchangehub.app.tasks;

import java.time.Instant;

/**
 * Published synchronously inside the transition's transaction (spring {@code @EventListener}, never
 * {@code @ApplicationModuleListener}: that one fires after commit and would break D07). {@code dispatch} listens to it to
 * create, cancel or reschedule outbox records. {@code task} is the state after the transition; {@code from} is null for T1.
 */
public record TaskTransitioned(TaskTransition transition, TaskState from, TaskState to, Task task, String actor, Instant at) { }
