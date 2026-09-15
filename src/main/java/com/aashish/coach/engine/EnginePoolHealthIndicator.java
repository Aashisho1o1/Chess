package com.aashish.coach.engine;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Publishes the engine pool's real state on /actuator/health.
 *
 * These counters already existed and were never wired to anything, which is how
 * a pool can shrink to zero without anyone noticing. The frontend reads this
 * instead of printing a hardcoded engine version.
 */
@Component
public class EnginePoolHealthIndicator implements HealthIndicator {

  private final EnginePool pool;

  public EnginePoolHealthIndicator(EnginePool pool) {
    this.pool = pool;
  }

  @Override
  public Health health() {
    int live = pool.live();
    Health.Builder status = live == 0 ? Health.down() : Health.up();
    return status
        .withDetail("engines", live)
        .withDetail("poolSize", pool.poolSize())
        .withDetail("available", pool.available())
        .withDetail("restarts", pool.restarts())
        .withDetail("degraded", live < pool.poolSize())
        .withDetail("binary", pool.binary())
        .build();
  }
}
