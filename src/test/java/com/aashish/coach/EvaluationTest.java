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
    Severity s = Severity.classify(99034, false, false, true);
    assertEquals(Severity.ALLOWS_MATE, s);
    assertNotEquals(Severity.BLUNDER, s);
  }

  @Test
  void renderShowsMateAsMate() {
    assertEquals("#2", Evaluation.render(Evaluation.MATE_BASE - 200));
    assertEquals("+1.50", Evaluation.render(150));
    assertEquals("-0.75", Evaluation.render(-75));
  }

  @Test
  void severityBandsAreCalibrated() {
    assertEquals(Severity.MISTAKE, Severity.classify(187, false, false, false));
    assertEquals(Severity.BLUNDER, Severity.classify(350, false, false, false));
    assertEquals(Severity.INACCURACY, Severity.classify(65, false, false, false));
    assertEquals(Severity.IMPRECISE, Severity.classify(25, false, false, false));
    assertEquals(Severity.GOOD, Severity.classify(10, false, false, false));
    assertEquals(Severity.BEST, Severity.classify(0, true, false, false));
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
