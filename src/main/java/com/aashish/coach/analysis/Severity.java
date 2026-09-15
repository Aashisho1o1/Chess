package com.aashish.coach.analysis;

/**
 * Classification bands in centipawn loss. Deliberately finer-grained than a
 * single "blunder over 200cp" rule: a 150cp mistake is the most instructive
 * band for an improving player, and a flat threshold throws those away.
 *
 * ALLOWS_MATE and MISSED_MATE are separate because "you lost 99034 centipawns"
 * is a meaningless sentence to show a human. The right message is
 * "this allows mate in 2".
 *
 * THE RULE THAT COSTS YOU IF YOU FORGET IT: a mate score is a DISTANCE, not a
 * quantity of material. The moment a mate score is on the board -- in either
 * direction, before or after -- the centipawn delta stops meaning anything and
 * must not be run through the bands below.
 */
public enum Severity {
  BEST,
  GOOD,
  IMPRECISE,
  INACCURACY,
  MISTAKE,
  BLUNDER,
  ALLOWS_MATE,
  MISSED_MATE;

  /**
   * @param lossCp centipawn loss, already measured against the player who moved
   * @param playedEngineMove whether the player played the engine's first choice
   * @param moverMateBefore signed mate distance in the position BEFORE the move,
   *     from the MOVER's point of view: positive = the mover delivers mate,
   *     negative = the mover is being mated, null = no mate score.
   * @param moverMateAfter the same, for the position AFTER the move. The caller
   *     MUST flip the sign of the raw UCI value: after the move the side to move
   *     is the opponent, so the engine reports from the opponent's point of view.
   */
  public static Severity classify(
      int lossCp, boolean playedEngineMove, Integer moverMateBefore, Integer moverMateAfter) {

    // The engine's own first choice is never a mistake. This is checked BEFORE
    // the mate branches on purpose: in a lost position every legal move allows
    // mate, and labelling the best available defence ALLOWS_MATE would send it
    // to the coaching layer as though the player had erred.
    if (playedEngineMove) return BEST;

    boolean hadMate = moverMateBefore != null && moverMateBefore > 0;
    boolean wasBeingMated = moverMateBefore != null && moverMateBefore < 0;
    boolean keepsMate = moverMateAfter != null && moverMateAfter > 0;
    boolean nowGetsMated = moverMateAfter != null && moverMateAfter < 0;

    // Walked into a forced mate that was not already unavoidable.
    if (nowGetsMated && !wasBeingMated) return ALLOWS_MATE;
    // Threw away a forced mate that was on the board.
    if (hadMate && !keepsMate) return MISSED_MATE;

    // Any remaining position carrying a mate score on either side: escaping a
    // mate, creating one, shortening or lengthening one. The cp delta here is
    // mate-distance arithmetic near +/-100000 -- banding it reports "mate in 2
    // became mate in 5" as a 300cp BLUNDER. Report no error instead.
    if (moverMateBefore != null || moverMateAfter != null) return GOOD;

    if (lossCp >= 300) return BLUNDER;
    if (lossCp >= 150) return MISTAKE;
    if (lossCp >= 50) return INACCURACY;
    if (lossCp >= 20) return IMPRECISE;
    return GOOD;
  }

  /** Only these reach the coaching model. Everything else is noise. */
  public boolean worthCoaching() {
    return this == MISTAKE || this == BLUNDER || this == ALLOWS_MATE || this == MISSED_MATE;
  }

  public String glyph() {
    return switch (this) {
      case BEST -> "!";
      case INACCURACY -> "?!";
      case MISTAKE -> "?";
      case BLUNDER, ALLOWS_MATE -> "??";
      case MISSED_MATE -> "?!";
      default -> "";
    };
  }
}
