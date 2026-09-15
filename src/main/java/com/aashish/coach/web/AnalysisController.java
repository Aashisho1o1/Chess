package com.aashish.coach.web;

import com.aashish.coach.analysis.*;
import com.aashish.coach.coach.CoachService;
import jakarta.annotation.PreDestroy;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * NOTE ON @Validated: without it, the jakarta.validation annotations on
 * @RequestParam arguments below are decoration. Spring only enforces parameter
 * constraints on a bean that is proxied for method validation, which is what
 * this annotation asks for. Un-enforced, "depth" was free to arrive as 99 --
 * eighty positions of exponential search, from an unauthenticated GET.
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

  /**
   * @param plyCount the number of MOVES analysed. The plies list carries one
   *     more element than this, because plies[0] is the starting position.
   */
  public record AnalyseResponse(
      Map<String, String> gameMetadata,
      int plyCount,
      long elapsedMs,
      int cacheHits,
      String initialFen,
      int initialEvalWhiteCp,
      List<PlyDto> plies,
      List<BlunderDto> blunders) {}

  private record PendingAnalysis(
      String pgn, int depth, int rating, boolean coaching, long createdAt) {}

  /** Thrown from a ply callback when the client has gone. Aborts the analysis. */
  private static final class ClientGoneException extends RuntimeException {
    ClientGoneException() {
      super("client disconnected");
    }
  }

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

    if (!capacity.tryAcquire()) throw new CapacityExceededException();
    try {
      var report = analysis.analyse(req.pgn(), depth);

      List<PlyDto> plies = new ArrayList<>();
      plies.add(makePly0(report.initialFen(), report.initialEvalWhiteCp()));

      // Coach EACH ply at most once and reuse the result for the blunder list.
      // Building blunders from report.coachable() independently called the model
      // a second time for every coachable move: double the bill, double the
      // latency, and two different explanations of the same move in one payload.
      Map<Integer, CoachingDto> coachingByPly = new HashMap<>();
      for (MoveFacts f : report.plies()) {
        PlyDto dto = mapToPlyDto(f, wantCoaching, rating);
        plies.add(dto);
        if (dto.coaching() != null) coachingByPly.put(f.ply(), dto.coaching());
      }

      List<BlunderDto> blunders =
          report.coachable().stream()
              .map(
                  f -> {
                    CoachingDto c = coachingByPly.get(f.ply());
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
                        c == null ? null : c.text(),
                        c != null && c.verified(),
                        c == null ? null : c.practiceUrl(),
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

  @GetMapping(value = "/analyse/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public SseEmitter streamAnalyse(
      @RequestParam(required = false) String session,
      @RequestParam(required = false) @Size(max = 8_000) String pgn,
      @RequestParam(required = false, defaultValue = "12") @Min(8) @Max(22) Integer depth,
      @RequestParam(required = false, defaultValue = "1200") @Min(400) @Max(3000) Integer rating,
      @RequestParam(required = false, defaultValue = "true") Boolean coaching) {

    String text;
    int d, r;
    boolean wantCoaching;

    PendingAnalysis pending = session == null ? null : sessions.remove(session);
    if (pending != null) {
      if (System.currentTimeMillis() - pending.createdAt() > SESSION_TTL_MS)
        throw new InvalidSessionException("analysis session expired, submit the PGN again");
      text = pending.pgn();
      d = pending.depth();
      r = pending.rating();
      wantCoaching = pending.coaching();
    } else if (session != null) {
      throw new InvalidSessionException("unknown or already-consumed analysis session");
    } else {
      if (pgn == null || pgn.isBlank())
        throw new InvalidSessionException("provide either a session id or a pgn parameter");
      text = pgn;
      d = depth == null ? 12 : depth;
      r = rating == null ? 1200 : rating;
      wantCoaching = coaching == null || coaching;
    }

    SseEmitter emitter = new SseEmitter(180_000L);
    AtomicBoolean closed = new AtomicBoolean(false);

    emitter.onCompletion(() -> closed.set(true));
    emitter.onTimeout(() -> closed.set(true));
    emitter.onError(e -> closed.set(true));

    if (!capacity.tryAcquire()) {
      sendQuietly(emitter, "error", Map.of("message", "Server is at analysis capacity, retry shortly"));
      emitter.complete();
      return emitter;
    }

    streamExecutor.execute(() -> {
      try {
        analysis.analyse(
            text,
            d,
            (headers, initialFen, initialEvalWhiteCp, totalPlies) -> {
              if (closed.get()) throw new ClientGoneException();
              Map<String, Object> initPayload = new LinkedHashMap<>();
              initPayload.put("headers", headers);
              initPayload.put("initialFen", initialFen);
              initPayload.put("initialEvalWhiteCp", initialEvalWhiteCp);
              initPayload.put("initialEvalRender", com.aashish.coach.engine.Evaluation.render(initialEvalWhiteCp));
              initPayload.put("totalPlies", totalPlies);
              initPayload.put("ply0", makePly0(initialFen, initialEvalWhiteCp));
              send(emitter, "init", initPayload);
            },
            (facts, currentPly, totalPlies) -> {
              // Throwing here ABORTS the analysis. Merely skipping the send let
              // a closed browser tab keep an engine busy for the rest of the
              // game -- every remaining ply searched for nobody.
              if (closed.get()) throw new ClientGoneException();
              send(emitter, "ply", mapToPlyDto(facts, wantCoaching, r));
            });

        if (!closed.get()) {
          send(emitter, "complete", Map.of("status", "DONE"));
          emitter.complete();
        }
      } catch (ClientGoneException abort) {
        log.debug("analysis aborted: client disconnected");
      } catch (Exception e) {
        log.warn("streaming analysis failed", e);
        if (!closed.get()) {
          sendQuietly(
              emitter,
              "error",
              Map.of("message", e.getMessage() == null ? "Analysis error" : e.getMessage()));
          emitter.complete();
        }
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

  private static void sendQuietly(SseEmitter emitter, String name, Object payload) {
    try {
      emitter.send(SseEmitter.event().name(name).data(payload));
    } catch (Exception ignored) {
      // Nothing left to tell.
    }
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
    // Just the offending fields. The default message embeds the whole binding
    // result, including the controller's own method signature.
    String detail =
        e.getBindingResult().getFieldErrors().stream()
            .map(f -> f.getField() + " " + f.getDefaultMessage())
            .reduce((a, b) -> a + "; " + b)
            .orElse("invalid request body");
    return ApiError.of("INVALID_ARGUMENT", detail);
  }

  /**
   * A body Jackson cannot parse is the caller's mistake, not the server's.
   * Uncaught it lands on the catch-all below and reports 500.
   */
  @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  public ApiError handleUnreadableBody(
      org.springframework.http.converter.HttpMessageNotReadableException e) {
    return ApiError.of("INVALID_BODY", "Request body could not be parsed as JSON");
  }

  @ExceptionHandler(InvalidSessionException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  public ApiError handleInvalidSession(InvalidSessionException e) {
    return ApiError.of("INVALID_SESSION", e.getMessage());
  }

  /** @Validated reports @RequestParam violations through this, not the above. */
  @ExceptionHandler(jakarta.validation.ConstraintViolationException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  public ApiError handleConstraintViolation(jakarta.validation.ConstraintViolationException e) {
    return ApiError.of("INVALID_ARGUMENT", "Invalid request parameters: " + e.getMessage());
  }

  @ExceptionHandler(CapacityExceededException.class)
  @ResponseStatus(HttpStatus.TOO_MANY_REQUESTS)
  public ApiError handleCapacity(CapacityExceededException e) {
    return ApiError.of("AT_CAPACITY", e.getMessage());
  }

  @ExceptionHandler(TimeoutException.class)
  @ResponseStatus(HttpStatus.GATEWAY_TIMEOUT)
  public ApiError handleTimeout(TimeoutException e) {
    return ApiError.of("ENGINE_TIMEOUT", "Engine analysis timed out");
  }

  @ExceptionHandler(IOException.class)
  @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
  public ApiError handleIo(IOException e) {
    log.error("engine communication failed", e);
    return ApiError.of("ENGINE_UNAVAILABLE", "Engine communication failed");
  }

  /**
   * The message of an arbitrary internal exception is not a thing to hand a
   * client; it names classes, paths and sometimes credentials. Log it, return
   * an id-free constant.
   */
  @ExceptionHandler(Exception.class)
  @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
  public ApiError handleGeneric(Exception e) {
    log.error("unhandled error serving analysis request", e);
    return ApiError.of("INTERNAL_ERROR", "Internal server error");
  }
}
