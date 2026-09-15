package com.aashish.coach;

import com.aashish.coach.engine.Evaluation;
import com.aashish.coach.analysis.Severity;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * These tests exist because each one caught a real bug.
 * Write them first; they are fast and they pin down the two units problems.
 */
class EvaluationTest {

  @Test
  void mateAndCentipawnsAreNeverCompared() {
    Evaluation cp = new Evaluation(30, null, "e2e4", "", 16, false);
    Evaluation mate = new Evaluation(null, 1, "h5f7", "h5f7", 16, false);

    // A mate in 1 must dominate any centipawn score, in the right direction.
    assertTrue(mate.comparable() > 50_000);
    assertTrue(mate.comparable() - cp.comparable() > 90_000);
  }

  @Test
  void perspectiveFlipsWithSideToMove() {
    Evaluation e = new Evaluation(150, null, "e2e4", "", 16, false);
    assertEquals(150, e.white(true)); // white to move: +1.50 for white
    assertEquals(-150, e.white(false)); // black to move: +1.50 for BLACK
  }

  @Test
  void terminalPositionIsNotAnEvaluation() {
    Evaluation end = new Evaluation(null, null, "(none)", "", 0, true);
    assertTrue(end.terminal());
  }

  @Test
  void allowingMateIsNotJustABigNumber() {
    // No mate before; after the move the mover is mated in 2.
    Severity s = Severity.classify(99034, false, null, -2);
    assertEquals(Severity.ALLOWS_MATE, s);
    assertNotEquals(Severity.BLUNDER, s);
  }

  @Test
  void escapingAMateIsNotAMissedMate() {
    // The mover was being mated in 3 and found a move that survives at -6.00.
    // A sign-blind "wasMate && !nowMate" test calls this MISSED_MATE and sends
    // the best defensive move in the game to the coach as an error.
    assertEquals(Severity.GOOD, Severity.classify(-200, false, -3, null));
  }

  @Test
  void throwingAwayAMateIsAMissedMate() {
    assertEquals(Severity.MISSED_MATE, Severity.classify(500, false, 4, null));
  }

  @Test
  void aSlowerMateIsStillAMate() {
    // mate in 2 -> mate in 5 is a 300cp "loss" on the unified axis. Banding it
    // reports a forced win as a BLUNDER.
    Severity s = Severity.classify(300, false, 2, 5);
    assertEquals(Severity.GOOD, s);
    assertNotEquals(Severity.BLUNDER, s);
  }

  @Test
  void creatingAMateIsNotAnError() {
    assertEquals(Severity.GOOD, Severity.classify(-900, false, null, 3));
  }

  @Test
  void bestMoveInALostPositionIsNotBlamedForTheMate() {
    // Every legal move allows mate here. The engine's own choice is not an error.
    assertEquals(Severity.BEST, Severity.classify(0, true, null, -1));
  }

  @Test
  void stillBeingMatedIsNotANewBlunder() {
    assertEquals(Severity.GOOD, Severity.classify(100, false, -5, -3));
  }

  @Test
  void renderShowsMateAsMate() {
    assertEquals("#2", Evaluation.render(Evaluation.MATE_BASE - 200));
    assertEquals("+1.50", Evaluation.render(150));
    assertEquals("-0.75", Evaluation.render(-75));
  }

  @Test
  void severityBandsAreCalibrated() {
    assertEquals(Severity.MISTAKE, Severity.classify(187, false, null, null));
    assertEquals(Severity.BLUNDER, Severity.classify(350, false, null, null));
    assertEquals(Severity.INACCURACY, Severity.classify(65, false, null, null));
    assertEquals(Severity.IMPRECISE, Severity.classify(25, false, null, null));
    assertEquals(Severity.GOOD, Severity.classify(10, false, null, null));
    assertEquals(Severity.BEST, Severity.classify(0, true, null, null));
  }

  @Test
  void onlyMistakesAndWorseAreCoached() {
    assertTrue(Severity.MISTAKE.worthCoaching());
    assertTrue(Severity.BLUNDER.worthCoaching());
    assertTrue(Severity.ALLOWS_MATE.worthCoaching());
    assertTrue(Severity.MISSED_MATE.worthCoaching());
    assertFalse(Severity.INACCURACY.worthCoaching());
    assertFalse(Severity.IMPRECISE.worthCoaching());
    assertFalse(Severity.GOOD.worthCoaching());
    assertFalse(Severity.BEST.worthCoaching());
  }
}
