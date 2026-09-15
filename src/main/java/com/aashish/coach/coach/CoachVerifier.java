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
 */
@Component
public class CoachVerifier {

  public sealed interface Verdict permits Passed, Rejected {}

  public record Passed() implements Verdict {}

  public record Rejected(String reason) implements Verdict {}

  // SAN-ish move tokens: Nf3, exd5, O-O, Qxh7+, e8=Q#
  private static final Pattern MOVE_TOKEN =
      Pattern.compile("\\b(O-O(?:-O)?|[KQRBN]?[a-h]?[1-8]?x?[a-h][1-8](?:=[QRBN])?[+#]?)\\b");

  private static final Pattern IMPROVEMENT =
      Pattern.compile(
          "(?i)\\b(improves|strengthens|gains? (?:an? )?advantage|is stronger|wins material for"
              + " you|good move|excellent)\\b");

  public Verdict verify(String coaching, MoveFacts facts) {
    if (coaching == null || coaching.isBlank()) return new Rejected("empty response");

    // 1. Every move cited must exist in the established facts.
    Set<String> allowed = new HashSet<>(facts.principalVariation());
    allowed.add(facts.engineBestSan());
    allowed.add(facts.engineBestUci());
    allowed.add(facts.sanPlayed());
    allowed.add(facts.uciPlayed());

    Matcher m = MOVE_TOKEN.matcher(coaching);
    while (m.find()) {
      String tok = m.group(1);
      if (tok.length() < 2) continue;
      boolean known =
          allowed.stream()
              .anyMatch(
                  a ->
                      a != null
                          && (a.equalsIgnoreCase(tok)
                              || a.toLowerCase().contains(tok.toLowerCase())));
      if (!known) return new Rejected("cited a move not in the engine line: " + tok);
    }

    // 2. The direction of the claim must match the arithmetic.
    if (facts.lossCp() > 0 && IMPROVEMENT.matcher(coaching).find())
      return new Rejected(
          "claims the move helped; engine measured a loss of " + facts.lossCp() + "cp");

    // 3. Named motifs must have been detected, not imagined.
    for (Motif candidate : Motif.values()) {
      String word = candidate.name().toLowerCase().replace('_', ' ');
      if (coaching.toLowerCase().contains(word) && !facts.motifs().contains(candidate))
        return new Rejected("claimed motif " + candidate + " that was not detected");
    }

    return new Passed();
  }
}
