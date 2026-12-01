package com.aashish.coach.coach;

import com.aashish.coach.analysis.MoveFacts;
import dev.langchain4j.model.anthropic.AnthropicChatModel;
import dev.langchain4j.model.chat.ChatLanguageModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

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

  private final ChatLanguageModel model; // null without an API key: templates only
  private final CoachVerifier verifier;

  public CoachService(
      @Value("${anthropic.api-key:}") String apiKey,
      @Value("${anthropic.model:claude-sonnet-4-5}") String modelName,
      CoachVerifier verifier) {
    this.verifier = verifier;
    this.model =
        apiKey.isBlank()
            ? null
            : AnthropicChatModel.builder()
                .apiKey(apiKey)
                .modelName(modelName)
                .temperature(0.3) // low: this is explanation, not creative writing
                .maxTokens(300)
                // Without this a hung call holds the request thread, and with it
                // an engine's worth of analysis, for the client's whole patience.
                .timeout(Duration.ofSeconds(30))
                .build();
  }

  public record Coaching(String text, boolean verified, String practiceUrl) {}

  public Coaching explain(MoveFacts f, int playerRating) {
    String practiceUrl =
        f.motifs().stream()
            .findFirst()
            .map(m -> "https://lichess.org/training/" + m.trainingSlug())
            .orElse("https://lichess.org/training/mix");

    if (model == null) return new Coaching(template(f), false, practiceUrl);

    String raw;
    try {
      raw = model.generate(buildPrompt(f, playerRating));
    } catch (Exception e) {
      log.warn("coaching model call failed for ply {}: {}", f.ply(), e.toString());
      return new Coaching(template(f), false, practiceUrl);
    }
    if (verifier.verify(raw, f) instanceof CoachVerifier.Rejected r) {
      log.info("coaching rejected for ply {} ({}): {}", f.ply(), f.sanPlayed(), r.reason());
      return new Coaching(template(f), false, practiceUrl);
    }
    return new Coaching(raw.trim(), true, practiceUrl);
  }

  private static String buildPrompt(MoveFacts f, int rating) {
    return """
        You are explaining one chess move to a player rated %d.
        These facts are established by a chess engine. You may not contradict them
        and you may not add facts of your own.

        move played: %s
        engine prefers: %s
        evaluation swing: %s
        classification: %s
        engine's best line, starting with its preferred move (SAN): %s
        opponent's best reply line after the move played (SAN): %s
        tactical motifs detected: %s
        game phase: %s

        Write at most three sentences explaining what the move played allows and
        why the engine prefers its move. Refer only to moves and motifs listed
        above. Do not invent a tactic, a piece, or a square that is not in the
        facts. If the facts are not sufficient to explain the reason, say so
        plainly instead of guessing.

        Be encouraging but do not soften the assessment. This player wants to
        improve, not be comforted.
        """
        .formatted(
            rating,
            f.sanPlayed(),
            f.engineBestSan(),
            describeSwing(f.lossCp()),
            f.severity(),
            firstMoves(f.principalVariation(), 6),
            firstMoves(f.refutation(), 6),
            f.motifs().isEmpty() ? "none detected" : motifNames(f),
            f.phase());
  }

  /**
   * A mate score is a distance to mate, not a quantity of material. Dividing it
   * by 100 tells the model "996.33 pawns against the player", and a model handed
   * a nonsense number writes nonsense around it.
   */
  private static String describeSwing(int lossCp) {
    if (Math.abs(lossCp) >= 50_000) return "a forced mate enters the position";
    return String.format(Locale.ROOT, "%.2f pawns against the player", lossCp / 100.0);
  }

  /** The fallback. Correct by construction, dull by design. */
  private static String template(MoveFacts f) {
    String sev =
        switch (f.severity()) {
          case ALLOWS_MATE -> "allows a forced mate";
          case MISSED_MATE -> "misses a forced mate";
          case BLUNDER -> "loses material or position decisively";
          case MISTAKE -> "gives up a significant advantage";
          default -> "is not the strongest move";
        };
    String text = f.sanPlayed() + " " + sev + ". The engine prefers " + f.engineBestSan();
    if (!f.principalVariation().isEmpty()) {
      text += ", with the line " + firstMoves(f.principalVariation(), 4);
    }
    text += ".";
    if (!f.refutation().isEmpty()) {
      text += " The strongest reply to " + f.sanPlayed() + " is " + f.refutation().get(0) + ".";
    }
    if (!f.motifs().isEmpty()) text += " Motifs: " + motifNames(f) + ".";
    return text;
  }

  private static String firstMoves(List<String> line, int n) {
    return String.join(" ", line.subList(0, Math.min(n, line.size())));
  }

  /** HANGING_PIECE -> "hanging piece" */
  private static String motifNames(MoveFacts f) {
    return f.motifs().stream()
        .map(m -> m.name().toLowerCase(Locale.ROOT).replace('_', ' '))
        .collect(Collectors.joining(", "));
  }
}
