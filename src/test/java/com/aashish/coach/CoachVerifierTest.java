package com.aashish.coach;

import com.aashish.coach.analysis.Motif;
import com.aashish.coach.analysis.MoveFacts;
import com.aashish.coach.analysis.Severity;
import com.aashish.coach.coach.CoachVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CoachVerifierTest {

  private CoachVerifier verifier;
  private MoveFacts sampleFacts;

  @BeforeEach
  void setUp() {
    verifier = new CoachVerifier();
    sampleFacts =
        new MoveFacts(
            20,
            "Black",
            "cxb5",
            "c6b5",
            "r3kb1r/p2nqppp/5n2/1B2p1B1/4P3/1Q6/PPP2PPP/R3K2R b KQkq - 0 11",
            "r3kb1r/p2nqppp/5n2/1b2p1B1/4P3/1Q6/PPP2PPP/R3K2R w KQkq - 0 12",
            316,
            503,
            187,
            Severity.MISTAKE,
            "e7b4",
            "Qb4+",
            List.of("Qb4+", "Nc3", "Qxb3", "axb3"),
            List.of("Bxb5+"),
            Set.of(Motif.HANGING_PIECE),
            MoveFacts.GamePhase.MIDDLEGAME,
            false);
  }

  @Test
  void validExplanationPassesVerification() {
    String text = "Recapturing cxb5 loses tempo. Qb4+ forces Nc3, defending your position.";
    CoachVerifier.Verdict verdict = verifier.verify(text, sampleFacts);
    assertInstanceOf(CoachVerifier.Passed.class, verdict);
  }

  @Test
  void citingHallucinatedMoveIsRejected() {
    String text = "You should have played Nd5 instead.";
    CoachVerifier.Verdict verdict = verifier.verify(text, sampleFacts);
    assertInstanceOf(CoachVerifier.Rejected.class, verdict);
    assertTrue(((CoachVerifier.Rejected) verdict).reason().contains("cited a move not in the engine line"));
  }

  @Test
  void claimingAdvantageOnLossIsRejected() {
    String text = "Playing cxb5 improves your position and wins material.";
    CoachVerifier.Verdict verdict = verifier.verify(text, sampleFacts);
    assertInstanceOf(CoachVerifier.Rejected.class, verdict);
    assertTrue(((CoachVerifier.Rejected) verdict).reason().contains("claims the move helped"));
  }

  @Test
  void praisingTheEnginesOwnMoveIsNotAContradiction() {
    // "Qb4+ is stronger" is TRUE on a 187cp loss. A whole-text keyword scan
    // rejects it and throws away correct coaching.
    String text = "cxb5 drops the initiative. Qb4+ is stronger, meeting Nc3 with Qxb3.";
    assertInstanceOf(CoachVerifier.Passed.class, verifier.verify(text, sampleFacts));
  }

  @Test
  void aSquareNotInTheEngineLineIsRejected() {
    // Substring matching passed almost anything: the UCI move e7b4 "contains"
    // b4, 7b4, e7 -- so invented squares read as cited facts.
    String text = "The knight belongs on f5 here.";
    assertInstanceOf(CoachVerifier.Rejected.class, verifier.verify(text, sampleFacts));
  }

  @Test
  void squaresThatAreInTheEngineLineAreAccepted() {
    String text = "Qb4+ hits b3 first, and after Nc3 the b3 square collapses.";
    assertInstanceOf(CoachVerifier.Passed.class, verifier.verify(text, sampleFacts));
  }

  @Test
  void checkSuffixesDoNotBreakMatching() {
    String text = "Qb4 was available, as was Qxb3.";
    assertInstanceOf(CoachVerifier.Passed.class, verifier.verify(text, sampleFacts));
  }

  @Test
  void claimingUndetectedMotifIsRejected() {
    String text = "This move falls for a fork by White.";
    CoachVerifier.Verdict verdict = verifier.verify(text, sampleFacts);
    assertInstanceOf(CoachVerifier.Rejected.class, verdict);
    assertTrue(((CoachVerifier.Rejected) verdict).reason().contains("claimed motif FORK that was not detected"));
  }

  /** Facts that differ only in the two moves the praise check compares. */
  private static MoveFacts lossWith(String played, String best) {
    return new MoveFacts(
        20, "White", played, "", "", "", 0, -187, 187, Severity.MISTAKE, "", best,
        List.of(best), List.of(), Set.of(), MoveFacts.GamePhase.MIDDLEGAME, false);
  }

  @Test
  void aMoveThatMerelyContainsTheBestMoveIsNotIt() {
    // "Re4".contains("e4") is true; as whole tokens they are different moves.
    assertInstanceOf(CoachVerifier.Rejected.class, verifier.verify("Re4 is a good move.", lossWith("Re4", "e4")));
  }

  @Test
  void praiseInASentenceNamingBothMovesIsRejected() {
    String text = "cxb5 is a good move, but Qb4+ is stronger.";
    assertInstanceOf(CoachVerifier.Rejected.class, verifier.verify(text, sampleFacts));
  }

  @Test
  void castlingWrittenWithZerosStillCountsAsTheEngineMove() {
    assertInstanceOf(CoachVerifier.Passed.class, verifier.verify("0-0 is stronger.", lossWith("h3", "O-O")));
  }

  @Test
  void theRefutationMayBeCited() {
    String text = "After cxb5 the reply Bxb5+ wins back the pawn with check.";
    assertInstanceOf(CoachVerifier.Passed.class, verifier.verify(text, sampleFacts));
  }
}
