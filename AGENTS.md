# AGENTS.md

Orientation for coding agents (Claude, Gemini, Codex, Cursor, …) working in this
repository. Read this before proposing changes.

If a home- or user-level instruction file describes a different project, **this
file wins for anything inside this repository.**

---

## 1. What this is

A chess analysis and coaching service. You paste a PGN; it replays the game
through Stockfish, classifies every move, and explains the bad ones.

**The one architectural rule, from which most of the code follows:**

> Stockfish decides what is **true**. The language model decides only how to
> **say** it.

The engine and the board produce a closed set of facts (`MoveFacts`). The model
is handed those facts and told to narrate them. Its output is then checked back
against the same facts, and anything unsupported is discarded in favour of a
deterministic template. A dull correct explanation beats a fluent wrong one.

Nothing in `MoveFacts` may ever originate from a language model. If you are
adding a field to it, the value must come from the engine or the board.

**Stack:** Java 21, Spring Boot 3.3.4, [chesslib 1.3.3] for board/PGN,
langchain4j + Anthropic for the coach, Stockfish over UCI as a subprocess pool.
Frontend is dependency-free vanilla JS served from `src/main/resources/static`.

---

## 2. Commands

```bash
./mvnw test                      # unit tests, no engine needed, ~3s
./mvnw spring-boot:run           # dev server on :8080
./mvnw -DskipTests package       # fat jar -> target/chess-coach-0.0.1-SNAPSHOT.jar

./smoke_test.sh                  # end-to-end, asserts, needs a running server
DEPTH=12 ./smoke_test.sh         # faster, looser verdicts

brew install stockfish           # macOS
sudo apt install stockfish       # Debian/Ubuntu -> /usr/games/stockfish
export STOCKFISH_PATH=/path/to/stockfish   # if not on PATH
export ANTHROPIC_API_KEY=sk-ant-...        # optional; without it, templates only
```

Add `-o` to any `mvnw` command to work offline against the local `~/.m2` cache.

The app **starts without Stockfish** — degraded, not dead. `/actuator/health`
reports the truth under `components.enginePool.details`.

---

## 3. Repo map

| Path | Owns |
|---|---|
| `engine/UciEngine.java` | One Stockfish process over stdin/stdout. Not thread safe. |
| `engine/EnginePool.java` | Fixed pool of engine processes; restart-on-fault; degrades rather than throwing. |
| `engine/Evaluation.java` | One engine evaluation. Perspective and cp/mate unification live here. |
| `engine/EnginePoolHealthIndicator.java` | Publishes pool state on `/actuator/health`. |
| `analysis/PgnAnalysisService.java` | PGN in, `List<MoveFacts>` out. The orchestration core. |
| `analysis/Severity.java` | Centipawn-loss bands and the mate branches. |
| `analysis/MotifDetector.java` | Deterministic tactical motifs, proven from the engine's refutation. |
| `analysis/MoveFacts.java` | The fact record. The contract the coaching layer trusts. |
| `coach/CoachService.java` | Builds the prompt, calls the model, falls back to a template. |
| `coach/CoachVerifier.java` | The faithfulness gate. Fails closed. |
| `web/AnalysisController.java` | REST + SSE, validation, capacity, cancellation. |
| `static/js/severity.js` | Single source of truth for severity → colour/coachable in the UI. |
| `static/js/{board,graph,app}.js` | Board render, eval curve, orchestration. Load order matters. |

---

## 4. Request flow

```
PGN
 └─ PgnAnalysisService.analyse(pgn, depth, onInit, onPly)
     ├─ parse (chesslib PgnHolder, in memory; adds the tags chesslib requires)
     ├─ start from the [FEN] tag if present, else the standard position
     └─ for each ply:
         ├─ evaluate(initialFen, historySoFar, depth)   ← cached, LRU 20k
         ├─ normalize both evals to White's frame
         ├─ checkmate → BEST; otherwise Severity.classify(loss, playedEngineMove, mateBefore, mateAfter)
         ├─ MotifDetector.detect(...)   only when severity.worthCoaching()
         └─ emit MoveFacts
              └─ CoachService.explain(facts, rating)   only when worthCoaching()
                   └─ CoachVerifier.verify(text, facts) → text, or template
```

**Endpoints** (all under `/api/v1`):

| Method | Path | Notes |
|---|---|---|
| `POST` | `/analyse` | Whole game, blocking. Default depth 16. |
| `POST` | `/analyse/session` | Hand over a PGN, get a single-use id. Default depth 14. TTL 5 min, max 100 live. |
| `GET` | `/analyse/stream?session=<id>` | SSE: `init`, `ply`×N, `complete` \| `error`. Depth comes from the session. |
| `GET` | `/analyse/stream?pgn=…` | Same stream, curl escape hatch. Default depth 12. |
| `GET` | `/actuator/health` | `components.enginePool.details` = engines, available, restarts, degraded. |

`?pgn=` still works on the stream endpoint for curl, capped at 8 KB. The browser
must use the session flow — `EventSource` can only GET, and a real PGN exceeds
Tomcat's header limit.

**Limits:** depth 8–22, rating 400–3000, PGN ≤ 100 KB, 4 concurrent analyses
(429 beyond), 30 s per position, 180 s per SSE stream.

---

## 5. Invariants — break these and the output is confidently wrong

These are ordered by how expensive the mistake is. Most have a regression test;
where they do, it is named.

1. **UCI scores are relative to the side to move.** Normalize once, at the edge,
   with `Evaluation.white(boolean whiteToMove)`. Never compare two raw scores
   from different plies. *(`EvaluationTest.perspectiveFlipsWithSideToMove`)*

2. **After a move, the side to move has flipped.** Hence
   `after.white(!whiteToMove)`. Getting this wrong inverts every second ply.

3. **The loss formula is asymmetric on purpose:**
   ```java
   int loss = whiteToMove ? (beforeW - afterW) : (afterW - beforeW);
   ```
   Both operands are already in White's frame. A bad *Black* move **raises** the
   White-frame eval, so Black's branch subtracts the other way. This looks like a
   copy-paste error and is not. Making it symmetric reintroduces the single most
   common defect in this kind of project. See §7 before touching it.

4. **`cp` and `mateIn` are mutually exclusive.** The parser nulls the other unit
   when one arrives. Exactly one is non-null, ever.
   *(`EvaluationTest.mateAndCentipawnsAreNeverCompared`)*

5. **A mate score is a distance, not material.** `comparable()` unifies the axis
   so values can be *ordered*; it does not make the difference a quantity of
   pawns. Never run a position carrying a mate score through the centipawn bands
   — mate-in-2 → mate-in-5 is a 300cp "loss" that is not a loss.
   *(`EvaluationTest.aSlowerMateIsStillAMate`)*

6. **Mate signs are from the MOVER's point of view.** `before.mateIn()` already
   is (the mover is the side to move there). `after.mateIn()` **must be negated**
   before it reaches `Severity.classify`. Sign-blindness reports *escaping* a
   forced mate as `MISSED_MATE`.
   *(`EvaluationTest.escapingAMateIsNotAMissedMate`)*

7. **Checkmate is BEST; stalemate is not special.** The move that delivers mate
   is by definition not a mistake, so ask the board (`board.isMated()`), not
   `bestmove (none)` — that is also true for stalemate, and stalemating away a
   won game must grade as `MISSED_MATE`, not `BEST`. *(`smoke_test.sh`)*

8. **The engine gets the move history, not a bare FEN.** `position fen X moves …`
   Without it Stockfish cannot see threefold repetition or the fifty-move rule
   and will score a drawn perpetual as a winning attack.

9. **Every motif is a statement about the mover.** Scope each check to the side
   that actually moved. A detector that fires on the opponent's loss, or on
   castling (which *spends* a right rather than losing it), attaches a false
   accusation to a move. *(`MotifDetectorTest`, 10 cases)*

10. **One notation, end to end.** `MoveFacts.principalVariation` (the engine's
    best line) and `MoveFacts.refutation` (the opponent's best reply line) are **SAN**.
    `MotifDetector` is the one consumer that needs raw UCI, and it gets it
    directly from `after.pv()`. Mixing notations makes the verifier unable to
    tell a citation from a hallucination.

11. **The verifier fails closed.** Exact matching, never substring — `e2e4`
    "contains" `e4`, so substring matching passes nearly everything while
    rejecting honest SAN. On any doubt, fall back to the template.
    *(`CoachVerifierTest`, 12 cases)*

12. **Coach each ply at most once.** `explain()` costs money and latency, and two
    calls on the same facts produce two different texts for one move.

---

## 6. Library behaviour that surprises people

Verified against chesslib 1.3.3 — these are measured, not assumed.

| Thing | Reality |
|---|---|
| `Board.getMoveCounter()` | **Full move number** (FEN's last field). 1 at startpos, 6 after 5 full moves. |
| `Board.getHalfMoveCounter()` | The **fifty-move clock**. Not the ply count. |
| `Board.getFullMoveCounter()` | **Does not exist.** Do not "fix" `phaseOf()` to call it. |
| `doMove` / `undoMove` | An exact round trip — FEN, castling rights, en passant, clocks. Cloning first is optional, not a correctness fix. |
| `Move.toString()` | UCI, lowercase, promotions as `e7e8q`. |
| `CastleRight` | Per side, with a combined `KING_AND_QUEEN_SIDE`. Rights only ever shrink, so `before != after` for the mover is exactly "lost a wing" (castling itself excluded). Never compare a per-side "has any right" count. |
| `MoveConversionException` | Unchecked. `toSanArray()` needs no catch. |
| `PgnHolder` | `new PgnHolder(null).loadPgn(text)` parses in memory and also replays the moves, so bad SAN throws there. Needs `[Event]`, `[White]`, `[Black]`, with White/Black **after** Event (a second `[Event]` starts a new game; a repeated tag overrides). Without a trailing result token it **silently drops every move**. `PgnAnalysisService.parse` handles all of this — see `PgnParseTest`. |
| `MoveList.loadFromText` + `toSanArray` | UCI line → SAN. An illegal line can throw an NPE, not just `MoveConversionException`. |
| Spring `@ExceptionHandler` | Also matches an exception's **cause**. A handler for a broad JDK type (`IllegalArgumentException`, `IOException`) catches Spring's own 400s caused by one. Throw a dedicated type (`InvalidPgnException`). |
| `GameResult.getDescription()` | `"1-0"`. `String.valueOf(result)` gives `"WHITE_WON"`. |
| Java `String.replace(char,char)` | Replaces **all** occurrences. JS `String.replace('_',' ')` replaces only the **first** — use `/_/g`. |

**Depth changes verdicts.** Classification is only as sharp as the search. After
Morphy's `15.Bxd7+`, Stockfish scores the position `cp -67` at depth 12 and
`cp -753` at depth 16 — at depth 12 the brilliancy is reported as a blunder.
Before filing a misclassification bug, re-run at depth 16+.

---

## 7. How to prove a change is right

Unit tests do not touch the engine and will not catch a perspective or sign
error. Run at least one of these against a live server.

**One-sided blunders** — the decisive test for §5.1–5.3. Blame must land on the
side that actually erred:

```bash
# A: White hangs the queen on ply 5. B: Black hangs it on ply 8.
curl -s -X POST localhost:8080/api/v1/analyse -H 'Content-Type: application/json' \
  -d '{"pgn":"1. e4 e5 2. Qh5 Nc6 3. Qxe5+ Nxe5 *","depth":12,"coaching":false}' \
  | jq -r '.plies[1:][] | "\(.ply) \(.mover) \(.san) \(.severity) loss=\(.lossCp)"'
# expect: 5 White Qxe5+ BLUNDER loss>0

curl -s -X POST localhost:8080/api/v1/analyse -H 'Content-Type: application/json' \
  -d '{"pgn":"1. e4 e5 2. Nf3 Nc6 3. Bb5 Qf6 4. O-O Qxf3 5. gxf3 *","depth":12,"coaching":false}' \
  | jq -r '.plies[1:][] | "\(.ply) \(.mover) \(.san) \(.severity) loss=\(.lossCp)"'
# expect: 8 Black Qxf3 BLUNDER loss>0
```

If either blunder shows a **negative** loss or classifies as GOOD, the sign
convention is broken.

**Full pipeline:** `./smoke_test.sh` — asserts castling is not flagged as losing
castling, the mating move is not a mistake, PVs are SAN, every coached move
carries an explanation, and out-of-range input returns 400.

**Reference game:** the Opera game at depth 16 should give `20 cxb5 MISTAKE
[HANGING_PIECE]` and `30 Nxd7 ALLOWS_MATE [BACK_RANK]`, with `O-O-O` clean and
`Rd8#` terminal/BEST.

---

## 8. Claims that have been raised and are false

Each was investigated and refuted with the evidence below. Do not re-file them.

- **"The Black branch of the loss formula is inverted."** No. See §5.3 and run
  the §7 experiment — Black's blunder scores +689, not −689. The proposed
  "symmetric" fix *introduces* the bug.
- **"`HANGING_PIECE` mutates the board without cloning."** `undoMove` is an exact
  round trip (tested across every legal move in positions with live castling
  rights, en passant, and a non-zero halfmove clock). The detector is also inside
  a `try/catch` that returns immediately, so a throw cannot leak a dirty board.
- **"`EnginePool.live` is never restored after a successful restart."** It is
  decremented **only inside the `catch`**. A successful 1:1 replacement correctly
  leaves it unchanged.
- **"`phaseOf()` uses the fifty-move counter."** It uses the full move number.
  See the table in §6.
- **"Invalid SAN returns HTTP 500."** No. `PgnHolder.loadPgn` replays the moves,
  so bad SAN becomes `InvalidPgnException` → 400 (`smoke_test.sh` asserts it).
- **"`drawArrow` can receive `(none)`."** No. `bestUci` always comes from a
  position that still had a move to play.

---

## 9. Conventions

- Java: 2-space indent, google-java-format shape, records for data, package-private
  where it fits. Comments explain **why**, especially where code looks wrong but
  is not — the existing comments carry real information; do not strip them.
- Frontend: no build step, no dependencies, no framework. Script order in
  `index.html` is `severity.js → pieces.js → board.js → graph.js → app.js` and
  `severity.js` must stay first. `board.js` defines `svgEl`, which `graph.js` uses.
- Severity → colour/coachable belongs in `severity.js` only. Four copies of that
  list is how `MISSED_MATE` became invisible in the UI while the server coached it.
- Errors: client mistakes are 4xx with a stable `code`, thrown as a dedicated
  type (`InvalidPgnException`), never a broad JDK type (see §6). There is no
  catch-all handler on purpose: Spring Boot maps framework errors to the right
  4xx and returns unknown 500s without the message. Never send `e.getMessage()`
  of an unexpected exception to a client, over HTTP or SSE.
- New severities or motifs: update the enum, `severity.js`, the CSS pill, and add
  a `MotifDetectorTest` case.

## 10. Anti-patterns

- Making the loss formula symmetric (§5.3).
- A second `coach.explain()` call for the same ply.
- A PGN in a query string.
- Throwing from `EnginePool`'s constructor — it takes down the frontend and the
  health endpoint, the two things you need to diagnose it.
- Substring matching in the verifier.
- Blocking engine work on the common `ForkJoinPool`.
- Unbounded caches keyed on positions.

## 11. Known limitations

- Cancellation lands at the next **ply boundary**; one in-flight search still
  completes. A true abort needs UCI `stop` plumbed into `UciEngine.analyse`.
- `UciEngine` polls `out.ready()` with a 1 ms sleep — one spinning thread per
  active engine.
- The evaluation cache is per-process and keyed on the full move history, so it
  only hits on shared opening prefixes.
- No auth. Capacity is limited by a semaphore, not by identity or rate.
- `CoachVerifier` checks moves, direction and motifs. It does not check magnitudes.
- Streaming coaches inline, so a slow model call delays the next ply event.

[chesslib 1.3.3]: https://github.com/bhlangonijr/chesslib
