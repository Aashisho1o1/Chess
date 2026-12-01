package com.aashish.coach.coach;

import com.aashish.coach.analysis.Motif;
import com.aashish.coach.analysis.MoveFacts;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.regex.*;

/**
 * The faithfulness gate. Same idea as the CGU advising chatbot: generated text
 * is read back against the source of truth before a human ever sees it.
 *
 * Three checks, in order of how badly they burn trust when they fail.
 *
 * THE CHECK MUST BE EXACT. A substring test ("is this token contained in any
 * known move?") passes almost everything -- the UCI move e2e4 contains "e4",
 * "2e4", "e2" -- so the gate reports success while letting invented moves
 * through. It also rejects honest text, because a model writing SAN can never
 * be a substring of a UCI line. Both failure modes have the same root cause:
 * comparing two notations. MoveFacts now carries its principal variation in
 * SAN, so everything here compares like with like.
 */
@Component
public class CoachVerifier {

  public sealed interface Verdict permits Passed, Rejected {}

  public record Passed() implements Verdict {}

  public record Rejected(String reason) implements Verdict {}

  // SAN-ish move tokens: Nf3, exd5, O-O, e8=Q. Castling is accepted with zeros
  // as well as letters, because models write it both ways.
  private static final Pattern MOVE_TOKEN =
      Pattern.compile("\\b([0O]-[0O](?:-[0O])?|[KQRBN]?[a-h]?[1-8]?x?[a-h][1-8](?:=[QRBN])?)\\b");

  private static final Pattern SQUARE = Pattern.compile("[a-h][1-8]");

  private static final Pattern IMPROVEMENT =
      Pattern.compile(
          "(?i)\\b(improves|strengthens|gains? (?:an? )?advantage|is stronger|wins material for"
              + " you|good move|excellent)\\b");

  public Verdict verify(String coaching, MoveFacts facts) {
    if (coaching == null || coaching.isBlank()) return new Rejected("empty response");

    // 1. Every move and square cited must appear in the established facts.
    Set<String> allowed = allowedTokens(facts);
    for (String move : movesIn(coaching)) {
      if (!allowed.contains(move)) return new Rejected("cited a move not in the engine line: " + move);
    }

    // 2. The direction of the claim must match the arithmetic. Praise is only
    // allowed in a sentence that names the engine's move and NOT the move
    // played: "Qb4+ is stronger" is true on a measured loss. Moves are compared
    // as whole tokens -- "Re4".contains("e4") must not count as citing e4. A
    // sentence naming both moves is ambiguous, so it fails closed.
    if (facts.lossCp() > 0) {
      String best = normalize(facts.engineBestSan());
      String played = normalize(facts.sanPlayed());
      for (String sentence : coaching.split("(?<=[.!?])\\s+")) {
        if (!IMPROVEMENT.matcher(sentence).find()) continue;
        List<String> cited = movesIn(sentence);
        if (!cited.contains(best) || cited.contains(played))
          return new Rejected(
              "claims the move helped; engine measured a loss of " + facts.lossCp() + "cp");
      }
    }

    // 3. Named motifs must have been detected, not imagined.
    String lower = coaching.toLowerCase(Locale.ROOT);
    for (Motif candidate : Motif.values()) {
      String word = candidate.name().toLowerCase(Locale.ROOT).replace('_', ' ');
      if (lower.contains(word) && !facts.motifs().contains(candidate))
        return new Rejected("claimed motif " + candidate + " that was not detected");
    }

    return new Passed();
  }

  /** Every move token in the text, normalized. */
  private static List<String> movesIn(String text) {
    List<String> moves = new ArrayList<>();
    Matcher m = MOVE_TOKEN.matcher(text);
    while (m.find()) moves.add(normalize(m.group(1)));
    return moves;
  }

  /**
   * Every move the engine established, plus the individual squares those moves
   * touch -- so "the b4 square" passes when Qb4 is in the line, and invents
   * nothing when it is not.
   */
  private static Set<String> allowedTokens(MoveFacts facts) {
    Set<String> allowed = new HashSet<>();
    List<String> sources = new ArrayList<>(facts.principalVariation());
    sources.addAll(facts.refutation());
    sources.add(facts.engineBestSan());
    sources.add(facts.engineBestUci());
    sources.add(facts.sanPlayed());
    sources.add(facts.uciPlayed());

    for (String source : sources) {
      if (source == null || source.isBlank()) continue;
      String token = normalize(source);
      allowed.add(token);
      Matcher sq = SQUARE.matcher(token);
      while (sq.find()) allowed.add(sq.group());
    }
    return allowed;
  }

  /** Drop check/mate/annotation suffixes and spell castling with letters. */
  private static String normalize(String token) {
    if (token == null) return "";
    String t = token.trim().replaceAll("[+#!?]+$", "");
    if (t.startsWith("0-0") || t.startsWith("O-O")) t = t.replace('0', 'O');
    return t;
  }
}
