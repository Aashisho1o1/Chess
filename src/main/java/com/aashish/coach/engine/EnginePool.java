package com.aashish.coach.engine;

import jakarta.annotation.PreDestroy;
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
 */
@Component
public class EnginePool implements AutoCloseable {

  public interface EngineWork<T> {
    T apply(UciEngine engine) throws IOException;
  }

  private final BlockingQueue<UciEngine> idle;
  private final String binary;
  private final int hashMb, threads;
  private final AtomicInteger restarts = new AtomicInteger();

  public EnginePool(
      @Value("${engine.binary:/usr/games/stockfish}") String binary,
      @Value("${engine.pool-size:3}") int poolSize,
      @Value("${engine.hash-mb:256}") int hashMb,
      @Value("${engine.threads:1}") int threads)
      throws IOException {
    this.binary = binary;
    this.hashMb = hashMb;
    this.threads = threads;
    this.idle = new ArrayBlockingQueue<>(poolSize);
    for (int i = 0; i < poolSize; i++) {
      idle.add(new UciEngine(binary, hashMb, threads, "engine-" + i));
    }
  }

  public <T> T withEngine(EngineWork<T> work)
      throws IOException, InterruptedException, TimeoutException {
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
      // Pool is now one smaller. Surface this as a metric; do not fail silently.
    }
  }

  public int restarts() {
    return restarts.get();
  }

  public int available() {
    return idle.size();
  }

  @Override
  @PreDestroy
  public void close() {
    idle.forEach(UciEngine::close);
  }
}
