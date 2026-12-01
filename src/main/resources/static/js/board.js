/** Create an SVG element with attributes. Also used by graph.js (loaded after this file). */
function svgEl(tag, attrs = {}) {
  const el = document.createElementNS('http://www.w3.org/2000/svg', tag);
  for (const [name, value] of Object.entries(attrs)) el.setAttribute(name, value);
  return el;
}

/**
 * Ultra-responsive ChessBoard renderer using pre-allocated DOM pool.
 * No DOM recreation during move scrubbing; O(1) attribute flips.
 */
class ChessBoard {
  constructor(boardElement, overlayElement) {
    this.boardEl = boardElement;
    this.overlayEl = overlayElement;
    this.flipped = false;
    this.squares = new Map(); // "e4" -> DOM element
    this.currentFen = null;
    this.lastMove = null;
    this.lastSeverity = null;
    this.lastSan = null;
    this.audioCtx = null;

    this.initBoardDom();
    this.initAudio();
  }

  initAudio() {
    const startAudio = () => {
      if (!this.audioCtx) {
        const AudioContext = window.AudioContext || window.webkitAudioContext;
        if (AudioContext) this.audioCtx = new AudioContext();
      }
      window.removeEventListener('click', startAudio);
      window.removeEventListener('keydown', startAudio);
    };
    window.addEventListener('click', startAudio, { once: true });
    window.addEventListener('keydown', startAudio, { once: true });
  }

  playSound(type) {
    if (!this.audioCtx || this.audioCtx.state !== 'running') return;
    const ctx = this.audioCtx;
    const now = ctx.currentTime;

    if (type === 'blunder') {
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      osc.type = 'sawtooth';
      osc.frequency.setValueAtTime(140, now);
      osc.frequency.exponentialRampToValueAtTime(90, now + 0.18);
      gain.gain.setValueAtTime(0.12, now);
      gain.gain.exponentialRampToValueAtTime(0.001, now + 0.18);
      osc.connect(gain);
      gain.connect(ctx.destination);
      osc.start(now);
      osc.stop(now + 0.18);
    } else {
      // Crisp mechanical chess piece click
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      osc.type = 'triangle';
      osc.frequency.setValueAtTime(type === 'capture' ? 420 : 320, now);
      osc.frequency.exponentialRampToValueAtTime(120, now + 0.05);
      gain.gain.setValueAtTime(0.15, now);
      gain.gain.exponentialRampToValueAtTime(0.001, now + 0.05);
      osc.connect(gain);
      gain.connect(ctx.destination);
      osc.start(now);
      osc.stop(now + 0.05);
    }
  }

  initBoardDom() {
    this.boardEl.innerHTML = '';
    this.squares.clear();

    for (let r = 0; r < 8; r++) {
      for (let c = 0; c < 8; c++) {
        const file = this.flipped ? 7 - c : c;
        const rank = this.flipped ? r : 7 - r;
        const squareName = String.fromCharCode(97 + file) + (rank + 1);
        const isDark = (file + rank) % 2 === 0;

        const sq = document.createElement('div');
        sq.className = `square ${isDark ? 'dark' : 'light'}`;
        sq.dataset.square = squareName;
        sq.dataset.file = file;
        sq.dataset.rank = rank;

        // Vector piece carrier
        const svg = svgEl('svg', { class: 'piece-svg', viewBox: '0 0 45 45' });
        svg.appendChild(svgEl('use'));
        sq.appendChild(svg);

        // Coordinate labels
        if (c === 0) {
          const rankLabel = document.createElement('span');
          rankLabel.className = 'coord rank-coord';
          rankLabel.textContent = rank + 1;
          sq.appendChild(rankLabel);
        }
        if (r === 7) {
          const fileLabel = document.createElement('span');
          fileLabel.className = 'coord file-coord';
          fileLabel.textContent = String.fromCharCode(97 + file);
          sq.appendChild(fileLabel);
        }

        this.boardEl.appendChild(sq);
        this.squares.set(squareName, sq);
      }
    }
  }

  flip() {
    this.flipped = !this.flipped;
    this.initBoardDom();
    if (this.currentFen) {
      // Severity and SAN must be replayed too, or flipping the board silently
      // drops the blunder highlight on the square you flipped to look at.
      this.setPosition(this.currentFen, this.lastMove, false, this.lastSeverity, this.lastSan);
    }
  }

  setPosition(fen, lastMoveUci = null, playAudio = false, severity = null, san = null) {
    if (!fen) return;

    // Parse FEN piece placement
    const placement = fen.split(' ')[0];
    const rows = placement.split('/');
    if (rows.length !== 8) return; // malformed FEN: leave the last good position up

    this.currentFen = fen;
    this.lastMove = lastMoveUci;
    this.lastSeverity = severity;
    this.lastSan = san;

    const boardState = {};

    for (let r = 0; r < 8; r++) {
      const rankNum = 8 - r;
      let fileIdx = 0;
      for (const ch of rows[r]) {
        if (ch >= '1' && ch <= '8') {
          fileIdx += parseInt(ch, 10);
        } else {
          const sq = String.fromCharCode(97 + fileIdx) + rankNum;
          boardState[sq] = ch;
          fileIdx++;
        }
      }
    }

    // Update all 64 squares in place
    this.squares.forEach((sqEl, sqName) => {
      const piece = boardState[sqName];
      const use = sqEl.querySelector('use');
      if (piece) {
        use.setAttribute('href', `#piece-${piece}`);
        sqEl.dataset.piece = piece;
      } else {
        use.removeAttribute('href');
        delete sqEl.dataset.piece;
      }
      sqEl.classList.remove('last-move-from', 'last-move-to', 'blunder-sq');
    });

    // Captures are read off the SAN, which marks every one of them with an 'x'
    // -- en passant included. Testing the destination square of the board AFTER
    // the move is always true (the mover's own piece is standing there), so the
    // capture sound played on every single move and the quiet sound was dead code.
    const isCapture = typeof san === 'string' && san.indexOf('x') !== -1;

    // Highlight last move
    if (lastMoveUci && lastMoveUci.length >= 4) {
      const from = lastMoveUci.slice(0, 2);
      const to = lastMoveUci.slice(2, 4);
      const fromEl = this.squares.get(from);
      const toEl = this.squares.get(to);

      if (fromEl) fromEl.classList.add('last-move-from');
      if (toEl) {
        toEl.classList.add('last-move-to');
        if (isCoachable(severity)) {
          toEl.classList.add('blunder-sq');
        }
      }
    }

    if (playAudio) {
      if (isCoachable(severity)) {
        this.playSound('blunder');
      } else if (isCapture) {
        this.playSound('capture');
      } else {
        this.playSound('move');
      }
    }
  }

  getSquareCoordinates(sqName) {
    if (!sqName || sqName.length < 2) return null;
    const file = sqName.charCodeAt(0) - 97; // 0..7
    const rank = parseInt(sqName[1], 10) - 1; // 0..7

    const col = this.flipped ? 7 - file : file;
    const row = this.flipped ? rank : 7 - rank;

    // 800x800 coordinate space for SVG overlay
    return {
      x: col * 100 + 50,
      y: row * 100 + 50
    };
  }

  clearArrows() {
    if (this.overlayEl) {
      this.overlayEl.innerHTML = '';
    }
  }

  /** The engine's best move as a green arrow on the 800x800 overlay. */
  drawArrow(uciMove) {
    const p1 = this.getSquareCoordinates(uciMove.slice(0, 2));
    const p2 = this.getSquareCoordinates(uciMove.slice(2, 4));
    const dx = p2.x - p1.x;
    const dy = p2.y - p1.y;
    const dist = Math.hypot(dx, dy);
    const color = '#10b981';

    if (!this.overlayEl.querySelector('#arrowhead')) {
      const marker = svgEl('marker', {
        id: 'arrowhead', viewBox: '0 0 10 10', refX: 6, refY: 5,
        markerWidth: 6, markerHeight: 6, orient: 'auto-start-reverse',
      });
      marker.appendChild(svgEl('path', { d: 'M 0 1 L 8 5 L 0 9 z', fill: color }));
      const defs = svgEl('defs');
      defs.appendChild(marker);
      this.overlayEl.appendChild(defs);
    }

    // Shorten both ends so the arrowhead lands cleanly inside the target square.
    const tail = 16, head = 28;
    this.overlayEl.appendChild(svgEl('line', {
      x1: p1.x + (dx / dist) * tail, y1: p1.y + (dy / dist) * tail,
      x2: p2.x - (dx / dist) * head, y2: p2.y - (dy / dist) * head,
      stroke: color, 'stroke-width': 14, 'stroke-linecap': 'round',
      'stroke-opacity': 0.85, 'marker-end': 'url(#arrowhead)',
    }));
  }
}
