# Chess Coach: Deterministic Chess Analysis with Verified LLM Explanations

A production-grade chess analysis and coaching service built with **Java 21**, **Spring Boot 3**, and **Stockfish 16**.

> **Core Philosophy**: Stockfish decides what is *true*. The language model decides only how to *say* it. A deterministic verifier ensures the model never hallucinates or strays from engine-established facts.

---

## Architecture

```
                 +--------------------------+
                 |       Client / PGN       |
                 +------------+-------------+
                              |
                              v
                 +--------------------------+
                 |    AnalysisController    |
                 +------------+-------------+
                              |
                              v
                 +--------------------------+
                 |    PgnAnalysisService    |
                 +-----+--------------+-----+
                       |              |
                       v              v
        +--------------------+  +--------------------+
        |     EnginePool     |  |   MotifDetector    |
        | (Stockfish Native) |  |   (Deterministic)  |
        +---------+----------+  +---------+----------+
                  |                       |
                  +-----------+-----------+
                              |
                              v
                 +--------------------------+
                 |        MoveFacts         |
                 | (Fact IR: Immutable DTO) |
                 +------------+-------------+
                              |
                              v
                 +--------------------------+
                 |       CoachService       |
                 |     (Claude Sonnet)      |
                 +------------+-------------+
                              |
                              v
                 +--------------------------+
                 |      CoachVerifier       |
                 |   (Faithfulness Gate)    |
                 +------------+-------------+
                              |
              +---------------+---------------+
              |                               |
       [Passes Checks]                 [Violates Checks]
              |                               |
              v                               v
        Model Narrative              Deterministic Template
```

---

## Streaming API

`EventSource` can only issue a GET, and a PGN in a query string dies against
Tomcat's 8KB header limit. Hand the PGN over by POST, then stream against the
one-shot id it returns:

```bash
SID=$(curl -s -X POST localhost:8080/api/v1/analyse/session \
  -H 'Content-Type: application/json' \
  -d '{"pgn":"1.e4 e5 2.Nf3","depth":14}' | jq -r .session)

curl -N "localhost:8080/api/v1/analyse/stream?session=$SID"
```

Session ids are single-use and expire after five minutes. Closing the stream
aborts the analysis rather than leaving an engine searching for nobody.

Engine state is published on `/actuator/health` under `enginePool`
(`engines`, `available`, `restarts`, `degraded`), which is what the UI status
pill reads.

---

## The Three Critical Bugs Solved

1. **Perspective Normalization**:
   - UCI evaluation scores are always emitted relative to the side to move.
   - Simply subtracting ply $N$'s evaluation from ply $N+1$'s compares White's score with Black's score, inverting the sign every ply and falsely flagging accurate moves as blunders.
   - **Fix**: Every score is strictly projected to White's point of view once at the boundary via `Evaluation.white(boolean whiteToMove)`.

2. **Centipawns vs. Mate Scores are Incommensurable**:
   - UCI outputs either `score cp N` or `score mate N`, never both.
   - Subtracting stale centipawn evaluations against fresh mate scores results in corrupt arithmetic (e.g., forced mate classified as a minor inaccuracy).
   - **Fix**: Invalidate the opposing unit in the parser and project both onto a unified axis via `Evaluation.comparable()`.

3. **Terminal Positions Are Not Blunders**:
   - Checkmated or stalemated positions have no legal moves. Stockfish returns `bestmove (none)` and emits no score.
   - Unconditionally evaluating terminal positions treats them as $0.00$ or missing, flagging mating moves as $99,000$+ centipawn disasters.
   - **Fix**: Detect `bestmove (none)` as terminal and gracefully report game conclusion.

4. **A Mate Score Is a Distance, Not Material** (the corollary that bit twice):
   - Rule 2 unifies the axis; it does not make the unified value a quantity of
     pawns. Mate-in-2 becoming mate-in-5 is a 300cp "loss" that is not a loss.
   - A sign-blind `wasMate && !nowMate` test also reports *escaping* a forced
     mate as `MISSED_MATE` -- the best defensive move in the game, filed as an error.
   - **Fix**: `Severity.classify` takes signed mate distances from the MOVER's
     point of view and never bands a position that carries a mate score.

5. **One Notation, End to End**:
   - The principal variation was stored in UCI and narrated in SAN, so the
     faithfulness gate compared `g1f3` against `Nf3` by substring. Substrings
     pass nearly everything (`e2e4` contains `e4`) while rejecting honest SAN.
   - **Fix**: `PgnAnalysisService` converts the PV to SAN against the position it
     belongs to; `CoachVerifier` matches exactly.

### Depth is part of the answer

Classification is only as sharp as the search. At depth 12 Stockfish scores the
position after Morphy's 15.Bxd7+ at `cp -67` and the move is reported as a
blunder; at depth 16 the same position is `cp -753` and it is not. Use depth 16+
for tactical games -- the shallow default is for responsiveness, not verdicts.

---

## Setup & Quick Start

### 1. Prerequisites
- **Stockfish 16+**:
  - macOS: `brew install stockfish` (`/opt/homebrew/bin/stockfish`)
  - Ubuntu/Debian: `sudo apt install stockfish` (`/usr/games/stockfish`)
- **Java 21+** (`java -version`)
- **Maven 3.8+** (`mvn -version`)

### 2. Environment Variables
```bash
export STOCKFISH_PATH=/opt/homebrew/bin/stockfish   # default on macOS
export ANTHROPIC_API_KEY=sk-ant-...                # optional: defaults to template if unset
```

### 3. Build and Test
```bash
mvn test
mvn spring-boot:run
```

### 4. Smoke Test (Opera Game)
```bash
./smoke_test.sh          # asserts; exits non-zero when the server is wrong
DEPTH=12 ./smoke_test.sh # faster, looser verdicts
```

It checks engine health, replays the Opera game, and asserts the things that
have actually broken before: castling is not reported as losing castling, the
mating move is not a mistake, principal variations are SAN, every coached move
carries an explanation, and out-of-range input is rejected with a 400.

---

## Seven-Day Execution Sequence

- **Day 1**: Engine Bridge Layer (`Evaluation`, `UciEngine`, `EnginePool`, `EvaluationTest`).
- **Day 2**: PGN Replay & Delta Logic (`chesslib`, `PgnAnalysisService`, `Severity`, `MoveFacts`). Verified with Opera Game.
- **Day 3**: Spring Boot REST Service (`AnalysisController`, `application.yml`, DTOs).
- **Day 4**: Coaching & Faithfulness Gate (`CoachService`, `CoachVerifier`, `MotifDetector`).
- **Day 5**: Async job runner and progress reporting (Virtual threads per ply bounded by engine semaphore).
- **Day 6-7**: UI dashboard with evaluation bar, move list, and Docker Compose distribution.
