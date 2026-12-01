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

import java.time.Duration;
import java.util.*;
import java.util.function.Consumer;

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

  /** The PGN could not be read. The message is written for the user and safe to show. */
  public static class InvalidPgnException extends RuntimeException {
    InvalidPgnException(String message) {
      super(message);
    }
  }

  @FunctionalInterface
  public interface GameInitListener {
    void onInit(Map<String, String> headers, String initialFen, int initialEvalWhiteCp, int totalPlies);
  }

  public record GameReport(
      Map<String, String> headers,
      String initialFen,
      int initialEvalWhiteCp,
      List<MoveFacts> plies,
      long elapsedMs) {}

  public GameReport analyse(String pgnText, int depth) throws Exception {
    return analyse(pgnText, depth, null, null);
  }

  /**
   * @param onPly called once per analysed ply. Throwing from it ABORTS the
   *     analysis, which is how a disconnected client stops work that nobody is
   *     waiting for any more.
   */
  public GameReport analyse(
      String pgnText, int depth, GameInitListener onInit, Consumer<MoveFacts> onPly)
      throws Exception {
    long t0 = System.nanoTime();

    Game game = parse(pgnText);
    MoveList moves = game.getHalfMoves();
    String[] sans = moves.toSanArray();

    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("white", game.getWhitePlayer().getName());
    headers.put("black", game.getBlackPlayer().getName());
    headers.put("result", game.getResult().getDescription());

    // A PGN may start from a set-up position ([FEN] tag). Replaying its moves
    // from the standard start silently produces a confident analysis of a
    // different game. getStartFen() is the [FEN] tag, or the standard start.
    Board board = new Board();
    board.loadFromFen(moves.getStartFen());
    String initialFen = board.getFen();

    List<MoveFacts> out = new ArrayList<>();
    List<String> history = new ArrayList<>(); // UCI moves played so far, for the engine

    Evaluation before = evaluate(initialFen, history, depth);
    int initialEvalWhiteCp = before.white(board.getSideToMove() == Side.WHITE);
    if (onInit != null) onInit.onInit(headers, initialFen, initialEvalWhiteCp, moves.size());

    for (int i = 0; i < moves.size(); i++) {
      Move move = moves.get(i);
      boolean whiteToMove = board.getSideToMove() == Side.WHITE;
      String fenBefore = board.getFen();
      String uciPlayed = move.toString(); // e.g. "f6d7"
      String bestUci = before.bestMove();
      // Lines are converted to SAN HERE, against the position they belong to.
      // Everything downstream -- the prompt and the verifier's allowed set --
      // then speaks one notation. Mixing UCI facts with SAN prose is what makes
      // a faithfulness check unable to tell a citation from a hallucination.
      String bestSan = toSan(fenBefore, bestUci).stream().findFirst().orElse(bestUci);
      List<String> bestLine = toSan(fenBefore, before.pv());
      // Phase belongs to the position the move was PLAYED in.
      MoveFacts.GamePhase phase = phaseOf(board);

      board.doMove(move);
      history.add(uciPlayed);
      String fenAfter = board.getFen();
      Evaluation after = evaluate(initialFen, history, depth);

      int beforeW = before.white(whiteToMove);
      int afterW;
      int loss;
      Severity sev;
      if (board.isMated()) {
        // The move that delivers mate is by definition not a mistake, and the
        // engine's score of a mated position is meaningless. Stalemate is NOT
        // special-cased: it scores 0 like any draw, so stalemating away a won
        // position is reported for what it is.
        afterW = whiteToMove ? Evaluation.MATE_BASE : -Evaluation.MATE_BASE;
        loss = 0;
        sev = Severity.BEST;
      } else {
        afterW = after.white(!whiteToMove); // side to move has flipped
        // Asymmetric on purpose: both operands are in White's frame, and a bad
        // BLACK move RAISES the White-frame eval. See AGENTS.md §5.3.
        loss = whiteToMove ? (beforeW - afterW) : (afterW - beforeW);
        // Mate distances from the MOVER's point of view. "before" already is
        // (the mover is to move there); "after" is the opponent's, so it flips.
        Integer moverMateBefore = before.mateIn();
        Integer moverMateAfter = after.mateIn() == null ? null : -after.mateIn();
        sev = Severity.classify(loss, uciPlayed.equals(bestUci), moverMateBefore, moverMateAfter);
      }

      // The detector replays the engine's refutation, so it gets the raw UCI line.
      Set<Motif> found =
          sev.worthCoaching() ? motifs.detect(fenBefore, fenAfter, uciPlayed, after.pv()) : Set.of();

      MoveFacts fact =
          new MoveFacts(
              i + 1,
              whiteToMove ? "White" : "Black",
              sans[i],
              uciPlayed,
              fenBefore,
              fenAfter,
              beforeW,
              afterW,
              loss,
              sev,
              bestUci,
              bestSan,
              bestLine,
              toSan(fenAfter, after.pv()),
              found,
              phase,
              after.terminal());
      out.add(fact);
      if (onPly != null) onPly.accept(fact);
      before = after;
    }

    return new GameReport(
        headers, initialFen, initialEvalWhiteCp, out, (System.nanoTime() - t0) / 1_000_000);
  }

  /**
   * Pasted text to a chesslib Game, entirely in memory. chesslib 1.3.3 is
   * picky in two ways that real pastes trip over:
   *
   * 1. It needs [Event], [White] and [Black] tags, with White/Black AFTER
   *    Event (a second [Event] starts a new game). A later tag overrides an
   *    earlier one, so defaults go right after the user's own [Event].
   * 2. Without a result token at the end it silently drops every move.
   */
  static Game parse(String pgnText) {
    String text = pgnText.trim();
    String players = "[White \"?\"]\n[Black \"?\"]\n";
    int event = text.indexOf("[Event ");
    if (event < 0) {
      // Bare movetext also needs the blank line that ends a tag section.
      text = "[Event \"?\"]\n" + players + (text.startsWith("[") ? "" : "\n") + text;
    } else {
      int lineEnd = text.indexOf('\n', event) + 1;
      text = text.substring(0, lineEnd) + players + text.substring(lineEnd);
    }
    if (!text.matches("(?s).*(\\*|1-0|0-1|1/2-1/2)$")) text += " *";

    PgnHolder holder = new PgnHolder(null);
    try {
      holder.loadPgn(text); // also replays the moves, so bad SAN fails here
    } catch (Exception e) {
      // chesslib's message can be an internal NPE; never show it to the user.
      throw new InvalidPgnException("Invalid PGN: the moves could not be read");
    }
    if (holder.getGames().isEmpty()) throw new InvalidPgnException("No game found in the PGN");
    return holder.getGames().get(0);
  }

  private Evaluation evaluate(String startFen, List<String> history, int depth) throws Exception {
    String key = startFen + "|" + String.join(" ", history) + "|" + depth;
    Evaluation cached = cache.get(key);
    if (cached != null) return cached;
    List<String> movesUci = List.copyOf(history);
    Evaluation e =
        pool.withEngine(en -> en.analyse(startFen, movesUci, depth, Duration.ofSeconds(30)));
    cache.put(key, e);
    return e;
  }

  /** Space-separated UCI moves played from fen, as SAN ("e2e4 e7e5" -> [e4, e5]). */
  static List<String> toSan(String fen, String uciMoves) {
    if (uciMoves == null || uciMoves.isBlank() || "(none)".equals(uciMoves)) return List.of();
    try {
      MoveList line = new MoveList(fen);
      line.loadFromText(uciMoves);
      return List.of(line.toSanArray());
    } catch (RuntimeException e) {
      return List.of(); // an unreplayable line is dropped, never guessed at
    }
  }

  private static MoveFacts.GamePhase phaseOf(Board board) {
    int pieces = Long.bitCount(board.getBitboard());
    if (pieces <= 12) return MoveFacts.GamePhase.ENDGAME;
    if (board.getMoveCounter() <= 20) return MoveFacts.GamePhase.OPENING;
    return MoveFacts.GamePhase.MIDDLEGAME;
  }
}
