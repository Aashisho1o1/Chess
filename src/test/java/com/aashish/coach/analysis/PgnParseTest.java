package com.aashish.coach.analysis;

import com.aashish.coach.analysis.PgnAnalysisService.InvalidPgnException;
import com.github.bhlangonijr.chesslib.game.Game;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Real pastes that chesslib rejects or silently empties unless parse() normalizes them. */
class PgnParseTest {

  private static int plies(String pgn) {
    return PgnAnalysisService.parse(pgn).getHalfMoves().size();
  }

  @Test
  void acceptsTheShapesPeoplePaste() {
    assertEquals(3, plies("1. e4 e5 2. Nf3")); // bare moves, no result token
    assertEquals(2, plies("1. e4 { [%clk 0:03:00] } e5 *")); // a '[' inside a comment
    assertEquals(2, plies("[White \"W\"]\n[Black \"B\"]\n\n1. e4 e5 *")); // no [Event]
    assertEquals(2, plies("[Site \"P\"]\n[Event \"E\"]\n[White \"W\"]\n\n1. e4 e5 1-0")); // no [Black]
    assertEquals(2, plies("[Event \"E\"]\n[White \"W\"]\n[Black \"B\"]\n\n1. e4 e5")); // no result
  }

  @Test
  void keepsRealHeadersAndSetUpPositions() {
    Game g = PgnAnalysisService.parse("[Event \"E\"]\n[White \"Morphy\"]\n[Black \"Karl\"]\n\n1. e4 1-0");
    assertEquals("Morphy", g.getWhitePlayer().getName());
    assertEquals("Karl", g.getBlackPlayer().getName());

    String fen = "7k/8/6K1/8/8/8/8/5Q2 w - - 0 1";
    Game setUp = PgnAnalysisService.parse("[SetUp \"1\"]\n[FEN \"" + fen + "\"]\n\n1. Qf7 1/2-1/2");
    assertEquals(fen, setUp.getHalfMoves().getStartFen());
  }

  @Test
  void badMovesAreAnInvalidPgnWithASafeMessage() {
    InvalidPgnException e =
        assertThrows(InvalidPgnException.class, () -> PgnAnalysisService.parse("1. e4 e9"));
    assertFalse(e.getMessage().contains("Exception"), e.getMessage());
  }

  @Test
  void uciLinesBecomeSan() {
    String start = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";
    assertEquals(List.of("e4", "e5", "Qh5"), PgnAnalysisService.toSan(start, "e2e4 e7e5 d1h5"));
    assertEquals(List.of(), PgnAnalysisService.toSan(start, "e2e4 e2e4")); // illegal: dropped
    assertEquals(List.of(), PgnAnalysisService.toSan(start, "(none)"));
  }
}
