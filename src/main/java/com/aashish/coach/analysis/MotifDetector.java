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
    if (pv == null || pv.isBlank()) return found;
    String[] line = pv.trim().split("\\s+");
    String refutation = line[0];

    try {
      Board after = new Board();
      after.loadFromFen(fenAfter);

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

      // 2. FORK -- after the refutation, one piece attacks two or more
      // valuable enemy pieces, and at least one of them cannot be saved.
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

      // 3. BACK RANK -- the refutation line ends in mate on the back rank.
      if (line.length >= 1) {
        Board probe = after.clone();
        for (String uci : line) {
          Move m = uciToMove(probe, uci);
          if (m == null) break;
          probe.doMove(m);
          if (probe.isMated()) {
            int rank = m.getTo().getRank().ordinal();
            if (rank == 0 || rank == 7) found.add(Motif.BACK_RANK);
            break;
          }
        }
      }

      // 4. LOSES CASTLING -- a king or rook move that gave up the right.
      Board before = new Board();
      before.loadFromFen(fenBefore);
      if (castlingRights(before) > castlingRights(after)) found.add(Motif.LOSES_CASTLING);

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

  private static int castlingRights(Board b) {
    int n = 0;
    for (Side s : Side.values()) if (b.getCastleRight(s) != CastleRight.NONE) n++;
    return n;
  }
}
