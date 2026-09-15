package com.aashish.coach.engine;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A connection pool whose connections are operating system processes.
 *
 * Sizing is a real capacity decision, not a constant to guess:
 * poolSize * hashMb is RAM you hold permanently. Four engines at 256MB is 1GB
 * sitting idle between requests.
 *
 * A missing or broken engine binary DEGRADES this service, it does not delete
 * it. Throwing from the constructor fails the Spring context, which takes down
 * the static frontend and the health endpoint too -- exactly the two things you
 * need in order to find out what went wrong.
 */
@Component
public class EnginePool implements AutoCloseable {

  private static final Logger log = LoggerFactory.getLogger(EnginePool.class);

  public interface EngineWork<T> {
    T apply(UciEngine engine) throws IOException;
  }

  private final BlockingQueue<UciEngine> idle;
  private final String binary;
  private final int poolSize, hashMb, threads;
  private final AtomicInteger restarts = new AtomicInteger();
  /** Engines that exist right now. Drops when a restart fails; never silently. */
  private final AtomicInteger live = new AtomicInteger();

  public EnginePool(
      @Value("${engine.binary:stockfish}") String binary,
      @Value("${engine.pool-size:3}") int poolSize,
      @Value("${engine.hash-mb:256}") int hashMb,
      @Value("${engine.threads:1}") int threads) {
    this.binary = binary;
    this.poolSize = poolSize;
    this.hashMb = hashMb;
    this.threads = threads;
    this.idle = new ArrayBlockingQueue<>(poolSize);
    for (int i = 0; i < poolSize; i++) {
      try {
        idle.add(new UciEngine(binary, hashMb, threads, "engine-" + i));
        live.incrementAndGet();
      } catch (IOException e) {
        log.error("engine-{} failed to start from binary '{}': {}", i, binary, e.getMessage());
      }
    }
    if (live.get() == 0) {
      log.error(
          "NO chess engine started from '{}'. Analysis will fail until this is fixed; "
              + "set STOCKFISH_PATH or engine.binary to a working Stockfish executable.",
          binary);
    } else if (live.get() < poolSize) {
      log.warn("engine pool started degraded: {} of {} engines", live.get(), poolSize);
    }
  }

  public <T> T withEngine(EngineWork<T> work)
      throws IOException, InterruptedException, TimeoutException {
    // Fail immediately and legibly rather than making every caller wait out the
    // 30s poll below for an engine that is never coming.
    if (live.get() == 0)
      throw new IOException("no chess engine available (binary '" + binary + "' did not start)");

    UciEngine e = idle.poll(30, TimeUnit.SECONDS);
    if (e == null) throw new TimeoutException("no engine available after 30s");
    try {
      T result = work.apply(e);
      if (e.healthy()) idle.put(e);
      else replace(e);
      return result;
    } catch (IOException | RuntimeException ex) {
      // A throw means the engine's state is unknown. Never return it to the pool.
      replace(e);
      throw ex;
    }
  }

  private void replace(UciEngine dead) {
    dead.close();
    int n = restarts.incrementAndGet();
    try {
      idle.put(new UciEngine(binary, hashMb, threads, "engine-r" + n));
    } catch (IOException | InterruptedException ex) {
      if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
      int remaining = live.decrementAndGet();
      log.error(
          "engine restart failed, pool is now {} of {} engines: {}", remaining, poolSize, ex.toString());
    }
  }

  public int restarts() {
    return restarts.get();
  }

  public int available() {
    return idle.size();
  }

  public int live() {
    return live.get();
  }

  public int poolSize() {
    return poolSize;
  }

  public String binary() {
    return binary;
  }

  @Override
  @PreDestroy
  public void close() {
    idle.forEach(UciEngine::close);
  }
}
