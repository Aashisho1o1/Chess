package com.aashish.coach.analysis;

import com.github.bhlangonijr.chesslib.*;
import com.github.bhlangonijr.chesslib.move.Move;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Detects tactical motifs DETERMINISTICALLY. The model never decides these.
 *
 * DESIGN NOTE, and it is the important one:
 * Naive static scanning ("a knight attacks two undefended pieces") produces
 * constant false positives, because it cannot tell an actual fork from a
 * harmless double attack the opponent simply answers. So the primary evidence
 * here is the ENGINE'S REFUTATION LINE, not the board alone: if the engine's
 * best reply captures a piece that the played move left hanging, that is a
 * hanging piece, proven by the engine rather than guessed from geometry.
 *
 * Static checks are used only as corroboration, never on their own.
 *
 * SECOND DESIGN NOTE: every motif is a statement about the MOVER. A detector
 * that fires on something the opponent did, or on a right the opponent lost,
 * attaches a false accusation to a move. Scope every check to the side that
 * actually moved.
 */
@Component
public class MotifDetector {

  public Set<Motif> detect(
      String fenBefore,
      String fenAfter,
      String movePlayedUci,
      String engineBestUci,
      String pv) {
    Set<Motif> found = EnumSet.noneOf(Motif.class);

    try {
      Board before = new Board();
      before.loadFromFen(fenBefore);
      Board after = new Board();
      after.loadFromFen(fenAfter);

      // 4. LOSES CASTLING -- board-only evidence, so it runs before the PV
      // guard below. Three things this must NOT do: fire on castling itself
      // (which spends the right rather than losing it), miss the loss of a
      // single wing, or blame the mover for a right the OPPONENT lost because
      // their rook was captured. Compare the mover's own two wings, by name.
      Side mover = before.getSideToMove();
      if (!isCastleMove(before, movePlayedUci)
          && lostAWing(before.getCastleRight(mover), after.getCastleRight(mover))) {
        found.add(Motif.LOSES_CASTLING);
      }

      // Everything below is proven by the engine's refutation line.
      if (pv == null || pv.isBlank()) return found;
      String[] line = pv.trim().split("\\s+");
      String refutation = line[0];

      // 1. HANGING PIECE -- the refutation is a capture and nothing recaptures.
      Move ref = uciToMove(after, refutation);
      if (ref != null && isCapture(after, ref)) {
        Square target = ref.getTo();
        Piece taken = after.getPiece(target);
        after.doMove(ref);
        boolean recaptured = after.squareAttackedBy(target, after.getSideToMove()) != 0L;
        if (!recaptured && taken != Piece.NONE) found.add(Motif.HANGING_PIECE);
        after.undoMove();
      }

      // 2. FORK -- after the refutation, the piece that just moved attacks two
      // or more non-pawn enemy pieces at once. This says nothing about whether
      // both can be saved; the engine's choice of this line is the evidence
      // that it is worth something.
      if (ref != null) {
        Board probe = after.clone();
        probe.doMove(ref);
        Square from = ref.getTo();
        Piece attacker = probe.getPiece(from);
        if (attacker != Piece.NONE) {
          int valuableTargets = 0;
          for (Square sq : Square.values()) {
            if (sq == Square.NONE) continue;
            Piece p = probe.getPiece(sq);
            if (p == Piece.NONE) continue;
            if (p.getPieceSide() == attacker.getPieceSide()) continue;
            if (value(p) < 300) continue; // ignore pawns
            if ((probe.squareAttackedByPieceType(
                        sq, attacker.getPieceSide(), attacker.getPieceType())
                    & (1L << from.ordinal()))
                != 0L) {
              valuableTargets++;
            }
          }
          if (valuableTargets >= 2) found.add(Motif.FORK);
        }
      }

      // 3. BACK RANK -- the refutation line mates the MOVER with their king
      // still on its own back rank. Two scoping rules: only mates delivered by
      // the refuting side count (even indices; odd plies are the mover mating
      // the opponent, which is not evidence against the mover), and the rank
      // that matters is the MATED KING's, not the mating move's destination.
      Board probe = after.clone();
      for (int i = 0; i < line.length; i++) {
        Move m = uciToMove(probe, line[i]);
        if (m == null) break;
        probe.doMove(m);
        if (probe.isMated()) {
          if (i % 2 == 0) {
            Side mated = probe.getSideToMove();
            Square kingSq = probe.getKingSquare(mated);
            int backRank = mated == Side.WHITE ? 0 : 7;
            if (kingSq != null
                && kingSq != Square.NONE
                && kingSq.getRank().ordinal() == backRank) {
              found.add(Motif.BACK_RANK);
            }
          }
          break;
        }
      }

    } catch (Exception e) {
      // A detector that throws must never fail the analysis. An empty set
      // means "no motif proven", which is an honest answer.
      return found;
    }
    return found;
  }

  private static Move uciToMove(Board b, String uci) {
    if (uci == null || uci.length() < 4) return null;
    for (Move m : b.legalMoves()) if (m.toString().equals(uci)) return m;
    return null;
  }

  private static boolean isCapture(Board b, Move m) {
    return b.getPiece(m.getTo()) != Piece.NONE;
  }

  /** Castling is spending the right, not losing it. UCI encodes it as e1g1/e1c1. */
  private static boolean isCastleMove(Board before, String uci) {
    if (uci == null || uci.length() < 4) return false;
    Square from = Square.fromValue(uci.substring(0, 2).toUpperCase(Locale.ROOT));
    if (from == null || from == Square.NONE) return false;
    Piece p = before.getPiece(from);
    if (p == Piece.NONE || p.getPieceType() != PieceType.KING) return false;
    return Math.abs(uci.charAt(0) - uci.charAt(2)) > 1;
  }

  private static boolean hasKingSide(CastleRight r) {
    return r == CastleRight.KING_SIDE || r == CastleRight.KING_AND_QUEEN_SIDE;
  }

  private static boolean hasQueenSide(CastleRight r) {
    return r == CastleRight.QUEEN_SIDE || r == CastleRight.KING_AND_QUEEN_SIDE;
  }

  /** True if either wing was available before the move and is gone after it. */
  private static boolean lostAWing(CastleRight before, CastleRight after) {
    return (hasKingSide(before) && !hasKingSide(after))
        || (hasQueenSide(before) && !hasQueenSide(after));
  }

  private static int value(Piece p) {
    return switch (p.getPieceType()) {
      case PAWN -> 100;
      case KNIGHT, BISHOP -> 300;
      case ROOK -> 500;
      case QUEEN -> 900;
      case KING -> 10000;
      default -> 0;
    };
  }
}
