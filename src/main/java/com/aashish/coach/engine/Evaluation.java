package com.aashish.coach.engine;

/**
 * One engine evaluation of one position.
 *
 * THREE RULES, each of which cost me a bug:
 *
 * 1. cp and mateIn are mutually exclusive. UCI emits EITHER "score cp N"
 *    OR "score mate N". Exactly one field is non-null, ever.
 * 2. Scores are ALWAYS relative to the side to move. Normalize once, at the
 *    edge, with white(). Never compare two raw scores from different plies.
 * 3. terminal means the engine replied "bestmove (none)" -- there are no legal
 *    moves, the game is over, and the score field is meaningless.
 */
public record Evaluation(
    Integer cp,
    Integer mateIn,
    String bestMove,
    String pv,
    int depth,
    boolean terminal) {

  public static final int MATE_BASE = 100_000;

  /** Project cp and mate onto one axis so they can be compared. */
  public int comparable() {
    if (mateIn != null) {
      // Closer mates are worth more. Sign carries who is delivering it.
      return mateIn > 0 ? MATE_BASE - mateIn * 100 : -MATE_BASE - mateIn * 100;
    }
    return cp == null ? 0 : cp;
  }

  /** Normalize to White's point of view. Do this once, never twice. */
  public int white(boolean whiteToMove) {
    return whiteToMove ? comparable() : -comparable();
  }

  public boolean isMate() {
    return mateIn != null;
  }

  /** "+1.35", "#3", "#-2" */
  public static String render(int whiteCp) {
    if (Math.abs(whiteCp) >= 50_000) {
      int m = Math.max(1, (MATE_BASE - Math.abs(whiteCp)) / 100);
      return (whiteCp > 0 ? "#" : "#-") + m;
    }
    return String.format("%+.2f", whiteCp / 100.0);
  }
}
