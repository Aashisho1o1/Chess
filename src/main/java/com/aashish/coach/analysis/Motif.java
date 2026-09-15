package com.aashish.coach.analysis;

/**
 * Tactical motifs detected deterministically by MotifDetector.
 * Each motif maps to a Lichess puzzle theme slug for practice.
 */
public enum Motif {
  HANGING_PIECE("hangingPiece"),
  FORK("fork"),
  BACK_RANK("backRankMate"),
  LOSES_CASTLING("castling");

  private final String trainingSlug;

  Motif(String trainingSlug) {
    this.trainingSlug = trainingSlug;
  }

  public String trainingSlug() {
    return trainingSlug;
  }
}
