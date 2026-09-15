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
        const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
        svg.setAttribute('class', 'piece-svg');
        svg.setAttribute('viewBox', '0 0 45 45');
        const use = document.createElementNS('http://www.w3.org/2000/svg', 'use');
        svg.appendChild(use);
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

  drawArrow(uciMove, type = 'best') {
    if (!this.overlayEl || !uciMove || uciMove.length < 4) return;
    const from = uciMove.slice(0, 2);
    const to = uciMove.slice(2, 4);

    const p1 = this.getSquareCoordinates(from);
    const p2 = this.getSquareCoordinates(to);
    if (!p1 || !p2) return;

    const dx = p2.x - p1.x;
    const dy = p2.y - p1.y;
    const dist = Math.hypot(dx, dy);
    if (dist < 10) return;

    const color = type === 'best' ? '#10b981' : (type === 'blunder' ? '#ef4444' : '#f59e0b');
    const opacity = type === 'best' ? '0.85' : '0.75';

    // Shorten arrow slightly so arrowhead lands cleanly inside target square
    const shortenHead = 28;
    const shortenTail = 16;
    const startX = p1.x + (dx / dist) * shortenTail;
    const startY = p1.y + (dy / dist) * shortenTail;
    const endX = p2.x - (dx / dist) * shortenHead;
    const endY = p2.y - (dy / dist) * shortenHead;

    const markerId = `arrowhead-${type}`;

    // Ensure marker definition exists
    if (!this.overlayEl.querySelector(`#${markerId}`)) {
      const defs = document.createElementNS('http://www.w3.org/2000/svg', 'defs');
      const marker = document.createElementNS('http://www.w3.org/2000/svg', 'marker');
      marker.setAttribute('id', markerId);
      marker.setAttribute('viewBox', '0 0 10 10');
      marker.setAttribute('refX', '6');
      marker.setAttribute('refY', '5');
      marker.setAttribute('markerWidth', '6');
      marker.setAttribute('markerHeight', '6');
      marker.setAttribute('orient', 'auto-start-reverse');

      const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
      path.setAttribute('d', 'M 0 1 L 8 5 L 0 9 z');
      path.setAttribute('fill', color);
      marker.appendChild(path);
      defs.appendChild(marker);
      this.overlayEl.appendChild(defs);
    }

    const line = document.createElementNS('http://www.w3.org/2000/svg', 'line');
    line.setAttribute('x1', startX);
    line.setAttribute('y1', startY);
    line.setAttribute('x2', endX);
    line.setAttribute('y2', endY);
    line.setAttribute('stroke', color);
    line.setAttribute('stroke-width', '14');
    line.setAttribute('stroke-linecap', 'round');
    line.setAttribute('stroke-opacity', opacity);
    line.setAttribute('marker-end', `url(#${markerId})`);

    this.overlayEl.appendChild(line);
  }
}
