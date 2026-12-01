# Learning Java with this codebase

A course for someone new to Java, taught through the code in this repository.

Why learn from this project instead of tutorial exercises? Because everything
here exists for a reason. A tutorial shows you `ArrayList` because the chapter is
called "Lists". This code uses a `BlockingQueue` because three chess engines have
to be shared safely between many web requests. You will learn the *feature* and
the *reason* at the same time, and the reason is what makes it stick.

**How to use this guide.** Work through one lesson at a time, in order. Each
lesson is small. For each one:

1. Open the file in your editor and read it yourself first. It is fine to
   understand only half.
2. Read the lesson here.
3. Read the file again. The second reading is where learning happens.
4. Do the **Try it** exercise. Do not skip these — reading code teaches you to
   recognise Java; writing code teaches you to produce it.

You do not need to finish the whole course before touching the code. After
Part 1 you can already change real things.

---

## Contents

- [Before you start](#before-you-start)
- [Part 0 — What this program does](#part-0--what-this-program-does)
- [Part 1 — Java fundamentals (lessons 1–5)](#part-1--java-fundamentals)
- [Part 2 — Objects that do work (lessons 6–7)](#part-2--objects-that-do-work)
- [Part 3 — Algorithms (lessons 8–9)](#part-3--algorithms)
- [Part 4 — Using an AI model safely (lessons 10–11)](#part-4--using-an-ai-model-safely)
- [Part 5 — The web layer (lessons 12–14)](#part-5--the-web-layer)
- [Part 6 — Follow one move through the whole system](#part-6--follow-one-move-through-the-whole-system)
- [Appendix A — Java concept index](#appendix-a--java-concept-index)
- [Appendix B — Exercise answers](#appendix-b--exercise-answers)

---

## Before you start

Check your tools:

```bash
java -version      # must say 21 or higher
./mvnw -version    # Maven wrapper; downloads Maven for you
stockfish          # type "quit" then Enter to leave
```

Three commands you will use constantly:

```bash
./mvnw test                 # compile and run the tests (~3 seconds)
./mvnw spring-boot:run      # start the server on http://localhost:8080
./mvnw -o test              # same as test, but offline (faster)
```

**Vocabulary you need immediately:**

| Word | Meaning |
|---|---|
| **class** | A blueprint. `UciEngine` is a blueprint for "one chess engine process". |
| **object / instance** | One thing built from a blueprint. `new UciEngine(...)` makes one. |
| **field** | A variable that belongs to an object. Also called a member variable. |
| **method** | A function that belongs to a class. |
| **package** | A folder-like namespace. `com.aashish.coach.engine` matches the folder path. |
| **JVM** | The Java Virtual Machine — the program that runs your compiled Java. |
| **compile** | Turn `.java` source text into `.class` bytecode the JVM can run. |

Java is *statically typed*: every variable has a type fixed at compile time, and
the compiler refuses to build code where the types do not fit. This feels strict
at first. It is the main reason large Java programs stay workable — the compiler
catches a whole category of mistakes before the program ever runs.

---

## Part 0 — What this program does

Before any Java, understand the problem. Otherwise the code is just syntax.

You paste a chess game. The program tells you which moves were mistakes, and why.

```
PGN text  ──►  replay the game move by move
                   │
                   ├─► ask Stockfish to score the position before the move
                   ├─► ask Stockfish to score the position after the move
                   ├─► the difference is how much that move cost you
                   ├─► classify it: BEST / GOOD / MISTAKE / BLUNDER / ...
                   └─► if it was bad, explain it in plain language
```

Four layers, each in its own package:

| Package | Job | Analogy |
|---|---|---|
| `engine` | Talk to Stockfish, a separate program | The phone line |
| `analysis` | Replay the game, measure each move | The referee |
| `coach` | Turn measurements into English | The teacher |
| `web` | Receive requests, send answers | The front desk |

The rule that shapes everything: **the engine decides what is true, the AI model
only decides how to say it.** The model is never allowed to invent a fact. You
will see this rule enforced in code in Lesson 11.

---

## Part 1 — Java fundamentals

### Lesson 1 — The smallest possible Java program

**Open:** [`ChessCoachApplication.java`](src/main/java/com/aashish/coach/ChessCoachApplication.java) — all 11 lines.

```java
package com.aashish.coach;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class ChessCoachApplication {
    public static void main(String[] args) {
        SpringApplication.run(ChessCoachApplication.class, args);
    }
}
```

Every line teaches something.

**`package com.aashish.coach;`** — the address of this file. It must match the
folder path: `src/main/java/` + `com/aashish/coach/`. Java enforces this.

**`import ...`** — "when I write `SpringApplication`, I mean the one from that
package." Without the import you would have to write the full name every time.

**`@SpringBootApplication`** — an *annotation*. Annotations do nothing by
themselves; they are labels attached to code that other tools read. This one
tells the Spring framework "this is the starting point, go and find my classes".
You will meet `@Service`, `@Component`, and `@RestController` later. They are all
labels that mean "Spring, please manage this class for me."

**`public class ChessCoachApplication`** — `public` means any code may use it.
The class name *must* match the filename exactly. That is a Java rule.

**`public static void main(String[] args)`** — the entry point. The JVM looks for
exactly this shape. Break it down:

- `static` — belongs to the **class**, not to an object. You can call it without
  building anything first. This matters: when the program starts, no objects
  exist yet, so the first method must be `static`.
- `void` — returns nothing.
- `String[] args` — an array of strings: the command-line arguments.

> **`static` is the concept beginners misunderstand most.** A non-static method
> needs an object: `engine.healthy()` asks *that particular engine*. A static
> method does not: `Evaluation.render(150)` is just a calculation, it belongs to
> no particular evaluation. Rule of thumb: if the method uses no fields of the
> object, it probably wants to be `static`.

**Try it.** Add a line before `SpringApplication.run(...)`:

```java
System.out.println("Starting with " + args.length + " arguments");
```

Then `./mvnw spring-boot:run` and find your line in the output. Now remove the
word `static` from `main` and run again. You get:

```
error: can't find main(String[]) method in class: ChessCoachApplication
```

The class compiled perfectly — the code is valid Java. It simply has no entry
point any more, because the JVM looks for a method that is `public static void
main(String[])` and nothing else will do. Read errors carefully; they are how you
learn what Java expects. Put `static` back.

**Check yourself:** why must `main` be `static`?

---

### Lesson 2 — Enums: a fixed set of choices

**Open:** [`Motif.java`](src/main/java/com/aashish/coach/analysis/Motif.java) — 22 lines.

A tactical motif is one of exactly four things. In many languages you would use
strings: `"fork"`, `"hanging_piece"`. That is a bad idea, because `"hanigng"` is
a valid string and the compiler will not notice your typo.

An **enum** is a type with a fixed list of allowed values:

```java
public enum Motif {
  HANGING_PIECE("hangingPiece"),
  FORK("fork"),
  BACK_RANK("backRankMate"),
  LOSES_CASTLING("castling");

  private final String trainingSlug;

  Motif(String trainingSlug) {
    this.trainingSlug = trainingSlug;
  }

  public String trainingSlug() {
    return trainingSlug;
  }
}
```

Now `Motif.FORK` is checked by the compiler. `Motif.FROK` will not build.

The interesting part: **a Java enum is a real class.** Each value can carry data.
Here each motif knows its Lichess puzzle-theme name, so the app can link you to
practice puzzles.

- `private final String trainingSlug;` — a field.
  - `private` = only code inside this class may touch it.
  - `final` = assigned once, never changed afterwards.
- `Motif(String trainingSlug) { ... }` — the **constructor**, the code that runs
  when a value is created. `HANGING_PIECE("hangingPiece")` calls it.
- `this.trainingSlug = trainingSlug;` — `this.` means "the field", the bare name
  means "the parameter". They have the same name, so you need `this` to tell them
  apart. This is an extremely common Java pattern.

> **Why `final` everywhere?** Because a value that cannot change cannot change
> *behind your back*. When you read `final`, you know its value is settled and you
> can stop worrying about it. Prefer `final` by default; remove it only when you
> truly need to reassign.

**Try it.** Add a fifth motif, `PIN("pin")`. Run `./mvnw test`. It compiles — an
enum value with no uses is fine. Now open
[`severity.js`](src/main/resources/static/js/severity.js) and notice the UI has
its own list. This is the coupling [AGENTS.md](AGENTS.md) §9 warns about. Undo
your change afterwards.

---

### Lesson 3 — Control flow and the modern `switch`

**Open:** [`Severity.java`](src/main/java/com/aashish/coach/analysis/Severity.java).

This enum has eight values and two methods. Look at `classify` — the heart of the
whole program, and pure `if` statements:

```java
if (playedEngineMove) return BEST;

boolean hadMate = moverMateBefore != null && moverMateBefore > 0;
...
if (nowGetsMated && !wasBeingMated) return ALLOWS_MATE;
if (hadMate && !keepsMate) return MISSED_MATE;
if (moverMateBefore != null || moverMateAfter != null) return GOOD;

if (lossCp >= 300) return BLUNDER;
if (lossCp >= 150) return MISTAKE;
if (lossCp >= 50) return INACCURACY;
if (lossCp >= 20) return IMPRECISE;
return GOOD;
```

**Order is logic.** These `if`s are not interchangeable. `return` exits the method
immediately, so each line only runs when all the lines above it were false. The
last four are a ladder: by the time you reach `>= 150`, you already know the value
is below 300. Writing it as a ladder like this — instead of
`if (lossCp >= 150 && lossCp < 300)` — is both shorter and impossible to get
inconsistent.

**Boolean operators:**

| Operator | Meaning |
|---|---|
| `&&` | and — and it *short-circuits*: if the left side is false, the right side is never evaluated |
| `\|\|` | or — also short-circuits: if the left is true, the right is skipped |
| `!` | not |

Short-circuiting is not a detail, it is a safety tool. In
`moverMateBefore != null && moverMateBefore > 0`, the null check *must* come
first. If `moverMateBefore` is null, the right side would crash — but it never
runs, because `&&` stopped.

`this` inside an enum method means "the value this was called on". In
`worthCoaching()`, `this == MISTAKE || ...` is why `Severity.MISTAKE.worthCoaching()`
returns `true`.

A severity is turned into words by a **switch expression** (Java 14+), in
`CoachService.template()`:

```java
String sev = switch (f.severity()) {
  case ALLOWS_MATE -> "allows a forced mate";
  case MISSED_MATE -> "misses a forced mate";
  case BLUNDER -> "loses material or position decisively";
  case MISTAKE -> "gives up a significant advantage";
  default -> "is not the strongest move";
};
```

Note three things:
1. `switch` here *produces a value* — it is on the right of `=`. The old
   style was a statement that only performed actions.
2. The arrow `->` means no `break` is needed. In old-style switch, forgetting
   `break` made execution fall into the next case — a classic bug source.
3. `default ->` covers every value not listed, so the expression always has a result.

**Try it.** Open [`EvaluationTest.java`](src/test/java/com/aashish/coach/EvaluationTest.java)
and add a test:

```java
@Test
void myFirstTest() {
    assertEquals(Severity.BLUNDER, Severity.classify(500, false, null, null));
}
```

Run `./mvnw test`. Now change `500` to `100` and run again. Read the failure
message — it tells you what was expected and what it got. **A failing test is
not a problem; it is information.**

---

### Lesson 4 — Records, and the `int` vs `Integer` trap

**Open:** [`Evaluation.java`](src/main/java/com/aashish/coach/engine/Evaluation.java).

A **record** is a class whose entire job is to hold values. This one line:

```java
public record Evaluation(
    Integer cp, Integer mateIn, String bestMove, String pv, boolean terminal) { }
```

automatically gives you: a constructor taking all five values; a reader method for
each (`cp()`, `mateIn()`, ...); `equals()` so two evaluations with the same
contents are equal; `hashCode()`; and a readable `toString()`. Writing that by
hand is about 80 lines of boilerplate. Records appeared in Java 16 and you should
use them for any "bag of data".

**Records are immutable.** There are no setters. Once built, an `Evaluation`
never changes. If you need a different one, you build a new one. This sounds
wasteful and is not — it means you can pass the object anywhere without worrying
that someone modifies it behind your back. Immutability is the single biggest
source of safety in multi-threaded code, which this program is.

Now the trap. Look at the type: `Integer cp`, not `int cp`.

| | `int` | `Integer` |
|---|---|---|
| What it is | a raw number, a **primitive** | an **object** that wraps a number |
| Can be `null`? | **no** | **yes** |
| Default value | `0` | `null` |

This distinction carries real meaning here. Stockfish reports *either* a
centipawn score *or* a distance to mate, never both. So the missing one must be
`null` — and only `Integer` can be null. `int cp` would force a value, and `0`
means "equal position", which is a lie.

Watch how carefully the code handles it:

```java
public int comparable() {
    if (mateIn != null) {
      return mateIn > 0 ? MATE_BASE - mateIn * 100 : -MATE_BASE - mateIn * 100;
    }
    return cp == null ? 0 : cp;
}
```

`a ? b : c` is the **ternary operator**: "if a, then b, otherwise c". It is an
expression, so it produces a value.

> **The mistake you will make.** If `cp` is `null` and you write `int x = cp;`,
> Java tries to unwrap the object and throws `NullPointerException` at runtime.
> Every `Integer` is a possible NPE. That is why this class checks for null
> before every single use.

`public static final int MATE_BASE = 100_000;` — a constant.
`static` = one shared copy. `final` = never changes. Underscores in numeric
literals are legal and purely for readability: `100_000` is exactly `100000`.

`render` is `static` because it converts a plain number to text and needs no
particular `Evaluation`. `String.format("%+.2f", whiteCp / 100.0)` means: a
floating-point number, always with a sign, two decimal places → `"+1.35"`.

> **Careful:** `whiteCp / 100.0` — the `.0` matters. `150 / 100` is integer
> division and gives `1`. `150 / 100.0` gives `1.5`. Integer division silently
> throwing away the remainder is a classic beginner bug.

**Try it.** Write a small test:

```java
@Test
void exploreComparable() {
    Evaluation mate = new Evaluation(null, 3, "a1a2", "", false);
    Evaluation cp   = new Evaluation(150, null, "a1a2", "", false);
    System.out.println("mate in 3 -> " + mate.comparable());
    System.out.println("+1.50     -> " + cp.comparable());
    System.out.println("rendered  -> " + Evaluation.render(mate.comparable()));
}
```

Run `./mvnw test` and read the printed numbers. Why is mate-in-3 worth 99700?

---

### Lesson 5 — Records with many fields

**Open:** [`MoveFacts.java`](src/main/java/com/aashish/coach/analysis/MoveFacts.java).

Seventeen fields. This is the most important type in the program: everything the
engine and the board established about one move, and the only thing the AI layer
is allowed to see.

Two new ideas.

**1. Collections as fields.**

```java
List<String> principalVariation,
List<String> refutation,
Set<Motif> motifs,
```

`List<String>` means "a list of strings". The `<String>` part is a **generic type
parameter** — it tells the compiler what is inside. This is why
`String s = list.get(0);` compiles with no cast, and why putting a number into a
`List<String>` is a compile error.

`List` keeps order and allows duplicates. `Set` has no duplicates. Here `Set` is
right: a move either has the FORK motif or it does not; having it twice is
meaningless.

**2. One constructor, every value explicit.** The record's constructor takes all
17 values, with no shortcuts that fill some in for you. It is verbose at the one
place that builds a `MoveFacts`, but a reader never has to wonder which value a
field silently received.

**Nested type:**

```java
public enum GamePhase { OPENING, MIDDLEGAME, ENDGAME }
```

An enum declared inside a record. Used as `MoveFacts.GamePhase.OPENING`. Nesting
is right when the inner type has no meaning outside the outer one.

**Try it.** Find every place that reads the `refutation` field:

```bash
grep -rn "refutation()" src/main
```

A field nobody reads is dead code, and finding dead code is a real and useful
skill. How many readers does this one have, and what does each do with it?

---

## Part 2 — Objects that do work

### Lesson 6 — A class with real state and real resources

**Open:** [`UciEngine.java`](src/main/java/com/aashish/coach/engine/UciEngine.java).

Everything so far has been data. This class *does* something: it starts Stockfish
as a separate operating-system program and talks to it over text.

```java
public class UciEngine implements AutoCloseable {
  private final Process proc;
  private final BufferedWriter in;
  private final BufferedReader out;
  private final String id;
```

**Fields with `private final`.** `private` means nothing outside this class can
reach in and touch the process. This is **encapsulation**: the object owns its
internals and exposes only safe operations (`analyse`, `healthy`, `close`).

**The constructor does work:**

```java
this.proc = new ProcessBuilder(binaryPath).redirectErrorStream(true).start();
this.in  = new BufferedWriter(new OutputStreamWriter(proc.getOutputStream()));
this.out = new BufferedReader(new InputStreamReader(proc.getInputStream()));
send("uci");
awaitToken("uciok", Duration.ofSeconds(10));
```

Read the wrapping from the inside out — this is Java's **decorator** style.
`proc.getOutputStream()` gives raw bytes; `OutputStreamWriter` turns characters
into bytes; `BufferedWriter` collects them so you are not doing one tiny write per
character. Each layer adds one capability.

Note the names look backwards: `in` is what *we* write *into the engine*, `out`
is what comes *out of* it. Naming from the perspective of the pipe, not of us.

**Checked exceptions.** The constructor is declared `throws IOException`:

```java
public UciEngine(String binaryPath, int hashMb, int threads, String id) throws IOException {
```

Java has two kinds of exception:

| Kind | Example | Rule |
|---|---|---|
| **Checked** | `IOException` | Must be declared with `throws`, and callers must catch or re-declare. The compiler enforces it. |
| **Unchecked** (`RuntimeException`) | `NullPointerException`, `IllegalArgumentException` | No declaration needed. |

The idea: checked = "something outside your program may fail" (a file, a network,
a process), so you are forced to think about it. Unchecked = "your code has a
bug".

**A timed loop.** Read `awaitToken` closely:

```java
long deadline = System.nanoTime() + timeout.toNanos();
while (System.nanoTime() < deadline) {
  if (!out.ready()) { Thread.sleep(1); continue; }
  String line = out.readLine();
  if (line == null) throw new IOException("engine " + id + " died");
  if (line.startsWith(token)) return;
}
throw new IOException("engine " + id + " timed out waiting for " + token);
```

`readLine()` normally **blocks** — it stops your thread until a line arrives. If
Stockfish hangs, your web request hangs forever. So the code checks `ready()`
first (is there data?), sleeps 1 millisecond if not, and gives up at the deadline.
`continue` jumps to the next loop iteration.

**`implements AutoCloseable`.** Promising a `close()` method. That enables
**try-with-resources**:

```java
try (UciEngine e = new UciEngine(...)) {
    e.analyse(...);
}   // close() is called automatically here, even if an exception is thrown
```

`close()` here sends `quit`, waits 2 seconds, and calls `destroyForcibly()` if
the process is still alive. An OS process that is never closed stays alive after
your program exits. **Anything you open, you must close.**

**Try it.** Talk to Stockfish by hand — this makes the whole class obvious:

```bash
stockfish
uci
position startpos moves e2e4
go depth 10
quit
```

Every line the Java code sends, you just typed yourself. The class is a
translator between Java and that conversation.

---

### Lesson 7 — Generics, lambdas, and sharing between threads

**Open:** [`EnginePool.java`](src/main/java/com/aashish/coach/engine/EnginePool.java).

Starting Stockfish takes time and 256 MB of memory, so the app starts three at
boot and shares them. But a web server handles many requests at once, and one
engine cannot serve two requests simultaneously — the replies would interleave.

That is what this class solves, and it introduces three big Java ideas.

**1. Generics — `<T>`**

```java
public interface EngineWork<T> {
    T apply(UciEngine engine) throws IOException;
}

public <T> T withEngine(EngineWork<T> work) throws ... {
```

`T` is a placeholder for a type chosen by the caller. "Give me a job that takes an
engine and returns *some type T*; I will return that same `T`." So a job returning
an `Evaluation` gives you an `Evaluation` back, with no casting and full compiler
checking. Without generics you would return `Object` and cast — which fails at
runtime instead of compile time.

**2. Lambdas.** `EngineWork` has exactly one method, so it is a **functional
interface**, and you can pass a lambda instead of writing a class. From
`PgnAnalysisService`:

```java
pool.withEngine(en -> en.analyse(startFen, movesUci, depth, Duration.ofSeconds(30)));
```

`en -> ...` means "a function taking one parameter named `en`". Java infers that
`en` is a `UciEngine` because that is what `EngineWork.apply` takes. Read it as:
*"borrow an engine, call it `en`, and do this with it."*

**3. Concurrency.** Multiple threads run at once; sharing plain fields between
them corrupts data.

```java
private final BlockingQueue<UciEngine> idle;
private final AtomicInteger restarts = new AtomicInteger();
```

- **`BlockingQueue`** — a thread-safe queue. `idle.poll(30, TimeUnit.SECONDS)`
  takes an engine, **waiting up to 30 seconds** if none is free, then returning
  `null`. That waiting is the whole point: threads queue up politely instead of
  spinning.
- **`AtomicInteger`** — a counter safe under concurrency. Plain `count++` is
  *three* operations (read, add, write); two threads interleaving lose updates.
  `incrementAndGet()` is indivisible.

Now the borrow-and-return logic:

```java
UciEngine e = idle.poll(30, TimeUnit.SECONDS);
if (e == null) throw new TimeoutException("no engine available after 30s");
try {
    T result = work.apply(e);
    if (e.healthy()) idle.offer(e);
    else replace(e);
    return result;
} catch (IOException | RuntimeException ex) {
    replace(e);
    throw ex;
}
```

`catch (IOException | RuntimeException ex)` is a **multi-catch**: one block for
two exception types.

`idle.offer(e)` adds without ever waiting. The queue cannot be full here (at most
`poolSize` engines exist), so the blocking `put` would only add a way to fail.

The important idea is not syntax. If the job threw, we do **not** put the engine
back — a half-finished UCI conversation would poison the next request. We destroy
it and start a fresh one. **When you borrow a shared resource, you must return it
on every path, including the failure path.**

**Try it.** Watch the pool work. In one terminal start the server, then:

```bash
curl -s localhost:8080/actuator/health | python3 -m json.tool
```

Look at `components.enginePool.details`. Start an analysis and check `available`
while it runs.

---

## Part 3 — Algorithms

### Lesson 8 — Loops, bits, and pure functions

**Open:** [`MotifDetector.java`](src/main/java/com/aashish/coach/analysis/MotifDetector.java).

Here the code reasons about chess. Read `detect` top to bottom.

**`EnumSet`** — a `Set` specialised for enums, internally just bits in a number,
so it is very fast:

```java
Set<Motif> found = EnumSet.noneOf(Motif.class);
```

Note the declared type is the interface `Set<Motif>`, not the class `EnumSet`.
**Declare the interface, create the class.** Then swapping the implementation
later touches one line.

**The enhanced for loop:**

```java
for (Move m : b.legalMoves()) if (m.toString().equals(uci)) return m;
```

Read `:` as "in". No index needed.

> **Never use `==` to compare strings.** `==` asks "the same object?", `.equals()`
> asks "the same text?". Two strings built differently can hold identical text and
> still be `==` false. This is the classic Java beginner bug. (For enums, `==` *is*
> correct, because enum values are single shared objects.)

**Bit manipulation.** Chess engines store the board as 64-bit numbers — one bit
per square:

```java
long attackers = after.squareAttackedByPieceType(sq, side, type);
if ((attackers & target.getBitboard()) != 0L) attacked++;
```

- `attackers` is a `long` (64-bit) with one bit set for each square holding a
  piece that attacks `sq`.
- `target.getBitboard()` is a `long` with only `target`'s bit set (the same
  number as `1L << target.ordinal()`).
- `&` is bitwise AND: keep only bits set in *both*.
- So the whole thing asks: *"among all squares attacking `sq`, is `target` one of
  them?"* — one CPU instruction instead of a loop.

**Static helpers and pure functions:**

```java
private static Board board(String fen) {
    Board b = new Board();
    b.loadFromFen(fen);
    return b;
}
```

`static` because it uses no fields. `private` because it is an internal detail.
This is a **pure function**: same input → same output, no side effects. Pure
functions are the easiest code in the world to test, and the easiest to trust.

**Defensive `try/catch`:**

```java
} catch (Exception e) {
    // A detector that throws must never fail the analysis.
}
return found;
```

Normally catching bare `Exception` is bad practice. Here it is deliberate, and
the comment says why: a motif detector is a nice-to-have. If it fails, returning
"no motifs proven" is honest. It must never take down the analysis of a whole
game. **Catch broadly only when you can state the reason.**

**Try it.** Run just this test class and read what each case asserts:

```bash
./mvnw -o test -Dtest=MotifDetectorTest
```

Then break the code on purpose: in the castling check, change
`before.getCastleRight(mover) != after.getCastleRight(mover)` to `==`. Before
running, guess which tests fail. Run again. Put it back.

---

### Lesson 9 — The orchestrator

**Open:** [`PgnAnalysisService.java`](src/main/java/com/aashish/coach/analysis/PgnAnalysisService.java).
This is the big one. Read `analyse` slowly.

**Dependency injection:**

```java
@Service
public class PgnAnalysisService {
  private final EnginePool pool;
  private final MotifDetector motifs;

  public PgnAnalysisService(EnginePool pool, MotifDetector motifs) {
    this.pool = pool;
    this.motifs = motifs;
  }
```

This class never writes `new EnginePool(...)`. It declares in its constructor
what it needs, and Spring supplies it at startup. `@Service` is the label that
says "Spring, manage this". Why bother? Because in a test you can pass a fake
pool. A class that builds its own dependencies cannot be tested in isolation.

**The main loop** — the shape to memorise:

```java
for (int i = 0; i < moves.size(); i++) {
    Move move = moves.get(i);
    boolean whiteToMove = board.getSideToMove() == Side.WHITE;
    String fenBefore = board.getFen();
    // ... capture everything about the position BEFORE

    board.doMove(move);                       // mutate the board
    history.add(uciPlayed);
    Evaluation after = evaluate(initialFen, history, depth);

    int beforeW = before.white(whiteToMove);
    if (board.isMated()) {
        ...                                   // the mating move is BEST, no loss
    } else {
        afterW = after.white(!whiteToMove);   // the side to move flipped
        loss = whiteToMove ? (beforeW - afterW) : (afterW - beforeW);
        ...
    }
    before = after;                           // this move's "after" is the next move's "before"
}
```

Three things worth pausing on:

1. **Order matters.** Everything about the "before" position is captured *before*
   `doMove`. After it, that information is gone. A large share of real bugs are
   "read after mutate".
2. **`before = after;`** — sliding the window forward saves half the engine calls.
   Position N's "after" is position N+1's "before".
3. **That asymmetric `loss` line** is explained in [AGENTS.md](AGENTS.md) §5.3.
   It looks like a copy-paste error and is not. Both numbers are from White's
   point of view, so a bad *Black* move *raises* the number.

**Ask the exact question.** The mate check is `board.isMated()`. An earlier
version tested `after.terminal()` ("the engine found no legal moves"), which is
also true for **stalemate**, so stalemating away a won game was graded `BEST`
and shown as "Checkmate delivered". Stalemate now goes through the normal
classification, and a thrown-away win is reported as `MISSED_MATE`.

**An anonymous subclass** — unusual syntax worth recognising:

```java
new LinkedHashMap<>(1024, 0.75f, true) {
    @Override
    protected boolean removeEldestEntry(Map.Entry<String, Evaluation> eldest) {
        return size() > CACHE_MAX_ENTRIES;
    }
}
```

The `{ ... }` after the constructor creates a **subclass on the spot**, overriding
one method. `LinkedHashMap` calls `removeEldestEntry` after each insert and drops
the oldest entry when you return `true` — so these six lines are a complete
least-recently-used cache. `@Override` tells the compiler "I intend to replace a
parent method"; if you misspell the name, it errors instead of silently adding a
new method.

**`try/finally`**, from `AnalysisController.analyse`:

```java
if (!capacity.tryAcquire()) throw new CapacityExceededException();
try {
    ...
} finally {
    capacity.release();
}
```

`finally` runs **always** — normal return, exception, anything. That is exactly
what cleanup needs: a permit that leaked on an exception would shrink the
server's capacity forever.

**Try it.** Add a print inside the loop:

```java
System.out.println("ply " + (i + 1) + " " + sans[i] + " loss=" + loss);
```

Start the server, run `./smoke_test.sh`, and watch the game being analysed live.
Remove it afterwards.

---

## Part 4 — Using an AI model safely

### Lesson 10 — Text blocks, nullable fields, and a fallback

**Open:** [`CoachService.java`](src/main/java/com/aashish/coach/coach/CoachService.java).

```java
if (apiKey != null && !apiKey.isBlank() && !apiKey.startsWith("${")) {
    this.model = AnthropicChatModel.builder()...build();
} else {
    this.model = null;
}
```

The field is deliberately nullable. No API key → no model → the app still works,
using templates. **Design for the dependency being absent.**

**Text blocks** (Java 15+) — a multi-line string with `"""`:

```java
return """
    You are explaining one chess move to a player rated %d.
    ...
    move played: %s
    """.formatted(rating, f.sanPlayed(), ...);
```

No `\n` and no `+` concatenation. `.formatted(...)` fills the `%d` (integer) and
`%s` (string) placeholders **in order** — a mismatch is a runtime error, so count
carefully.

**The safety pattern** — this is the architectural heart of the project:

```java
try {
    raw = model.generate(buildPrompt(f, playerRating));
} catch (Exception e) {
    return new Coaching(template(f), false, practiceUrl);   // model failed -> template
}
if (verifier.verify(raw, f) instanceof CoachVerifier.Rejected r) {
    log.info("coaching rejected ...: {}", r.reason());
    return new Coaching(template(f), false, practiceUrl);   // model lied -> template
}
return new Coaching(raw.trim(), true, practiceUrl);
```

Three outcomes, and **two of them fall back to code that cannot be wrong**. This
is called *failing closed*. When you cannot verify the AI output, you do not show
it.

`... instanceof CoachVerifier.Rejected r` is **pattern matching for instanceof**
(Java 16+): test the type *and* declare the variable `r` in one step. Before, you
wrote the type twice and cast manually.

**Try it.** Run without an API key and look at the explanation text in
`./smoke_test.sh` output — those sentences come from `template()`. Find that
method and see exactly how each sentence is built.

---

### Lesson 11 — Regex, sets, and streams

**Open:** [`CoachVerifier.java`](src/main/java/com/aashish/coach/coach/CoachVerifier.java).

This class reads the AI's sentences and checks every chess move it mentions
against the facts. If the model invents a move, the text is thrown away.

**Sealed interfaces** (Java 17+):

```java
public sealed interface Verdict permits Passed, Rejected {}
public record Passed() implements Verdict {}
public record Rejected(String reason) implements Verdict {}
```

`sealed ... permits` means **these are the only two possibilities, ever**. No other
class may implement `Verdict`. The compiler knows the list is complete, so it can
check that you handled every case. This is far better than returning a boolean:
`Rejected` carries a reason, and the types make the two outcomes impossible to
confuse.

**Regular expressions:**

```java
private static final Pattern MOVE_TOKEN = Pattern.compile(
    "\\b([0O]-[0O](?:-[0O])?|[KQRBN]?[a-h]?[1-8]?x?[a-h][1-8](?:=[QRBN])?)\\b");
```

A regex is a pattern for finding text. Reading pieces of it:

| Piece | Meaning |
|---|---|
| `\\b` | a word boundary (in Java source, `\\` is one backslash) |
| `[KQRBN]?` | optionally one of these letters (piece names) |
| `[a-h][1-8]` | a file letter then a rank digit — a square like `e4` |
| `(?:...)` | group without capturing |
| `\|` | or |

`Pattern.compile` is expensive, so it is `static final` — compiled once when the
class loads, not per call. **Compile regexes once.**

```java
private static List<String> movesIn(String text) {
    List<String> moves = new ArrayList<>();
    Matcher m = MOVE_TOKEN.matcher(text);
    while (m.find()) moves.add(normalize(m.group(1)));
    return moves;
}

for (String move : movesIn(coaching)) {
    if (!allowed.contains(move)) return new Rejected("cited a move not in the engine line: " + move);
}
```

`find()` advances to the next match; `group(1)` is the text inside the first
`( )`.

The same `movesIn` powers the praise check, which compares **whole tokens**:
`"Re4".contains("e4")` is `true`, but as moves they are different, so a
substring test would let "Re4 is a good move" pass as praise of `e4`.

**Why a `Set`:** `allowed.contains(tok)` on a `HashSet` is roughly constant time
regardless of size, because it jumps straight to the item via its hash. The same
check on a `List` scans every element. Choosing the right collection is one of the
most practical skills in Java.

**Streams:**

```java
f.motifs().stream().map(Enum::name).toList()
```

Read right to left: take the motifs → `stream()` starts a pipeline → `map`
transforms each item → `toList()` collects the results. `Enum::name` is a **method
reference**, shorthand for `motif -> motif.name()`. Streams describe *what* you
want rather than looping manually.

**Try it.** `./mvnw -o test -Dtest=CoachVerifierTest`. Then add a test with a
sentence that cites an invented move and assert it is rejected. Use the existing
tests as templates.

---

## Part 5 — The web layer

### Lesson 12 — HTTP, annotations, and DTOs

**Open:** [`AnalysisController.java`](src/main/java/com/aashish/coach/web/AnalysisController.java), the top half.

```java
@RestController
@Validated
@RequestMapping("/api/v1")
public class AnalysisController {
```

Three labels: *handle web requests and return JSON*; *enforce the validation
annotations*; *every path here starts with `/api/v1`*.

```java
@PostMapping("/analyse")
public AnalyseResponse analyse(@Valid @RequestBody AnalyseRequest req) throws Exception {
```

- `@PostMapping("/analyse")` — POST requests to `/api/v1/analyse` come here.
- `@RequestBody` — parse the JSON body into an `AnalyseRequest` object.
- `@Valid` — check the constraints first.
- The returned object is turned back into JSON automatically.

You never write parsing code. The framework converts JSON ↔ objects by matching
names.

**Validation as data:**

```java
public record AnalyseRequest(
    @NotBlank @Size(max = 100_000) String pgn,
    @Min(8) @Max(22) Integer depth,
    @Min(400) @Max(3000) Integer rating,
    Boolean coaching) {}
```

The rules live on the type, not in `if` statements scattered through the method.
Note `Integer` not `int`, so the field can be absent (`null`) and the code can
apply a default.

> `@Validated` on the class makes Spring report `@RequestParam` violations as a
> `ConstraintViolationException`, which this controller turns into the same
> `{code, message}` body as every other 400. **Validation you never tested is not
> validation**: `smoke_test.sh` sends `depth=99` and asserts the 400.

**DTO = Data Transfer Object** — `PlyDto` and `AnalyseResponse` exist only
to define the JSON shape. They are deliberately separate from `MoveFacts`, so
that changing an internal field does not silently change your public API.

**Try it.** Send a deliberately bad request and read the error:

```bash
curl -s -X POST localhost:8080/api/v1/analyse \
  -H 'Content-Type: application/json' -d '{"pgn":"1.e4","depth":99}'
```

Find the `@ExceptionHandler` method that produced that message.

---

### Lesson 13 — Doing work in the background

**Open:** the `streamAnalyse` method.

Analysis takes 30 seconds. Holding the HTTP connection idle is wasteful, so
results are streamed as they are produced, one move at a time.

```java
private final ExecutorService streamExecutor = Executors.newVirtualThreadPerTaskExecutor();
```

An **ExecutorService** runs tasks on threads for you. **Virtual threads**
(Java 21) are cheap — you can have thousands, because a blocked one costs almost
nothing. Perfect here, where threads spend their life waiting for Stockfish.

```java
streamExecutor.execute(() -> {
    try {
        analysis.analyse(job.pgn(), job.depth(), (headers, fen, eval, total) -> { ... },
            facts -> {
                if (closed.get()) throw new ClientGoneException();
                send(emitter, "ply", toPlyDto(facts, job.coaching(), job.rating()));
            });
    } finally {
        capacity.release();
    }
});
```

`() -> { ... }` is a lambda taking no arguments. The inner
`(facts, currentPly, totalPlies) -> { ... }` is a **callback** — code handed to
`analyse` to run once per move. This inverts control: instead of the controller
asking "is it done yet?", the analysis calls back as each result appears.

**`AtomicBoolean closed`** is shared between the web thread and the worker
thread. Throwing when it is set is how a closed browser tab stops the work.

**Semaphore** — a counter of permits:

```java
private final Semaphore capacity;   // built with 4 permits
if (!capacity.tryAcquire()) throw new CapacityExceededException();
try { ... } finally { capacity.release(); }
```

`tryAcquire()` takes a permit or returns `false` immediately. Four analyses run;
the fifth is refused rather than queued forever. The `release()` sits in
`finally` because **a permit you fail to return is leaked forever.**

**Try it.** Open five streams at once and watch the fifth be refused.

---

### Lesson 14 — Handling errors in one place

**Open:** the bottom of the controller.

```java
@ExceptionHandler(InvalidPgnException.class)
@ResponseStatus(HttpStatus.BAD_REQUEST)
public ApiError handleInvalidPgn(InvalidPgnException e) {
    return new ApiError("INVALID_PGN", e.getMessage());
}
```

Instead of try/catch in every method, you declare "whenever this exception
escapes, turn it into this response". Spring picks the **most specific** handler
for the thrown type.

Two habits, both learned from real bugs here:

1. **Throw your own exception type for the caller's mistakes.** Spring also
   matches a handler against an exception's *cause*. A handler for the general
   `IllegalArgumentException` used to catch Spring's own error for
   `?depth=abc` (caused by a `NumberFormatException`) and call it a bad PGN.
   `InvalidPgnException` can only mean one thing.
2. **Log the detail, return a constant.** `InvalidPgnException`'s message is
   written for the user. Anything unexpected has no handler here at all: Spring
   Boot logs it and returns a 500 *without* the message, because an internal
   message can contain class names, file paths, even credentials.

**Try it.** `grep -n "@ExceptionHandler" src/main/java/com/aashish/coach/web/AnalysisController.java`
and list which HTTP status each maps to. Why is a timeout `504` but a bad PGN `400`?

---

## Part 6 — Follow one move through the whole system

Now put it together. Trace Black's 10th move `cxb5` in the Opera game — the
mistake the app reports.

1. **`AnalysisController.analyse`** receives the JSON, Spring builds an
   `AnalyseRequest`, `@Valid` checks depth is 8–22.
2. **`PgnAnalysisService.analyse`** calls `parse()`, which adds the tags chesslib
   insists on and parses the PGN in memory, and the loop begins.
3. At ply 20 the board holds the position before `cxb5`. `fenBefore` is captured;
   `before` (from the previous iteration) says roughly **+2.46** for White.
4. `board.doMove(move)` plays it. `history` grows to 20 moves.
5. **`evaluate`** builds a cache key, misses, and calls
   **`EnginePool.withEngine`**, which takes an idle **`UciEngine`** from the
   `BlockingQueue`.
6. `UciEngine.analyse` sends `position fen ... moves ...` and `go depth 16`, then
   reads `info` lines with a regex until `bestmove`. It returns an
   **`Evaluation`** of about **+4.53** for White.
7. The engine goes back in the queue. The `Evaluation` goes into the LRU cache.
8. Both scores are normalised to White's view. `loss = afterW - beforeW ≈ 190`
   (Black moved, so this branch).
9. **`Severity.classify(190, false, null, null)`** → no mate scores → the ladder
   → `190 >= 150` → **`MISTAKE`**.
10. `MISTAKE.worthCoaching()` is true, so **`MotifDetector.detect`** replays the
    engine's refutation and proves **`HANGING_PIECE`**.
11. A **`MoveFacts`** record is built, with the refutation in SAN, and handed to
    the `onPly` callback.
12. **`CoachService.explain`** builds a prompt from those facts and calls the
    model — or, with no API key, uses `template()`.
13. **`CoachVerifier.verify`** checks every move cited appears in the facts.
    Pass → use the text. Fail → use the template.
14. The controller maps it to a **`PlyDto`** and sends it as an SSE `ply` event.
15. **`app.js`** receives it, adds a row to the move list, marks the eval graph,
    and shows the coaching card.

**Try it.** Follow that path with a debugger, or with prints at steps 3, 8, 9,
and 10. Seeing the numbers change as you step through is the single most
valuable hour you can spend on this codebase.

---

## Appendix A — Java concept index

Where to see each feature used for a real reason.

| Concept | See |
|---|---|
| `main`, `static`, annotations | `ChessCoachApplication.java` |
| enum with data and constructor | `Motif.java` |
| `if` ladders, enum methods, `this` | `Severity.java` |
| record, `int` vs `Integer`, ternary | `Evaluation.java` |
| generics, `List` vs `Set`, nested enum | `MoveFacts.java` |
| encapsulation, `Process`, streams I/O, checked exceptions, `AutoCloseable` | `UciEngine.java` |
| generics `<T>`, functional interface, lambda, `BlockingQueue`, `AtomicInteger`, multi-catch | `EnginePool.java` |
| `EnumSet`, enhanced `for`, bitwise ops, pure static helpers | `MotifDetector.java` |
| dependency injection, anonymous subclass, custom exception | `PgnAnalysisService.java` |
| text blocks, nullable field, `instanceof` pattern, switch expression | `CoachService.java` |
| sealed interface, regex, `Set` vs `List`, streams, method reference | `CoachVerifier.java` |
| HTTP annotations, DTOs, bean validation, `try/finally` | `AnalysisController.java` (top) |
| `ExecutorService`, virtual threads, callbacks, `Semaphore`, `AtomicBoolean` | `AnalysisController.java` (`streamAnalyse`) |
| centralised exception handling | `AnalysisController.java` (bottom) |
| JUnit, `assertEquals`, `assertTrue`, `@BeforeEach` | `src/test/java/...` |

**Not in this codebase** — learn these elsewhere: inheritance hierarchies
(`extends`), abstract classes, interfaces with default methods, `Optional`,
database access, and modules. This project deliberately prefers small immutable
records over deep class hierarchies, which is modern Java style.

---

## Appendix B — Exercise answers

**L1 — why must `main` be `static`?** Because when the program starts, no objects
exist. The JVM must call it without constructing anything first.

**L4 — why is mate-in-3 worth 99700?** `MATE_BASE - mateIn * 100` =
`100000 - 300` = `99700`. Subtracting the distance makes *closer* mates score
*higher*, so mate-in-1 (99900) beats mate-in-3 — while both stay far above any
centipawn score.

**L5 — `refutation()`** has three readers: `CoachService.buildPrompt` (the model
sees the opponent's best reply), `CoachService.template` (the fallback names it),
and `CoachVerifier.allowedTokens` (so the model may cite it). It is not dead.

**L8 — changing `!=` to `==` in the castling check** breaks **six** tests. The
check now fires exactly when the mover's rights did *not* change, so the four
tests that expect a loss (`losingOneWingIsDetected`, `kingMoveLosesBothWings`,
`movingYourOwnCastlingRookStillCounts`, `castlingRightsAreCheckedWithoutAnEngineLine`)
see nothing, and the two that expect no loss (`quietMoveLosesNothing`,
`opponentLosingARightIsNotTheMoversFault`) see one. `castlingDoesNotCountAsLosingCastling`
still passes, because castling is excluded before the comparison runs.

If you guessed four, look again at the tests that assert `assertFalse`: guessing which tests a change
breaks, then checking, is one of the best ways to find out whether you really
understand a piece of code. Being wrong is the useful part.

**L14 — why `504` for a timeout and `400` for a bad PGN?** `4xx` means *you* sent
something wrong — fixable by the caller. `5xx` means the server failed. A bad PGN
is the caller's to fix; an engine timeout is not.

---

## Where to go next

1. **Finish the course, then read [AGENTS.md](AGENTS.md).** It will make far more
   sense now, and it documents the invariants that are easy to break.
2. **Write a test for something untested.** `Evaluation.render` for mate scores is
   a good first target.
3. **Add a feature.** A new `Motif` is the best-shaped exercise: it touches the
   enum, the detector, a test, the CSS, and `severity.js` — a complete slice of
   the app.
4. **Read the failures.** When `./mvnw test` fails, read the whole message before
   changing anything. Java's errors are verbose but precise, and learning to read
   them is most of learning Java.
