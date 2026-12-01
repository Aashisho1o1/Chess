package com.aashish.coach;

import com.aashish.coach.analysis.Motif;
import com.aashish.coach.analysis.MotifDetector;
import com.github.bhlangonijr.chesslib.Board;
import com.github.bhlangonijr.chesslib.move.Move;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * These exist because LOSES_CASTLING shipped wrong in three separate ways and
 * nothing in the suite could see it. Every castling case below failed before the fix.
 */
class MotifDetectorTest {

  private static final String BOTH_SIDES_FULL_RIGHTS =
      "r3k2r/pppppppp/8/8/8/8/PPPPPPPP/R3K2R w KQkq - 0 1";

  private MotifDetector detector;

  @BeforeEach
  void setUp() {
    detector = new MotifDetector();
  }

  /** Play one UCI move from a FEN and return the resulting FEN. */
  private static String after(String fen, String uci) {
    Board b = new Board();
    b.loadFromFen(fen);
    for (Move m : b.legalMoves()) {
      if (m.toString().equals(uci)) {
        b.doMove(m);
        return b.getFen();
      }
    }
    throw new IllegalArgumentException(uci + " is not legal in " + fen);
  }

  private Set<Motif> detect(String fen, String uci) {
    return detector.detect(fen, after(fen, uci), uci, "");
  }

  @Test
  void castlingDoesNotCountAsLosingCastling() {
    // Counting "sides that still hold some right" makes O-O itself look like a
    // loss, so the single best developing move in chess gets a fault badge.
    assertFalse(detect(BOTH_SIDES_FULL_RIGHTS, "e1g1").contains(Motif.LOSES_CASTLING));
    assertFalse(detect(BOTH_SIDES_FULL_RIGHTS, "e1c1").contains(Motif.LOSES_CASTLING));
  }

  @Test
  void losingOneWingIsDetected() {
    // Ra1-b1 gives up queenside castling while kingside survives. A per-side
    // "has any right at all" count cannot see this.
    assertTrue(detect(BOTH_SIDES_FULL_RIGHTS, "a1b1").contains(Motif.LOSES_CASTLING));
    assertTrue(detect(BOTH_SIDES_FULL_RIGHTS, "h1g1").contains(Motif.LOSES_CASTLING));
  }

  @Test
  void kingMoveLosesBothWings() {
    assertTrue(detect(BOTH_SIDES_FULL_RIGHTS, "e1d1").contains(Motif.LOSES_CASTLING));
  }

  @Test
  void opponentLosingARightIsNotTheMoversFault() {
    // Bxh8 takes the rook Black needed for kingside castling. White's own king
    // and both rooks are untouched, so White has lost nothing -- but summing
    // the right counts across BOTH sides pins Black's loss on White's move.
    // The capturer is a bishop on purpose: Rxh8 would move White's own h1 rook
    // and genuinely forfeit White's kingside right.
    String blackKingsideOnly = "r3k2r/8/8/8/8/8/1B6/R3K2R w KQk - 0 1";
    assertFalse(detect(blackKingsideOnly, "b2h8").contains(Motif.LOSES_CASTLING));
  }

  @Test
  void movingYourOwnCastlingRookStillCounts() {
    // The mirror of the case above: Rxh8 is both a capture and the loss of
    // White's own kingside right, and the right one must still be reported.
    String blackKingsideOnly = "r3k2r/8/8/8/8/8/8/R3K2R w KQk - 0 1";
    assertTrue(detect(blackKingsideOnly, "h1h8").contains(Motif.LOSES_CASTLING));
  }

  @Test
  void quietMoveLosesNothing() {
    assertFalse(detect(BOTH_SIDES_FULL_RIGHTS, "b2b3").contains(Motif.LOSES_CASTLING));
  }

  @Test
  void castlingRightsAreCheckedWithoutAnEngineLine() {
    // The board-only motif must not be gated behind a principal variation.
    Set<Motif> found =
        detector.detect(
            BOTH_SIDES_FULL_RIGHTS, after(BOTH_SIDES_FULL_RIGHTS, "a1b1"), "a1b1", null);
    assertTrue(found.contains(Motif.LOSES_CASTLING));
  }

  @Test
  void backRankMateIsAttributedToTheMatedKingsRank() {
    // Black's knight wanders off; White's refutation is Ra8#, with the black
    // king shut in by its own pawns on its own back rank.
    String fenBefore = "6k1/5ppp/8/8/8/8/8/Rn5K b - - 0 1";
    String uci = "b1c3";
    Set<Motif> found = detector.detect(fenBefore, after(fenBefore, uci), uci, "a1a8");
    assertTrue(found.contains(Motif.BACK_RANK), "expected BACK_RANK, got " + found);
  }

  @Test
  void hangingPieceIsProvenByTheRefutation() {
    // Black plays Ne5xd3??, and the d3 knight is simply taken by the c2 pawn.
    String fenBefore = "4k3/8/8/4n3/8/3B4/2P5/4K3 b - - 0 1";
    String uci = "e5d3";
    Set<Motif> found = detector.detect(fenBefore, after(fenBefore, uci), uci, "c2d3");
    assertTrue(found.contains(Motif.HANGING_PIECE), "expected HANGING_PIECE, got " + found);
  }

  @Test
  void forkIsProvenByTheRefutation() {
    // Black plays a quiet pawn move; White's refutation Nc7+ hits king and rook.
    String fenBefore = "r3k3/7p/8/1N6/8/8/8/4K3 b - - 0 1";
    String uci = "h7h6";
    Set<Motif> found = detector.detect(fenBefore, after(fenBefore, uci), uci, "b5c7");
    assertTrue(found.contains(Motif.FORK), "expected FORK, got " + found);
  }
}
