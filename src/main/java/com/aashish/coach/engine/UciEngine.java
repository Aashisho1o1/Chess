package com.aashish.coach.engine;

import java.io.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A single Stockfish process, driven over stdin/stdout.
 *
 * NOT thread safe. One caller at a time. Use EnginePool to hand these out,
 * because UCI is a stateful conversation: two threads interleaving
 * "position ... / go ..." on the same process will read each other's output.
 */
public class UciEngine implements AutoCloseable {

  private static final Pattern CP = Pattern.compile("score cp (-?\\d+)");
  private static final Pattern MATE = Pattern.compile("score mate (-?\\d+)");
  private static final Pattern DEPTH = Pattern.compile("^info depth (\\d+)");
  private static final Pattern PV = Pattern.compile(" pv (.+)$");

  private final Process proc;
  private final BufferedWriter in;
  private final BufferedReader out;
  private final String id;

  public UciEngine(String binaryPath, int hashMb, int threads, String id) throws IOException {
    this.id = id;
    this.proc = new ProcessBuilder(binaryPath).redirectErrorStream(true).start();
    this.in = new BufferedWriter(new OutputStreamWriter(proc.getOutputStream()));
    this.out = new BufferedReader(new InputStreamReader(proc.getInputStream()));

    send("uci");
    awaitToken("uciok", Duration.ofSeconds(10)); // if this never arrives it is not an engine

    send("setoption name Hash value " + hashMb); // THIS process owns this much RAM
    send("setoption name Threads value " + threads);
    send("isready");
    awaitToken("readyok", Duration.ofSeconds(10));
  }

  private void send(String cmd) throws IOException {
    in.write(cmd);
    in.newLine();
    in.flush();
  }

  /**
   * Read until a token appears or the deadline passes.
   * A wedged engine must never wedge the calling thread. This is the reason
   * you cannot just use a blocking readLine() and hope.
   */
  private void awaitToken(String token, Duration timeout) throws IOException {
    long deadline = System.nanoTime() + timeout.toNanos();
    while (System.nanoTime() < deadline) {
      if (!out.ready()) {
        try {
          Thread.sleep(1);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException("interrupted waiting for " + token);
        }
        continue;
      }
      String line = out.readLine();
      if (line == null) throw new IOException("engine " + id + " died");
      if (line.startsWith(token)) return;
    }
    throw new IOException("engine " + id + " timed out waiting for " + token);
  }

  /**
   * Analyse a position to a fixed depth.
   *
   * movesUci is the line played to reach the position from fen, and it is not
   * optional decoration: a bare "position fen X" gives the engine no history,
   * so it cannot see threefold repetition or the fifty-move rule and will
   * happily evaluate a drawn perpetual as a winning attack. Pass the whole
   * game; the engine needs it to apply its own draw rules.
   */
  public Evaluation analyse(String fen, List<String> movesUci, int depth, Duration timeout)
      throws IOException {
    StringBuilder position = new StringBuilder("position fen ").append(fen);
    if (movesUci != null && !movesUci.isEmpty()) {
      position.append(" moves");
      for (String m : movesUci) position.append(' ').append(m);
    }
    send(position.toString());
    send("go depth " + depth);

    Integer cp = null, mate = null;
    String pv = "";
    int d = 0;

    long deadline = System.nanoTime() + timeout.toNanos();
    while (System.nanoTime() < deadline) {
      if (!out.ready()) {
        try {
          Thread.sleep(1);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          break;
        }
        continue;
      }
      String line = out.readLine();
      if (line == null) throw new IOException("engine " + id + " died mid-search");

      if (line.startsWith("info") && line.contains(" pv ")) {
        Matcher mc = CP.matcher(line);
        Matcher mm = MATE.matcher(line);
        Matcher md = DEPTH.matcher(line);
        Matcher mp = PV.matcher(line);

        // The other unit MUST be invalidated. A stale cp beside a fresh
        // mate score is how a forced mate gets classified as "imprecise".
        if (mc.find()) {
          cp = Integer.parseInt(mc.group(1));
          mate = null;
        } else if (mm.find()) {
          mate = Integer.parseInt(mm.group(1));
          cp = null;
        }
        if (md.find()) d = Integer.parseInt(md.group(1));
        if (mp.find()) pv = mp.group(1);
      } else if (line.startsWith("bestmove")) {
        String best = line.split("\\s+")[1];
        // "(none)" means no legal moves: checkmate or stalemate.
        // The score fields are meaningless here. Do not compute a loss.
        boolean terminal = "(none)".equals(best);
        return new Evaluation(cp, mate, best, pv, d, terminal);
      }
    }
    // Cancellation is a PROTOCOL action. Abandoning the future leaves the
    // engine searching forever and the process pinned at 100% CPU.
    send("stop");
    throw new IOException("engine " + id + " search exceeded " + timeout);
  }

  public boolean healthy() {
    return proc.isAlive();
  }

  @Override
  public void close() {
    try {
      send("quit");
    } catch (IOException ignored) {
    }
    proc.destroy();
    try {
      if (!proc.waitFor(2, TimeUnit.SECONDS)) proc.destroyForcibly();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      proc.destroyForcibly();
    }
  }
}
