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
curl -s -X POST http://localhost:8080/api/v1/analyse \
  -H 'Content-Type: application/json' \
  -d '{
    "pgn": "1.e4 e5 2.Nf3 d6 3.d4 Bg4 4.dxe5 Bxf3 5.Qxf3 dxe5 6.Bc4 Nf6 7.Qb3 Qe7 8.Nc3 c6 9.Bg5 b5 10.Nxb5 cxb5 11.Bxb5+ Nbd7 12.O-O-O Rd8 13.Rxd7 Rxd7 14.Rd1 Qe6 15.Bxd7+ Nxd7 16.Qb8+ Nxb8 17.Rd8# 1-0",
    "depth": 16,
    "rating": 1200
  }' | jq
```

---

## Seven-Day Execution Sequence

- **Day 1**: Engine Bridge Layer (`Evaluation`, `UciEngine`, `EnginePool`, `EvaluationTest`).
- **Day 2**: PGN Replay & Delta Logic (`chesslib`, `PgnAnalysisService`, `Severity`, `MoveFacts`). Verified with Opera Game.
- **Day 3**: Spring Boot REST Service (`AnalysisController`, `application.yml`, DTOs).
- **Day 4**: Coaching & Faithfulness Gate (`CoachService`, `CoachVerifier`, `MotifDetector`).
- **Day 5**: Async job runner and progress reporting (Virtual threads per ply bounded by engine semaphore).
- **Day 6-7**: UI dashboard with evaluation bar, move list, and Docker Compose distribution.
