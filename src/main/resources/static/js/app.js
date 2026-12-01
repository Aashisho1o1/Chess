/**
 * Main Application Controller for Chess Coach.
 * Synchronizes Board, Evaluation Bar, Graph, Notation, and Coach Cards.
 */

const OPERA_GAME_PGN = `[Event "A Night at the Opera"]
[Site "Paris FRA"]
[Date "1858.10.21"]
[White "Paul Morphy"]
[Black "Duke Karl"]
[Result "1-0"]

1.e4 e5 2.Nf3 d6 3.d4 Bg4 4.dxe5 Bxf3 5.Qxf3 dxe5 6.Bc4 Nf6 7.Qb3 Qe7 8.Nc3 c6 9.Bg5 b5 10.Nxb5 cxb5 11.Bxb5+ Nbd7 12.O-O-O Rd8 13.Rxd7 Rxd7 14.Rd1 Qe6 15.Bxd7+ Nxd7 16.Qb8+ Nxb8 17.Rd8# 1-0`;

class App {
  constructor() {
    this.plies = [];
    this.currentPly = 0;
    this.totalPlies = 0;
    this.metadata = { white: '?', black: '?', result: '*' };
    this.blunderIndices = [];
    this.autoplayTimer = null;
    this.eventSource = null;

    this.board = new ChessBoard(
      document.getElementById('board-grid'),
      document.getElementById('board-overlay')
    );

    this.graph = new EvalGraph(
      document.getElementById('eval-graph-svg'),
      (targetPly) => this.jumpToPly(targetPly, true)
    );

    this.initElements();
    this.bindEvents();
    this.checkEngineHealth();

    // Automatically stream the Opera Game on launch
    this.startAnalysis(OPERA_GAME_PGN, 14);
  }

  initElements() {
    this.whiteNameEl = document.getElementById('white-player-name');
    this.blackNameEl = document.getElementById('black-player-name');
    this.gameResultEl = document.getElementById('game-result-badge');
    this.evalBarFill = document.getElementById('eval-bar-fill');
    this.evalWhiteText = document.getElementById('eval-white-text');
    this.evalBlackText = document.getElementById('eval-black-text');

    this.progressBar = document.getElementById('stream-progress-bar');
    this.progressToast = document.getElementById('stream-status-toast');

    // Controls
    this.btnFirst = document.getElementById('btn-first');
    this.btnPrev = document.getElementById('btn-prev');
    this.btnPlay = document.getElementById('btn-play');
    this.btnNext = document.getElementById('btn-next');
    this.btnLast = document.getElementById('btn-last');
    this.btnFlip = document.getElementById('btn-flip');

    // Coach Card
    this.coachMovePlayed = document.getElementById('coach-move-played');
    this.coachSeverityBadge = document.getElementById('coach-severity-badge');
    this.coachLossValue = document.getElementById('coach-loss-value');
    this.coachBestMove = document.getElementById('coach-best-move');
    this.coachMotifsContainer = document.getElementById('coach-motifs-container');
    this.coachNarrativeText = document.getElementById('coach-narrative-text');
    this.coachStatusBadge = document.getElementById('coach-status-badge');
    this.btnNextBlunder = document.getElementById('btn-next-blunder');

    // Notation
    this.notationTbody = document.getElementById('notation-tbody');

    // Modal
    this.modalOverlay = document.getElementById('import-modal');
    this.pgnTextarea = document.getElementById('pgn-input');
    this.depthSlider = document.getElementById('depth-slider');
    this.depthValue = document.getElementById('depth-display');
    this.modalError = document.getElementById('modal-error');
  }

  bindEvents() {
    // Navigation Buttons
    this.btnFirst.addEventListener('click', () => this.jumpToPly(0, true));
    this.btnPrev.addEventListener('click', () => this.prevPly(true));
    this.btnPlay.addEventListener('click', () => this.toggleAutoplay());
    this.btnNext.addEventListener('click', () => this.nextPly(true));
    this.btnLast.addEventListener('click', () => this.jumpToPly(this.plies.length - 1, true));
    this.btnFlip.addEventListener('click', () => {
      this.board.flip();
      this.updateArrows();
    });

    if (this.btnNextBlunder) {
      this.btnNextBlunder.addEventListener('click', () => this.jumpToNextBlunder());
    }

    // Keyboard navigation
    window.addEventListener('keydown', (e) => {
      // Cmd/Ctrl+F is the browser's find, and the modal owns its own keys.
      if (e.metaKey || e.ctrlKey || e.altKey || this.modalOverlay.classList.contains('open')) return;

      if (e.key === 'ArrowLeft') {
        e.preventDefault();
        this.prevPly(true);
      } else if (e.key === 'ArrowRight') {
        e.preventDefault();
        this.nextPly(true);
      } else if (e.key === 'Home') {
        e.preventDefault();
        this.jumpToPly(0, true);
      } else if (e.key === 'End') {
        e.preventDefault();
        this.jumpToPly(this.plies.length - 1, true);
      } else if (e.key === ' ' || e.code === 'Space') {
        e.preventDefault();
        this.toggleAutoplay();
      } else if (e.key === 'f' || e.key === 'F') {
        this.board.flip();
        this.updateArrows();
      }
    });

    // Modal triggers
    document.getElementById('btn-open-modal').addEventListener('click', () => {
      this.modalOverlay.classList.add('open');
      this.modalError.style.display = 'none';
    });
    document.getElementById('btn-close-modal').addEventListener('click', () => {
      this.modalOverlay.classList.remove('open');
    });
    document.getElementById('btn-load-opera-preset').addEventListener('click', () => {
      this.pgnTextarea.value = OPERA_GAME_PGN;
    });
    this.depthSlider.addEventListener('input', (e) => {
      this.depthValue.textContent = e.target.value;
    });
    document.getElementById('btn-start-analysis').addEventListener('click', () => {
      const pgn = this.pgnTextarea.value.trim();
      if (!pgn) {
        this.showModalError('Please enter a PGN.');
        return;
      }
      const depth = parseInt(this.depthSlider.value, 10) || 14;
      this.modalOverlay.classList.remove('open');
      this.startAnalysis(pgn, depth);
    });
  }

  showModalError(msg) {
    this.modalError.textContent = msg;
    this.modalError.style.display = 'block';
  }

  async checkEngineHealth() {
    // Report what the pool actually says. The previous version fetched health,
    // discarded the body, and printed a hardcoded engine version and worker
    // count -- so a dead pool still advertised three live workers.
    const el = document.getElementById('engine-status-text');
    try {
      const res = await fetch('/actuator/health');
      const data = await res.json();
      const pool = data.components && data.components.enginePool;
      const d = pool && pool.details;
      document.querySelector('.status-dot').classList.toggle('down', !(d && d.engines));
      if (!d) {
        el.textContent = res.ok ? 'Engine ready' : 'Engine unavailable';
        return;
      }
      if (!d.engines) {
        el.textContent = 'Engine unavailable';
      } else {
        el.textContent =
          `Stockfish • ${d.available}/${d.engines} workers free${d.degraded ? ' (degraded)' : ''}`;
      }
    } catch (_) {
      el.textContent = 'Engine standby';
      document.querySelector('.status-dot').classList.add('down');
    }
  }

  async startAnalysis(pgn, depth = 14) {
    if (this.autoplayTimer) this.stopAutoplay();
    if (this.eventSource) {
      this.eventSource.close();
      this.eventSource = null;
    }

    this.progressBar.style.width = '5%';
    this.progressToast.style.display = 'block';
    this.progressToast.textContent = `Connecting to Stockfish engine (Depth ${depth})...`;

    // Hand the PGN over by POST and stream against the id it returns.
    // EventSource can only GET, and a real annotated game in a query string
    // exceeds the server's 8KB header limit long before the 100KB the API
    // accepts -- the request failed before any analysis was attempted.
    let session;
    try {
      const res = await fetch('/api/v1/analyse/session', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ pgn, depth, rating: 1200, coaching: true }),
      });
      const body = await res.json().catch(() => ({}));
      if (!res.ok) {
        this.failAnalysis(body.message || `Could not start analysis (HTTP ${res.status}).`);
        return;
      }
      session = body.session;
    } catch (_) {
      this.failAnalysis('Could not reach the analysis service.');
      return;
    }

    this.eventSource = new EventSource(
      `/api/v1/analyse/stream?session=${encodeURIComponent(session)}`
    );

    this.eventSource.addEventListener('init', (e) => {
      const data = JSON.parse(e.data);
      this.metadata = data.headers || {};
      this.totalPlies = data.totalPlies || 0;

      this.whiteNameEl.textContent = this.metadata.white || 'White';
      this.blackNameEl.textContent = this.metadata.black || 'Black';
      this.gameResultEl.textContent = this.metadata.result || '*';

      // Reset only now: a PGN that fails to parse leaves the previous game on screen.
      this.plies = [data.ply0];
      this.currentPly = 0;
      this.blunderIndices = [];
      this.graph.setData(this.plies, 0);
      this.jumpToPly(0, false);
      this.initNotationRows(this.totalPlies);
    });

    this.eventSource.addEventListener('ply', (e) => {
      const plyDto = JSON.parse(e.data);
      this.plies.push(plyDto);

      if (isCoachable(plyDto.severity)) {
        this.blunderIndices.push(plyDto.ply);
      }

      // Update progress
      const pct = Math.round((plyDto.ply / (this.totalPlies || 1)) * 100);
      this.progressBar.style.width = `${pct}%`;
      this.progressToast.textContent = `Analyzing ply ${plyDto.ply}/${this.totalPlies} (${plyDto.mover} ${plyDto.san}) • ${pct}%`;

      // Update notation row
      this.updateNotationCell(plyDto);

      // Update graph
      this.graph.setData(this.plies, this.currentPly);

      // If at start, jump with incoming moves to show live progression
      if (this.currentPly === this.plies.length - 2) {
        this.jumpToPly(this.plies.length - 1, true);
      }
    });

    this.eventSource.addEventListener('complete', () => {
      this.progressToast.textContent = `Analysis complete. ${this.plies.length - 1} plies evaluated.`;
      setTimeout(() => {
        this.progressToast.style.display = 'none';
        this.progressBar.style.width = '0%';
      }, 1500);

      this.eventSource.close();
      this.eventSource = null;

      // Jump to first blunder if available, else starting position
      if (this.blunderIndices.length > 0) {
        this.jumpToPly(this.blunderIndices[0], true);
      }
    });

    // This one listener receives BOTH the server's named "error" event (which
    // carries a message) and EventSource's own transport error (which does
    // not). Ignoring e.data meant every server-side failure -- bad PGN, engine
    // down, at capacity -- was reported as a generic connection problem.
    this.eventSource.addEventListener('error', (e) => {
      let message = 'Engine analysis connection failed.';
      if (e && typeof e.data === 'string' && e.data) {
        try {
          const payload = JSON.parse(e.data);
          if (payload && payload.message) message = payload.message;
        } catch (_) {
          message = e.data;
        }
      }
      this.failAnalysis(message);
    });
  }

  failAnalysis(message) {
    this.progressToast.style.display = 'block';
    this.progressToast.textContent = message;
    this.progressBar.style.width = '0%';
    if (this.eventSource) {
      this.eventSource.close();
      this.eventSource = null;
    }
  }

  initNotationRows(totalPlies) {
    this.notationTbody.innerHTML = '';
    const numMoves = Math.ceil(totalPlies / 2);

    for (let m = 1; m <= numMoves; m++) {
      const tr = document.createElement('tr');
      tr.id = `move-row-${m}`;
      tr.innerHTML = `
        <td style="color: var(--text-faint); font-weight: 600; width: 36px;">${m}.</td>
        <td id="cell-ply-${(m - 1) * 2 + 1}"></td>
        <td id="cell-ply-${(m - 1) * 2 + 2}"></td>
      `;
      this.notationTbody.appendChild(tr);
    }
  }

  updateNotationCell(plyDto) {
    const cell = document.getElementById(`cell-ply-${plyDto.ply}`);
    if (!cell) return;

    const span = document.createElement('div');
    span.className = 'move-cell';
    span.dataset.ply = plyDto.ply;

    const dotColor = severityColor(plyDto.severity);

    span.innerHTML = `
      <span>${plyDto.san}</span>
      ${dotColor ? `<span class="mini-sev-dot" style="background: ${dotColor};" title="${plyDto.severity}"></span>` : ''}
    `;

    span.addEventListener('click', () => this.jumpToPly(plyDto.ply, true));
    cell.innerHTML = '';
    cell.appendChild(span);
  }

  jumpToPly(targetPly, playSound = false) {
    if (!this.plies || this.plies.length === 0) return;
    const plyIdx = Math.max(0, Math.min(this.plies.length - 1, targetPly));
    this.currentPly = plyIdx;

    const p = this.plies[plyIdx];

    // 1. Board state
    this.board.setPosition(p.fenAfter, p.uci, playSound, p.severity, p.san);
    this.updateArrows();

    // 2. Eval bar
    this.updateEvalBar(p);

    // 3. Coach card
    this.updateCoachCard(p);

    // 4. Graph cursor
    this.graph.setCursor(plyIdx);

    // 5. Notation active highlight
    document.querySelectorAll('.move-cell.active-ply').forEach((el) => el.classList.remove('active-ply'));
    const activeCell = document.querySelector(`.move-cell[data-ply="${plyIdx}"]`);
    if (activeCell) {
      activeCell.classList.add('active-ply');
      activeCell.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
    }

    // Button states
    this.btnFirst.disabled = plyIdx === 0;
    this.btnPrev.disabled = plyIdx === 0;
    this.btnNext.disabled = plyIdx === this.plies.length - 1;
    this.btnLast.disabled = plyIdx === this.plies.length - 1;
  }

  updateArrows() {
    this.board.clearArrows();
    const p = this.plies[this.currentPly];
    if (!p) return;

    if (p.bestUci) this.board.drawArrow(p.bestUci);
  }

  updateEvalBar(p) {
    const cp = p.evalAfterWhiteCp || 0;
    // Sigmoid percentage for bar height
    const factor = Math.atan(cp / 600) / (Math.PI / 2); // -1.0 to 1.0
    const pct = 50 + factor * 46; // 4% to 96%
    const clampedPct = Math.max(3, Math.min(97, pct));

    this.evalBarFill.style.height = `${clampedPct}%`;

    const text = isCheckmate(p) ? '#' : p.evalAfterRender;
    this.evalWhiteText.textContent = cp >= 0 ? text : '';
    this.evalBlackText.textContent = cp < 0 ? text : '';
  }

  updateCoachCard(p) {
    if (this.currentPly === 0) {
      this.coachMovePlayed.textContent = 'Starting Position';
      this.coachSeverityBadge.textContent = 'OPENING';
      this.coachSeverityBadge.className = 'severity-pill sev-BEST';
      this.coachLossValue.textContent = '0 cp';
      this.coachBestMove.textContent = '—';
      this.coachMotifsContainer.innerHTML = '';
      this.coachNarrativeText.textContent = 'Initial board position. Game has not yet started.';
      this.coachStatusBadge.textContent = 'Engine Ready';
      this.coachStatusBadge.className = 'coach-badge';
      return;
    }

    this.coachMovePlayed.textContent = `${p.mover} played ${p.san}`;
    this.coachSeverityBadge.textContent = p.severity;
    this.coachSeverityBadge.className = `severity-pill sev-${p.severity}`;

    this.coachLossValue.textContent = formatLoss(p.lossCp);
    this.coachBestMove.textContent = p.bestSan || p.bestUci || '—';

    // Motifs as labels, plus one practice link (also shown when no motif was found).
    this.coachMotifsContainer.innerHTML = '';
    p.motifs.forEach((motif) => {
      const badge = document.createElement('span');
      badge.className = 'motif-badge';
      // Global regex: replace('_', ' ') would only swap the FIRST underscore.
      badge.textContent = `🎯 ${motif.replace(/_/g, ' ')}`;
      this.coachMotifsContainer.appendChild(badge);
    });
    if (p.coaching) {
      const a = document.createElement('a');
      a.className = 'motif-badge';
      a.href = p.coaching.practiceUrl;
      a.target = '_blank';
      a.rel = 'noopener noreferrer';
      a.textContent = 'Practice ↗';
      this.coachMotifsContainer.appendChild(a);
    }

    // Coach narrative
    if (p.coaching && p.coaching.text) {
      this.coachNarrativeText.textContent = p.coaching.text;
      this.coachStatusBadge.textContent = p.coaching.verified ? '✓ Verified Grounded' : 'Deterministic Fallback';
      this.coachStatusBadge.className = `coach-badge ${p.coaching.verified ? 'verified' : ''}`;
    } else {
      if (p.terminal) {
        this.coachNarrativeText.textContent = isCheckmate(p)
          ? `Checkmate delivered. ${p.mover} wins the game.`
          : 'Stalemate. The game is drawn.';
      } else if (p.severity === 'BEST') {
        this.coachNarrativeText.textContent = `Accurate move by ${p.mover}. Preserves optimal evaluation.`;
      } else {
        this.coachNarrativeText.textContent = `Move played maintains the game position.`;
      }
      this.coachStatusBadge.textContent = 'Deterministic Engine Verification';
      this.coachStatusBadge.className = 'coach-badge';
    }
  }

  jumpToNextBlunder() {
    const nextIdx = this.blunderIndices.find((idx) => idx > this.currentPly);
    if (nextIdx !== undefined) {
      this.jumpToPly(nextIdx, true);
    } else if (this.blunderIndices.length > 0) {
      // Loop back to first blunder
      this.jumpToPly(this.blunderIndices[0], true);
    }
  }

  prevPly(playSound = false) {
    if (this.currentPly > 0) {
      this.jumpToPly(this.currentPly - 1, playSound);
    }
  }

  nextPly(playSound = false) {
    if (this.currentPly < this.plies.length - 1) {
      this.jumpToPly(this.currentPly + 1, playSound);
    }
  }

  toggleAutoplay() {
    if (this.autoplayTimer) {
      this.stopAutoplay();
    } else {
      this.startAutoplay();
    }
  }

  startAutoplay() {
    this.btnPlay.textContent = '⏸';
    this.autoplayTimer = setInterval(() => {
      if (this.currentPly < this.plies.length - 1) {
        this.nextPly(true);
      } else {
        this.stopAutoplay();
      }
    }, 900);
  }

  stopAutoplay() {
    if (this.autoplayTimer) {
      clearInterval(this.autoplayTimer);
      this.autoplayTimer = null;
      this.btnPlay.textContent = '▶';
    }
  }
}

/** Terminal plies are checkmate or stalemate; SAN marks mate with '#'. */
function isCheckmate(p) {
  return p.terminal && p.san.endsWith('#');
}

// Instantiate on DOM load
window.addEventListener('DOMContentLoaded', () => {
  window.chessCoachApp = new App();
});
