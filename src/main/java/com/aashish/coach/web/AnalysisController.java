package com.aashish.coach.web;

import com.aashish.coach.analysis.*;
import com.aashish.coach.coach.CoachService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;

@RestController
@RequestMapping("/api/v1")
public class AnalysisController {

  private final PgnAnalysisService analysis;
  private final CoachService coach;

  public AnalysisController(PgnAnalysisService analysis, CoachService coach) {
    this.analysis = analysis;
    this.coach = coach;
  }

  public record AnalyseRequest(
      @NotBlank @Size(max = 100_000) String pgn,
      @Min(8) @Max(22) Integer depth,
      @Min(400) @Max(3000) Integer rating,
      Boolean coaching) {}

  public record CoachingDto(
      String text,
      boolean verified,
      String practiceUrl,
      List<String> motifs) {}

  public record PlyDto(
      int ply,
      String mover,
      String san,
      String uci,
      String fenAfter,
      int evalAfterWhiteCp,
      String evalAfterRender,
      String bestSan,
      String bestUci,
      List<String> principalVariation,
      int lossCp,
      String severity,
      boolean terminal,
      CoachingDto coaching) {}

  public record BlunderDto(
      int ply,
      String mover,
      String movePlayed,
      String evalBefore,
      String evalAfter,
      int lossCp,
      String severity,
      String bestMove,
      List<String> motifs,
      String coachExplanation,
      boolean coachVerified,
      String practiceResource,
      String fenBefore) {}

  public record AnalyseResponse(
      Map<String, String> gameMetadata,
      int plyCount,
      long elapsedMs,
      int cacheHits,
      String initialFen,
      int initialEvalWhiteCp,
      List<PlyDto> plies,
      List<BlunderDto> blunders) {}

  private PlyDto makePly0(String initialFen, int initialEvalWhiteCp) {
    return new PlyDto(
        0,
        null,
        null,
        null,
        initialFen,
        initialEvalWhiteCp,
        com.aashish.coach.engine.Evaluation.render(initialEvalWhiteCp),
        null,
        null,
        List.of(),
        0,
        "BEST",
        false,
        null);
  }

  private PlyDto mapToPlyDto(MoveFacts f, boolean wantCoaching, int rating) {
    CoachingDto coachingDto = null;
    if (f.severity().worthCoaching()) {
      CoachService.Coaching c =
          wantCoaching
              ? coach.explain(f, rating)
              : new CoachService.Coaching(null, false, null);
      coachingDto =
          new CoachingDto(
              c.text(),
              c.verified(),
              c.practiceUrl(),
              f.motifs().stream().map(Enum::name).toList());
    }
    return new PlyDto(
        f.ply(),
        f.mover(),
        f.sanPlayed(),
        f.uciPlayed(),
        f.fenAfter(),
        f.evalAfterWhiteCp(),
        com.aashish.coach.engine.Evaluation.render(f.evalAfterWhiteCp()),
        f.engineBestSan(),
        f.engineBestUci(),
        f.principalVariation(),
        f.lossCp(),
        f.severity().name(),
        f.terminal(),
        coachingDto);
  }

  @PostMapping("/analyse")
  public AnalyseResponse analyse(@Valid @RequestBody AnalyseRequest req) throws Exception {
    int depth = req.depth() == null ? 16 : req.depth();
    int rating = req.rating() == null ? 1200 : req.rating();
    boolean wantCoaching = req.coaching() == null || req.coaching();

    var report = analysis.analyse(req.pgn(), depth);

    List<PlyDto> plies = new ArrayList<>();
    plies.add(makePly0(report.initialFen(), report.initialEvalWhiteCp()));
    for (MoveFacts f : report.plies()) {
      plies.add(mapToPlyDto(f, wantCoaching, rating));
    }

    List<BlunderDto> blunders =
        report.coachable().stream()
            .map(
                f -> {
                  CoachService.Coaching c =
                      wantCoaching
                          ? coach.explain(f, rating)
                          : new CoachService.Coaching(null, false, null);
                  return new BlunderDto(
                      f.ply(),
                      f.mover(),
                      f.sanPlayed(),
                      com.aashish.coach.engine.Evaluation.render(f.evalBeforeWhiteCp()),
                      com.aashish.coach.engine.Evaluation.render(f.evalAfterWhiteCp()),
                      f.lossCp(),
                      f.severity().name(),
                      f.engineBestSan(),
                      f.motifs().stream().map(Enum::name).toList(),
                      c.text(),
                      c.verified(),
                      c.practiceUrl(),
                      f.fenBefore());
                })
            .toList();

    return new AnalyseResponse(
        report.headers(),
        report.plies().size(),
        report.elapsedMs(),
        report.cacheHits(),
        report.initialFen(),
        report.initialEvalWhiteCp(),
        plies,
        blunders);
  }

  @GetMapping(value = "/analyse/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public SseEmitter streamAnalyse(
      @RequestParam @NotBlank String pgn,
      @RequestParam(required = false, defaultValue = "12") @Min(8) @Max(22) Integer depth,
      @RequestParam(required = false, defaultValue = "1200") @Min(400) @Max(3000) Integer rating,
      @RequestParam(required = false, defaultValue = "true") Boolean coaching) {
    int d = depth == null ? 12 : depth;
    int r = rating == null ? 1200 : rating;
    boolean wantCoaching = coaching == null || coaching;

    SseEmitter emitter = new SseEmitter(180_000L);
    java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean(false);

    emitter.onCompletion(() -> closed.set(true));
    emitter.onTimeout(() -> closed.set(true));
    emitter.onError(e -> closed.set(true));

    CompletableFuture.runAsync(() -> {
      try {
        analysis.analyse(
            pgn,
            d,
            (headers, initialFen, initialEvalWhiteCp, totalPlies) -> {
              if (closed.get()) return;
              try {
                Map<String, Object> initPayload = new LinkedHashMap<>();
                initPayload.put("headers", headers);
                initPayload.put("initialFen", initialFen);
                initPayload.put("initialEvalWhiteCp", initialEvalWhiteCp);
                initPayload.put("initialEvalRender", com.aashish.coach.engine.Evaluation.render(initialEvalWhiteCp));
                initPayload.put("totalPlies", totalPlies);
                initPayload.put("ply0", makePly0(initialFen, initialEvalWhiteCp));
                emitter.send(SseEmitter.event().name("init").data(initPayload));
              } catch (Exception e) {
                closed.set(true);
              }
            },
            (facts, currentPly, totalPlies) -> {
              if (closed.get()) return;
              try {
                PlyDto dto = mapToPlyDto(facts, wantCoaching, r);
                emitter.send(SseEmitter.event().name("ply").data(dto));
              } catch (Exception e) {
                closed.set(true);
              }
            });

        if (!closed.get()) {
          emitter.send(SseEmitter.event().name("complete").data(Map.of("status", "DONE")));
          emitter.complete();
        }
      } catch (Exception e) {
        if (!closed.get()) {
          try {
            emitter.send(SseEmitter.event().name("error").data(Map.of("message", e.getMessage() == null ? "Analysis error" : e.getMessage())));
            emitter.complete();
          } catch (Exception ignored) {}
        }
      }
    });
    return emitter;
  }

  public record ApiError(String code, String message) {
    public static ApiError of(String code, String message) {
      return new ApiError(code, message);
    }
  }

  @ExceptionHandler(IllegalArgumentException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  public ApiError handleIllegalArgument(IllegalArgumentException e) {
    return ApiError.of("INVALID_PGN", e.getMessage());
  }

  @ExceptionHandler(org.springframework.web.bind.MethodArgumentNotValidException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  public ApiError handleValidation(org.springframework.web.bind.MethodArgumentNotValidException e) {
    return ApiError.of("INVALID_ARGUMENT", "Invalid request parameters: " + e.getMessage());
  }

  @ExceptionHandler(TimeoutException.class)
  @ResponseStatus(HttpStatus.GATEWAY_TIMEOUT)
  public ApiError handleTimeout(TimeoutException e) {
    return ApiError.of("ENGINE_TIMEOUT", "Engine analysis timed out: " + e.getMessage());
  }

  @ExceptionHandler(IOException.class)
  @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
  public ApiError handleIo(IOException e) {
    return ApiError.of("ENGINE_UNAVAILABLE", "Engine communication failed: " + e.getMessage());
  }

  @ExceptionHandler(Exception.class)
  @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
  public ApiError handleGeneric(Exception e) {
    return ApiError.of("INTERNAL_ERROR", e.getMessage() == null ? "Unknown server error" : e.getMessage());
  }
}
