package com.aashish.coach.analysis;

import com.github.bhlangonijr.chesslib.*;
import com.github.bhlangonijr.chesslib.move.Move;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.Set;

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
 * SECOND DESIGN NOTE: every motif is a statement about the MOVER. A detector
 * that fires on something the opponent did, or on a right the opponent lost,
 * attaches a false accusation to a move. Scope every check to the side that
 * actually moved.
 */
@Component
public class MotifDetector {

  /** @param pv the engine's refutation from fenAfter, as space-separated UCI moves */
  public Set<Motif> detect(String fenBefore, String fenAfter, String movePlayedUci, String pv) {
    Set<Motif> found = EnumSet.noneOf(Motif.class);
    try {
      Board before = board(fenBefore);
      Board after = board(fenAfter);

      // LOSES CASTLING -- board-only evidence, so it runs before the PV guard.
      // Castling itself spends the right rather than losing it, and only the
      // MOVER's rights count (an opponent losing theirs is not this move's
      // fault). Rights can only ever be lost, so "changed" means "lost a wing".
      Side mover = before.getSideToMove();
      if (!isCastleMove(before, movePlayedUci)
          && before.getCastleRight(mover) != after.getCastleRight(mover)) {
        found.add(Motif.LOSES_CASTLING);
      }

      // Everything below is proven by the engine's refutation line.
      if (pv == null || pv.isBlank()) return found;
      String[] line = pv.trim().split("\\s+");
      Move ref = uciToMove(after, line[0]);
      if (ref == null) return found;

      // HANGING PIECE -- the refutation is a capture and nothing can take back.
      Square target = ref.getTo();
      boolean capture = after.getPiece(target) != Piece.NONE;
      after.doMove(ref); // `after` now shows the position after the refutation
      if (capture && after.squareAttackedBy(target, after.getSideToMove()) == 0L) {
        found.add(Motif.HANGING_PIECE);
      }

      // FORK -- the refuting piece now attacks two or more non-pawn enemy
      // pieces. Whether both can be saved is not checked; the engine choosing
      // this line is the evidence that it wins something.
      Piece attacker = after.getPiece(target);
      int attacked = 0;
      for (Square sq : Square.values()) {
        if (sq == Square.NONE) continue;
        Piece p = after.getPiece(sq);
        if (p == Piece.NONE || p.getPieceType() == PieceType.PAWN) continue;
        if (p.getPieceSide() == attacker.getPieceSide()) continue;
        long attackers =
            after.squareAttackedByPieceType(sq, attacker.getPieceSide(), attacker.getPieceType());
        if ((attackers & target.getBitboard()) != 0L) attacked++;
      }
      if (attacked >= 2) found.add(Motif.FORK);

      // BACK RANK -- the refutation line mates the MOVER with their king still
      // on its own back rank. Only mates delivered by the refuting side count
      // (even indices), and the rank that matters is the MATED king's.
      Board probe = board(fenAfter);
      for (int i = 0; i < line.length; i++) {
        Move m = uciToMove(probe, line[i]);
        if (m == null) break;
        probe.doMove(m);
        if (probe.isMated()) {
          Side mated = probe.getSideToMove();
          Rank backRank = mated == Side.WHITE ? Rank.RANK_1 : Rank.RANK_8;
          if (i % 2 == 0 && probe.getKingSquare(mated).getRank() == backRank) {
            found.add(Motif.BACK_RANK);
          }
          break;
        }
      }
    } catch (Exception e) {
      // A detector that throws must never fail the analysis. Whatever was
      // proven before the throw is still true.
    }
    return found;
  }

  private static Board board(String fen) {
    Board b = new Board();
    b.loadFromFen(fen);
    return b;
  }

  private static Move uciToMove(Board b, String uci) {
    for (Move m : b.legalMoves()) if (m.toString().equals(uci)) return m;
    return null;
  }

  /** Castling is spending the right, not losing it. UCI encodes it as e1g1/e1c1. */
  private static boolean isCastleMove(Board before, String uci) {
    Square from = Square.fromValue(uci.substring(0, 2).toUpperCase());
    return before.getPiece(from).getPieceType() == PieceType.KING
        && Math.abs(uci.charAt(0) - uci.charAt(2)) > 1;
  }
}
