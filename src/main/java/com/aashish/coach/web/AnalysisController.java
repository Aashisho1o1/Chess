package com.aashish.coach.web;

import com.aashish.coach.analysis.MoveFacts;
import com.aashish.coach.analysis.PgnAnalysisService;
import com.aashish.coach.analysis.PgnAnalysisService.InvalidPgnException;
import com.aashish.coach.coach.CoachService;
import com.aashish.coach.engine.Evaluation;
import jakarta.annotation.PreDestroy;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * REST + SSE endpoints.
 *
 * @Validated makes Spring report @RequestParam violations as
 * ConstraintViolationException, so they get the same {code, message} body as
 * every other 400 instead of Spring's default ProblemDetail.
 */
@RestController
@Validated
@RequestMapping("/api/v1")
public class AnalysisController {

  private static final Logger log = LoggerFactory.getLogger(AnalysisController.class);

  private static final long SESSION_TTL_MS = 5 * 60 * 1000L;
  private static final int MAX_SESSIONS = 100;

  private final PgnAnalysisService analysis;
  private final CoachService coach;

  /**
   * Analysis is minutes of blocking subprocess I/O. It must not run on the
   * common ForkJoinPool, which is sized for short CPU-bound work and shared
   * with every parallel stream in the JVM.
   */
  private final ExecutorService streamExecutor = Executors.newVirtualThreadPerTaskExecutor();

  /** Hard ceiling on concurrent analyses. The engine pool is a fixed resource. */
  private final Semaphore capacity;

  private final Map<String, PendingAnalysis> sessions = new ConcurrentHashMap<>();

  public AnalysisController(
      PgnAnalysisService analysis,
      CoachService coach,
      @Value("${engine.max-concurrent-analyses:4}") int maxConcurrent) {
    this.analysis = analysis;
    this.coach = coach;
    this.capacity = new Semaphore(Math.max(1, maxConcurrent));
  }

  @PreDestroy
  public void shutdown() {
    streamExecutor.shutdownNow();
  }

  public record AnalyseRequest(
      @NotBlank @Size(max = 100_000) String pgn,
      @Min(8) @Max(22) Integer depth,
      @Min(400) @Max(3000) Integer rating,
      Boolean coaching) {}

  /** One board position. plies[0] is the start; plies[n] is the position after move n. */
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
      List<String> motifs,
      CoachService.Coaching coaching) {} // null unless the move was coached

  public record AnalyseResponse(
      Map<String, String> gameMetadata, long elapsedMs, List<PlyDto> plies) {}

  private record PendingAnalysis(
      String pgn, int depth, int rating, boolean coaching, long createdAt) {}

  /** Thrown from a ply callback when the client has gone. Aborts the analysis. */
  private static final class ClientGoneException extends RuntimeException {}

  /** A streaming handle that is unknown, already consumed, or past its TTL. */
  static final class InvalidSessionException extends RuntimeException {
    InvalidSessionException(String message) {
      super(message);
    }
  }

  static final class CapacityExceededException extends RuntimeException {
    CapacityExceededException() {
      super("server is at analysis capacity, retry shortly");
    }
  }

  private static PlyDto startPly(String fen, int evalWhiteCp) {
    return new PlyDto(
        0, null, null, null, fen, evalWhiteCp, Evaluation.render(evalWhiteCp),
        null, null, List.of(), 0, "BEST", false, List.of(), null);
  }

  private PlyDto toPlyDto(MoveFacts f, boolean wantCoaching, int rating) {
    // Each ply is coached at most once, here: a model call costs money and
    // latency, and two calls on the same facts give two different texts.
    CoachService.Coaching coaching =
        wantCoaching && f.severity().worthCoaching() ? coach.explain(f, rating) : null;
    return new PlyDto(
        f.ply(),
        f.mover(),
        f.sanPlayed(),
        f.uciPlayed(),
        f.fenAfter(),
        f.evalAfterWhiteCp(),
        Evaluation.render(f.evalAfterWhiteCp()),
        f.engineBestSan(),
        f.engineBestUci(),
        f.principalVariation(),
        f.lossCp(),
        f.severity().name(),
        f.terminal(),
        f.motifs().stream().map(Enum::name).toList(),
        coaching);
  }

  @PostMapping("/analyse")
  public AnalyseResponse analyse(@Valid @RequestBody AnalyseRequest req) throws Exception {
    int depth = req.depth() == null ? 16 : req.depth();
    int rating = req.rating() == null ? 1200 : req.rating();
    boolean wantCoaching = req.coaching() == null || req.coaching();

    if (!capacity.tryAcquire()) throw new CapacityExceededException();
    try {
      var report = analysis.analyse(req.pgn(), depth);
      List<PlyDto> plies = new ArrayList<>();
      plies.add(startPly(report.initialFen(), report.initialEvalWhiteCp()));
      for (MoveFacts f : report.plies()) plies.add(toPlyDto(f, wantCoaching, rating));
      return new AnalyseResponse(report.headers(), report.elapsedMs(), plies);
    } finally {
      capacity.release();
    }
  }

  /**
   * Hand a PGN over by POST and get a one-shot id to stream with.
   *
   * EventSource can only issue a GET, and a PGN in a query string dies against
   * Tomcat's 8KB header limit long before the 100KB this API advertises. A real
   * annotated tournament game is comfortably over that.
   */
  @PostMapping("/analyse/session")
  public Map<String, String> createSession(@Valid @RequestBody AnalyseRequest req) {
    long now = System.currentTimeMillis();
    sessions.entrySet().removeIf(e -> now - e.getValue().createdAt() > SESSION_TTL_MS);
    if (sessions.size() >= MAX_SESSIONS) throw new CapacityExceededException();

    String id = UUID.randomUUID().toString();
    sessions.put(
        id,
        new PendingAnalysis(
            req.pgn(),
            req.depth() == null ? 14 : req.depth(),
            req.rating() == null ? 1200 : req.rating(),
            req.coaching() == null || req.coaching(),
            now));
    return Map.of("session", id);
  }

  /** SSE: init, ply x N, then complete or error. ?pgn= is the curl escape hatch. */
  @GetMapping(value = "/analyse/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public SseEmitter streamAnalyse(
      @RequestParam(required = false) String session,
      @RequestParam(required = false) @Size(max = 8_000) String pgn,
      @RequestParam(defaultValue = "12") @Min(8) @Max(22) int depth,
      @RequestParam(defaultValue = "1200") @Min(400) @Max(3000) int rating,
      @RequestParam(defaultValue = "true") boolean coaching) {

    PendingAnalysis job;
    if (session != null) {
      job = sessions.remove(session);
      if (job == null)
        throw new InvalidSessionException("unknown or already-consumed analysis session");
      if (System.currentTimeMillis() - job.createdAt() > SESSION_TTL_MS)
        throw new InvalidSessionException("analysis session expired, submit the PGN again");
    } else if (pgn != null && !pgn.isBlank()) {
      job = new PendingAnalysis(pgn, depth, rating, coaching, System.currentTimeMillis());
    } else {
      throw new InvalidSessionException("provide either a session id or a pgn parameter");
    }

    SseEmitter emitter = new SseEmitter(180_000L);
    AtomicBoolean closed = new AtomicBoolean(false);
    emitter.onCompletion(() -> closed.set(true));
    emitter.onTimeout(() -> closed.set(true));
    emitter.onError(e -> closed.set(true));

    if (!capacity.tryAcquire()) {
      sendError(emitter, "Server is at analysis capacity, retry shortly");
      return emitter;
    }

    streamExecutor.execute(() -> {
      try {
        analysis.analyse(
            job.pgn(),
            job.depth(),
            (headers, initialFen, initialEvalWhiteCp, totalPlies) -> {
              if (closed.get()) throw new ClientGoneException();
              send(emitter, "init", Map.of(
                  "headers", headers,
                  "totalPlies", totalPlies,
                  "ply0", startPly(initialFen, initialEvalWhiteCp)));
            },
            facts -> {
              // Throwing here ABORTS the analysis. Merely skipping the send let
              // a closed browser tab keep an engine busy for the rest of the
              // game -- every remaining ply searched for nobody.
              if (closed.get()) throw new ClientGoneException();
              send(emitter, "ply", toPlyDto(facts, job.coaching(), job.rating()));
            });
        if (!closed.get()) {
          send(emitter, "complete", Map.of("status", "DONE"));
          emitter.complete();
        }
      } catch (ClientGoneException abort) {
        log.debug("analysis aborted: client disconnected");
      } catch (InvalidPgnException e) {
        if (!closed.get()) sendError(emitter, e.getMessage());
      } catch (Exception e) {
        // Internal detail goes to the log, never to the client.
        log.warn("streaming analysis failed", e);
        if (!closed.get()) sendError(emitter, "Analysis failed, please retry");
      } finally {
        capacity.release();
      }
    });
    return emitter;
  }

  /** Send, converting an IO failure into the abort that it is. */
  private static void send(SseEmitter emitter, String name, Object payload) {
    try {
      emitter.send(SseEmitter.event().name(name).data(payload));
    } catch (IOException | IllegalStateException e) {
      throw new ClientGoneException();
    }
  }

  private static void sendError(SseEmitter emitter, String message) {
    try {
      emitter.send(SseEmitter.event().name("error").data(Map.of("message", message)));
    } catch (Exception ignored) {
      // Nothing left to tell.
    }
    emitter.complete();
  }

  // ---- Errors: client mistakes are 4xx with a stable code. Anything not listed
  // here falls through to Spring Boot, which returns 400/415/500 as appropriate
  // and never puts the exception message in the body.

  public record ApiError(String code, String message) {}

  @ExceptionHandler(InvalidPgnException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  public ApiError handleInvalidPgn(InvalidPgnException e) {
    return new ApiError("INVALID_PGN", e.getMessage());
  }

  @ExceptionHandler(MethodArgumentNotValidException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  public ApiError handleValidation(MethodArgumentNotValidException e) {
    // Just the offending fields. The default message embeds the whole binding
    // result, including the controller's own method signature.
    String detail =
        e.getBindingResult().getFieldErrors().stream()
            .map(f -> f.getField() + " " + f.getDefaultMessage())
            .reduce((a, b) -> a + "; " + b)
            .orElse("invalid request body");
    return new ApiError("INVALID_ARGUMENT", detail);
  }

  /**
   * Must stay: Spring matches a handler against an exception's CAUSE too, and
   * a JSON parse error is caused by an IOException -- without this handler,
   * handleIo below would report bad JSON as "engine unavailable".
   */
  @ExceptionHandler(HttpMessageNotReadableException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  public ApiError handleUnreadableBody(HttpMessageNotReadableException e) {
    return new ApiError("INVALID_BODY", "Request body could not be parsed as JSON");
  }

  @ExceptionHandler(InvalidSessionException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  public ApiError handleInvalidSession(InvalidSessionException e) {
    return new ApiError("INVALID_SESSION", e.getMessage());
  }

  @ExceptionHandler(ConstraintViolationException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  public ApiError handleConstraintViolation(ConstraintViolationException e) {
    return new ApiError("INVALID_ARGUMENT", "Invalid request parameters: " + e.getMessage());
  }

  @ExceptionHandler(CapacityExceededException.class)
  @ResponseStatus(HttpStatus.TOO_MANY_REQUESTS)
  public ApiError handleCapacity(CapacityExceededException e) {
    return new ApiError("AT_CAPACITY", e.getMessage());
  }

  @ExceptionHandler(TimeoutException.class)
  @ResponseStatus(HttpStatus.GATEWAY_TIMEOUT)
  public ApiError handleTimeout(TimeoutException e) {
    return new ApiError("ENGINE_TIMEOUT", "Engine analysis timed out");
  }

  @ExceptionHandler(IOException.class)
  @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
  public ApiError handleIo(IOException e) {
    log.error("engine communication failed", e);
    return new ApiError("ENGINE_UNAVAILABLE", "Engine communication failed");
  }
}
