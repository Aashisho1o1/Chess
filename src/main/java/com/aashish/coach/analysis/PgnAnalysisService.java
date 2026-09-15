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
import java.util.concurrent.ConcurrentHashMap;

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

  private final EnginePool pool;
  private final MotifDetector motifs;

  /** Analysis is deterministic: same FEN, same depth, same answer, forever. */
  private final Map<String, Evaluation> cache = new ConcurrentHashMap<>();

  public PgnAnalysisService(EnginePool pool, MotifDetector motifs) {
    this.pool = pool;
    this.motifs = motifs;
  }

  @FunctionalInterface
  public interface GameInitListener {
    void onInit(Map<String, String> headers, String initialFen, int initialEvalWhiteCp, int totalPlies);
  }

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

    String content = pgnText.trim();
    if (!content.contains("[")) {
      content = "[Event \"Casual Game\"]\n[White \"?\"]\n[Black \"?\"]\n[Result \"*\"]\n\n" + content;
    }
    if (!content.endsWith("*") && !content.endsWith("1-0") && !content.endsWith("0-1") && !content.endsWith("1/2-1/2")) {
      content = content + " *";
    }

    // chesslib's PgnHolder reads from a file, so write the pasted text to a temp file.
    Path tmp = Files.createTempFile("game", ".pgn");
    Files.writeString(tmp, content);
    PgnHolder holder = new PgnHolder(tmp.toString());
    try {
      holder.loadPgn();
    } catch (Exception e) {
      Files.deleteIfExists(tmp);
      throw new IllegalArgumentException("Invalid PGN: " + e.getMessage());
    }
    Files.deleteIfExists(tmp);

    if (holder.getGames().isEmpty())
      throw new IllegalArgumentException("no game found in PGN");

    Game game = holder.getGames().get(0);
    game.loadMoveText();
    MoveList moves = game.getHalfMoves();

    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("white", game.getWhitePlayer() == null ? "?" : game.getWhitePlayer().getName());
    headers.put("black", game.getBlackPlayer() == null ? "?" : game.getBlackPlayer().getName());
    headers.put("result", String.valueOf(game.getResult()));

    Board board = new Board();
    String initialFen = board.getFen();
    List<MoveFacts> out = new ArrayList<>();
    int[] hits = {0};

    Evaluation before = evaluate(initialFen, depth, hits);
    int initialEvalWhiteCp = before.white(true);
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
      String pvBefore = before.pv();

      board.doMove(move);
      String fenAfter = board.getFen();
      Evaluation after = evaluate(fenAfter, depth, hits);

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
                phaseOf(board),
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

      Severity sev =
          Severity.classify(
              loss,
              uciPlayed.equals(bestUci),
              before.isMate(),
              after.isMate());

      Set<Motif> found =
          sev.worthCoaching()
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
              Arrays.asList(pvBefore.split("\\s+")),
              found,
              phaseOf(board),
              false);
      out.add(fact);
      if (onPly != null) {
        onPly.accept(fact, ply, moves.size());
      }

      before = after;
    }

    return new GameReport(headers, initialFen, initialEvalWhiteCp, out, hits[0], (System.nanoTime() - t0) / 1_000_000);
  }

  private Evaluation evaluate(String fen, int depth, int[] hits) throws Exception {
    String key = fen + "|" + depth;
    Evaluation cached = cache.get(key);
    if (cached != null) {
      hits[0]++;
      return cached;
    }
    Evaluation e = pool.withEngine(en -> en.analyse(fen, depth, Duration.ofSeconds(30)));
    cache.put(key, e);
    return e;
  }

  private static String moveToSan(Board board, Move move) {
    MoveList one = new MoveList(board.getFen());
    one.add(move);
    String san = one.toSanArray().length > 0 ? one.toSanArray()[0] : move.toString();
    return san;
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

  private static MoveFacts.GamePhase phaseOf(Board board) {
    int pieces = Long.bitCount(board.getBitboard());
    if (pieces <= 12) return MoveFacts.GamePhase.ENDGAME;
    if (board.getMoveCounter() <= 20) return MoveFacts.GamePhase.OPENING;
    return MoveFacts.GamePhase.MIDDLEGAME;
  }
}
