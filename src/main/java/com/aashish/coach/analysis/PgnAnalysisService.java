package com.aashish.coach.analysis;

import com.aashish.coach.engine.EnginePool;
import com.aashish.coach.engine.Evaluation;
import com.github.bhlangonijr.chesslib.Board;
import com.github.bhlangonijr.chesslib.Side;
import com.github.bhlangonijr.chesslib.game.Game;
import com.github.bhlangonijr.chesslib.move.Move;
import com.github.bhlangonijr.chesslib.move.MoveList;
import com.github.bhlangonijr.chesslib.pgn.PgnHolder;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/**
 * PGN in, per-ply analysis out.
 *
 * THE BUG THIS CLASS EXISTS TO PREVENT: UCI scores are relative to the side to
 * move. If you do not normalize, every second ply has an inverted sign and your
 * blunder detector blames the wrong player for half the game. It is the single
 * most common defect in this kind of project and it is invisible in testing
 * unless you check a game where only one side blunders.
 */
@Service
public class PgnAnalysisService {

  /**
   * Analysis is deterministic: same position, same depth, same answer, forever.
   * Bounded, because an unbounded map keyed on positions is a memory leak with
   * a cache's job title -- a long-running server never stops adding to it.
   */
  private static final int CACHE_MAX_ENTRIES = 20_000;

  private final EnginePool pool;
  private final MotifDetector motifs;

  private final Map<String, Evaluation> cache =
      Collections.synchronizedMap(
          new LinkedHashMap<>(1024, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Evaluation> eldest) {
              return size() > CACHE_MAX_ENTRIES;
            }
          });

  public PgnAnalysisService(EnginePool pool, MotifDetector motifs) {
    this.pool = pool;
    this.motifs = motifs;
  }

  @FunctionalInterface
  public interface GameInitListener {
    void onInit(Map<String, String> headers, String initialFen, int initialEvalWhiteCp, int totalPlies);
  }

  /**
   * Called once per analysed ply. Throwing from here ABORTS the analysis, which
   * is how a disconnected client stops work that nobody is waiting for any more.
   */
  @FunctionalInterface
  public interface PlyConsumer {
    void accept(MoveFacts facts, int currentPly, int totalPlies);
  }

  public record GameReport(
      Map<String, String> headers,
      String initialFen,
      int initialEvalWhiteCp,
      List<MoveFacts> plies,
      int cacheHits,
      long elapsedMs) {

    public List<MoveFacts> coachable() {
      return plies.stream().filter(p -> p.severity().worthCoaching()).toList();
    }
  }

  public GameReport analyse(String pgnText, int depth) throws Exception {
    return analyse(pgnText, depth, null, null);
  }

  public GameReport analyse(String pgnText, int depth, PlyConsumer onPly) throws Exception {
    return analyse(pgnText, depth, null, onPly);
  }

  public GameReport analyse(String pgnText, int depth, GameInitListener onInit, PlyConsumer onPly) throws Exception {
    long t0 = System.nanoTime();

    Game game = parse(pgnText);
    game.loadMoveText();
    MoveList moves = game.getHalfMoves();

    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("white", game.getWhitePlayer() == null ? "?" : game.getWhitePlayer().getName());
    headers.put("black", game.getBlackPlayer() == null ? "?" : game.getBlackPlayer().getName());
    headers.put(
        "result",
        game.getResult() == null ? "*" : game.getResult().getDescription());

    // A PGN may start from a set-up position. Replaying its moves from the
    // standard start silently produces a confident analysis of a different game.
    Board board = new Board();
    String startFen = startingFen(game, moves);
    if (startFen != null) board.loadFromFen(startFen);
    String initialFen = board.getFen();

    List<MoveFacts> out = new ArrayList<>();
    List<String> history = new ArrayList<>(); // UCI moves played so far, for the engine
    int[] hits = {0};

    Evaluation before = evaluate(initialFen, history, depth, hits);
    boolean whiteStarts = board.getSideToMove() == Side.WHITE;
    int initialEvalWhiteCp = before.white(whiteStarts);
    int ply = 0;

    if (onInit != null) {
      onInit.onInit(headers, initialFen, initialEvalWhiteCp, moves.size());
    }

    for (Move move : moves) {
      ply++;
      boolean whiteToMove = board.getSideToMove() == Side.WHITE;
      String fenBefore = board.getFen();
      String sanPlayed = moveToSan(board, move);
      String uciPlayed = move.toString(); // e.g. "f6d7"
      String bestUci = before.bestMove();
      String bestSan = sanOfUci(board, bestUci);
      // The PV is converted to SAN HERE, against the position it belongs to.
      // Everything downstream -- the prompt and the verifier's allowed set --
      // then speaks one notation. Mixing UCI facts with SAN prose is what makes
      // a faithfulness check unable to tell a citation from a hallucination.
      List<String> pvSan = pvToSan(board, before.pv());
      // Phase is a property of the position the move was PLAYED in, not of the
      // position it produced.
      MoveFacts.GamePhase phase = phaseOf(board);

      board.doMove(move);
      history.add(uciPlayed);
      String fenAfter = board.getFen();
      Evaluation after = evaluate(initialFen, history, depth, hits);

      if (after.terminal()) {
        // Checkmate or stalemate. There is no "loss" to compute here;
        // the move that delivered mate is by definition not a mistake.
        int terminalEval = board.isMated() ? (whiteToMove ? Evaluation.MATE_BASE : -Evaluation.MATE_BASE) : 0;
        MoveFacts terminalFact =
            new MoveFacts(
                ply,
                whiteToMove ? "White" : "Black",
                sanPlayed,
                uciPlayed,
                fenBefore,
                fenAfter,
                before.white(whiteToMove),
                terminalEval,
                0,
                Severity.BEST,
                bestUci,
                bestSan,
                List.of(),
                Set.of(),
                phase,
                true);
        out.add(terminalFact);
        if (onPly != null) {
          onPly.accept(terminalFact, ply, moves.size());
        }
        break;
      }

      int beforeW = before.white(whiteToMove);
      int afterW = after.white(!whiteToMove); // side to move has flipped
      int loss = whiteToMove ? (beforeW - afterW) : (afterW - beforeW);

      // Mate scores, expressed from the MOVER's point of view in both
      // positions. "before" is already the mover's view because the mover is
      // the side to move there; "after" is the OPPONENT's view, so it flips.
      Integer moverMateBefore = before.mateIn();
      Integer moverMateAfter = after.mateIn() == null ? null : -after.mateIn();

      Severity sev =
          Severity.classify(loss, uciPlayed.equals(bestUci), moverMateBefore, moverMateAfter);

      Set<Motif> found =
          sev.worthCoaching()
              // The detector replays the engine's refutation, so it needs the
              // raw UCI line from the position after the move.
              ? motifs.detect(fenBefore, fenAfter, uciPlayed, bestUci, after.pv())
              : Set.of();

      MoveFacts fact =
          new MoveFacts(
              ply,
              whiteToMove ? "White" : "Black",
              sanPlayed,
              uciPlayed,
              fenBefore,
              fenAfter,
              beforeW,
              afterW,
              loss,
              sev,
              bestUci,
              bestSan,
              pvSan,
              found,
              phase,
              false);
      out.add(fact);
      if (onPly != null) {
        onPly.accept(fact, ply, moves.size());
      }

      before = after;
    }

    return new GameReport(headers, initialFen, initialEvalWhiteCp, out, hits[0], (System.nanoTime() - t0) / 1_000_000);
  }

  /** chesslib's PgnHolder reads from a file, so the pasted text goes to a temp file. */
  private static Game parse(String pgnText) throws IOException {
    String content = pgnText.trim();
    if (!content.contains("[")) {
      content = "[Event \"Casual Game\"]\n[White \"?\"]\n[Black \"?\"]\n[Result \"*\"]\n\n" + content;
    }
    if (!content.endsWith("*") && !content.endsWith("1-0") && !content.endsWith("0-1") && !content.endsWith("1/2-1/2")) {
      content = content + " *";
    }

    Path tmp = Files.createTempFile("game", ".pgn");
    try {
      Files.writeString(tmp, content);
      PgnHolder holder = new PgnHolder(tmp.toString());
      try {
        holder.loadPgn();
      } catch (Exception e) {
        throw new IllegalArgumentException("Invalid PGN: " + e.getMessage());
      }
      if (holder.getGames().isEmpty()) throw new IllegalArgumentException("no game found in PGN");
      return holder.getGames().get(0);
    } finally {
      // Not in the happy path only: loadMoveText and every other failure below
      // used to leak the file.
      Files.deleteIfExists(tmp);
    }
  }

  /** The [FEN] tag if the game is a set-up position, else null for the standard start. */
  private static String startingFen(Game game, MoveList moves) {
    String fen = game.getFen();
    if (fen == null || fen.isBlank()) fen = moves == null ? null : moves.getStartFen();
    if (fen == null || fen.isBlank()) return null;
    return fen.trim();
  }

  private Evaluation evaluate(String startFen, List<String> history, int depth, int[] hits)
      throws Exception {
    String key = startFen + "|" + String.join(" ", history) + "|" + depth;
    Evaluation cached = cache.get(key);
    if (cached != null) {
      hits[0]++;
      return cached;
    }
    List<String> movesUci = List.copyOf(history);
    Evaluation e =
        pool.withEngine(en -> en.analyse(startFen, movesUci, depth, Duration.ofSeconds(30)));
    cache.put(key, e);
    return e;
  }

  private static String moveToSan(Board board, Move move) {
    MoveList one = new MoveList(board.getFen());
    one.add(move);
    String[] san = one.toSanArray();
    return san.length > 0 ? san[0] : move.toString();
  }

  private static String sanOfUci(Board board, String uci) {
    if (uci == null || uci.length() < 4 || "(none)".equals(uci)) return uci;
    try {
      Board copy = board.clone();
      for (Move m : copy.legalMoves())
        if (m.toString().equals(uci)) return moveToSan(copy, m);
    } catch (Exception ignored) {
    }
    return uci;
  }

  /** Replay a UCI principal variation from {@code from}, rendering each move as SAN. */
  private static List<String> pvToSan(Board from, String pv) {
    if (pv == null || pv.isBlank()) return List.of();
    List<String> san = new ArrayList<>();
    try {
      Board b = from.clone();
      for (String uci : pv.trim().split("\\s+")) {
        Move found = null;
        for (Move m : b.legalMoves()) {
          if (m.toString().equals(uci)) {
            found = m;
            break;
          }
        }
        if (found == null) break; // engine lines can outrun what we can replay
        san.add(moveToSan(b, found));
        b.doMove(found);
      }
    } catch (Exception ignored) {
      // A partial line is still true. An exception here must not fail a game.
    }
    return List.copyOf(san);
  }

  private static MoveFacts.GamePhase phaseOf(Board board) {
    int pieces = Long.bitCount(board.getBitboard());
    if (pieces <= 12) return MoveFacts.GamePhase.ENDGAME;
    if (board.getMoveCounter() <= 20) return MoveFacts.GamePhase.OPENING;
    return MoveFacts.GamePhase.MIDDLEGAME;
  }
}
