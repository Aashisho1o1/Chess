package com.aashish.coach.coach;

import com.aashish.coach.analysis.MoveFacts;
import com.aashish.coach.analysis.Motif;
import com.aashish.coach.analysis.Severity;
import dev.langchain4j.model.anthropic.AnthropicChatModel;
import dev.langchain4j.model.chat.ChatLanguageModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The coaching layer.
 *
 * ARCHITECTURE, stated once so it is not lost:
 * Stockfish decides WHAT IS TRUE. The model decides only HOW TO SAY IT.
 *
 * The model receives a closed set of established facts and is forbidden from
 * adding to them. Every output is then checked back against those facts, and
 * anything unsupported falls back to a deterministic template. A dull correct
 * explanation beats a fluent wrong one; a coach that lies once is worse than
 * no coach at all.
 */
@Service
public class CoachService {

  private static final Logger log = LoggerFactory.getLogger(CoachService.class);

  private final ChatLanguageModel model;
  private final CoachVerifier verifier;
  // One CoachService serves every request thread. Plain ints here are a data
  // race that silently undercounts the one number this layer exists to report.
  private final AtomicInteger generated = new AtomicInteger();
  private final AtomicInteger rejected = new AtomicInteger();

  public CoachService(
      @Value("${anthropic.api-key:}") String apiKey, CoachVerifier verifier) {
    if (apiKey != null && !apiKey.isBlank() && !apiKey.startsWith("${")) {
      this.model =
          AnthropicChatModel.builder()
              .apiKey(apiKey)
              .modelName("claude-sonnet-4-5")
              .temperature(0.3) // low: this is explanation, not creative writing
              .maxTokens(300)
              // Without this a hung call holds the request thread, and with it
              // an engine's worth of analysis, for the client's whole patience.
              .timeout(Duration.ofSeconds(30))
              .build();
    } else {
      this.model = null;
    }
    this.verifier = verifier;
  }

  public record Coaching(String text, boolean verified, String practiceUrl) {}

  public Coaching explain(MoveFacts f, int playerRating) {
    String practiceUrl =
        f.motifs().stream()
            .findFirst()
            .map(m -> "https://lichess.org/training/" + m.trainingSlug())
            .orElse("https://lichess.org/training/mix");

    if (model == null) {
      return new Coaching(template(f), false, practiceUrl);
    }

    String prompt = buildPrompt(f, playerRating);
    String raw;
    try {
      raw = model.generate(prompt);
      generated.incrementAndGet();
    } catch (Exception e) {
      log.warn("coaching model call failed for ply {}: {}", f.ply(), e.toString());
      return new Coaching(template(f), false, practiceUrl);
    }

    CoachVerifier.Verdict v = verifier.verify(raw, f);
    if (v instanceof CoachVerifier.Rejected r) {
      rejected.incrementAndGet();
      log.info("coaching rejected for ply {} ({}): {}", f.ply(), f.sanPlayed(), r.reason());
      return new Coaching(template(f), false, practiceUrl);
    }
    return new Coaching(raw.trim(), true, practiceUrl);
  }

  private String buildPrompt(MoveFacts f, int rating) {
    String motifList =
        f.motifs().isEmpty()
            ? "none detected"
            : String.join(", ", f.motifs().stream().map(Enum::name).toList());

    String line =
        String.join(
            " ",
            f.principalVariation().subList(0, Math.min(6, f.principalVariation().size())));

    return """
        You are explaining one chess move to a player rated %d.
        These facts are established by a chess engine. You may not contradict them
        and you may not add facts of your own.

        move played: %s
        engine prefers: %s
        evaluation swing: %s
        classification: %s
        forced continuation after the engine's move (SAN): %s
        tactical motifs detected: %s
        game phase: %s

        Write at most three sentences explaining why the engine prefers its move.
        Refer only to moves and motifs listed above. Do not invent a tactic, a
        piece, or a square that is not in the facts. If the facts are not sufficient
        to explain the reason, say so plainly instead of guessing.

        Be encouraging but do not soften the assessment. This player wants to
        improve, not be comforted.
        """
        .formatted(
            rating,
            f.sanPlayed(),
            f.engineBestSan(),
            describeSwing(f.lossCp()),
            f.severity(),
            line,
            motifList,
            f.phase());
  }

  /**
   * A mate score is a distance to mate, not a quantity of material. Dividing it
   * by 100 tells the model "996.33 pawns against the player", and a model handed
   * a nonsense number writes nonsense around it.
   */
  private static String describeSwing(int lossCp) {
    if (Math.abs(lossCp) >= 50_000) return "a forced mate enters the position";
    return String.format("%.2f pawns against the player", lossCp / 100.0);
  }

  /** The fallback. Correct by construction, dull by design. */
  private String template(MoveFacts f) {
    String sev =
        switch (f.severity()) {
          case ALLOWS_MATE -> "allows a forced mate";
          case MISSED_MATE -> "misses a forced mate";
          case BLUNDER -> "loses material or position decisively";
          case MISTAKE -> "gives up a significant advantage";
          default -> "is not the strongest move";
        };

    String motif =
        f.motifs().isEmpty()
            ? ""
            : " The engine's line involves a "
                + f.motifs().iterator().next().name().toLowerCase().replace('_', ' ')
                + ".";

    return "%s %s. The engine prefers %s, with the continuation %s.%s"
        .formatted(
            f.sanPlayed(),
            sev,
            f.engineBestSan(),
            String.join(
                " ",
                f.principalVariation().subList(0, Math.min(4, f.principalVariation().size()))),
            motif);
  }

  public double rejectionRate() {
    int total = generated.get();
    return total == 0 ? 0 : (double) rejected.get() / total;
  }

  public int generatedCount() {
    return generated.get();
  }

  public int rejectedCount() {
    return rejected.get();
  }
}
