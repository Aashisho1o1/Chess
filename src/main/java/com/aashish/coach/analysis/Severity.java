package com.aashish.coach.analysis;

/**
 * Classification bands in centipawn loss. Deliberately finer-grained than a
 * single "blunder over 200cp" rule: a 150cp mistake is the most instructive
 * band for an improving player, and a flat threshold throws those away.
 *
 * ALLOWS_MATE and MISSED_MATE are separate because "you lost 99034 centipawns"
 * is a meaningless sentence to show a human. The right message is
 * "this allows mate in 2".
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

  public static Severity classify(
      int lossCp, boolean playedEngineMove, boolean wasMate, boolean nowMate) {
    if (nowMate && !wasMate && lossCp > 0) return ALLOWS_MATE;
    if (wasMate && !nowMate) return MISSED_MATE;
    if (playedEngineMove) return BEST;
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
