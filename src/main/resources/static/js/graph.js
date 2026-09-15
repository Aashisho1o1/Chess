/**
 * Interactive SVG Evaluation Sparkline & Advantage Curve.
 * Supports live SSE stream appending, blunder markers, and scrubbing.
 */
class EvalGraph {
  constructor(svgElement, onSeekCallback) {
    this.svg = svgElement;
    this.onSeek = onSeekCallback;
    this.plies = [];
    this.currentPly = 0;
    this.width = 1000;
    this.height = 160;

    this.initSvgDefs();
    this.setupInteractions();
  }

  initSvgDefs() {
    this.svg.setAttribute('viewBox', `0 0 ${this.width} ${this.height}`);
    this.svg.setAttribute('preserveAspectRatio', 'none');
  }

  setData(plies, currentPly = 0) {
    this.plies = plies || [];
    this.currentPly = currentPly;
    this.render();
  }

  setCursor(ply) {
    this.currentPly = ply;
    const scrubber = this.svg.querySelector('.graph-scrubber');
    const dot = this.svg.querySelector('.graph-cursor-dot');
    if (!scrubber || this.plies.length <= 1) return;

    const x = (ply / (this.plies.length - 1)) * this.width;
    const item = this.plies[ply];
    const y = this.cpToY(item ? item.evalAfterWhiteCp : 0);

    scrubber.setAttribute('x1', x);
    scrubber.setAttribute('x2', x);
    if (dot) {
      dot.setAttribute('cx', x);
      dot.setAttribute('cy', y);
    }
  }

  cpToY(cp) {
    const mid = this.height / 2;
    // Sigmoid mapping: 600cp (~6 pawns) fills ~70% of graph; mates near borders
    const clamped = Math.max(-100000, Math.min(100000, cp || 0));
    const factor = Math.atan(clamped / 600) / (Math.PI / 2); // -1.0 to +1.0
    // White is positive (above mid, so smaller Y)
    return mid - factor * (mid * 0.88);
  }

  render() {
    this.svg.innerHTML = '';
    const n = this.plies.length;
    if (n === 0) return;

    const mid = this.height / 2;

    // Gradient definitions, plus the clips that make blackGrad reachable.
    const defs = document.createElementNS('http://www.w3.org/2000/svg', 'defs');
    defs.innerHTML = `
      <linearGradient id="whiteGrad" x1="0" y1="0" x2="0" y2="1">
        <stop offset="0%" stop-color="#10b981" stop-opacity="0.35"/>
        <stop offset="100%" stop-color="#10b981" stop-opacity="0.0"/>
      </linearGradient>
      <linearGradient id="blackGrad" x1="0" y1="0" x2="0" y2="1">
        <stop offset="0%" stop-color="#ef4444" stop-opacity="0.0"/>
        <stop offset="100%" stop-color="#ef4444" stop-opacity="0.35"/>
      </linearGradient>
      <clipPath id="clipAboveMid">
        <rect x="0" y="0" width="${this.width}" height="${mid}"/>
      </clipPath>
      <clipPath id="clipBelowMid">
        <rect x="0" y="${mid}" width="${this.width}" height="${this.height - mid}"/>
      </clipPath>
    `;
    this.svg.appendChild(defs);

    // Midline (equality = 0.00)
    const midLine = document.createElementNS('http://www.w3.org/2000/svg', 'line');
    midLine.setAttribute('x1', '0');
    midLine.setAttribute('y1', mid);
    midLine.setAttribute('x2', this.width);
    midLine.setAttribute('y2', mid);
    midLine.setAttribute('stroke', 'rgba(255, 255, 255, 0.15)');
    midLine.setAttribute('stroke-dasharray', '4 4');
    this.svg.appendChild(midLine);

    if (n === 1) {
      // Only ply 0
      const y0 = this.cpToY(this.plies[0].evalAfterWhiteCp);
      const dot = document.createElementNS('http://www.w3.org/2000/svg', 'circle');
      dot.setAttribute('cx', '0');
      dot.setAttribute('cy', y0);
      dot.setAttribute('r', '4');
      dot.setAttribute('fill', '#ffffff');
      this.svg.appendChild(dot);
      return;
    }

    // Compute coordinates
    const points = [];
    for (let i = 0; i < n; i++) {
      const x = (i / (n - 1)) * this.width;
      const y = this.cpToY(this.plies[i].evalAfterWhiteCp);
      points.push({ x, y, ply: this.plies[i] });
    }

    // Build path
    let pathD = `M ${points[0].x} ${points[0].y}`;
    for (let i = 1; i < points.length; i++) {
      pathD += ` L ${points[i].x} ${points[i].y}`;
    }

    // Area fill, in two halves. A single path filled with whiteGrad painted
    // Black's winning stretches in White's colour and left blackGrad defined
    // but never referenced -- the chart said "White is better" on both sides of
    // the equality line.
    const areaD = `${pathD} L ${this.width} ${mid} L 0 ${mid} Z`;
    [
      { clip: 'clipAboveMid', fill: 'url(#whiteGrad)' },
      { clip: 'clipBelowMid', fill: 'url(#blackGrad)' },
    ].forEach((half) => {
      const areaPath = document.createElementNS('http://www.w3.org/2000/svg', 'path');
      areaPath.setAttribute('d', areaD);
      areaPath.setAttribute('fill', half.fill);
      areaPath.setAttribute('clip-path', `url(#${half.clip})`);
      this.svg.appendChild(areaPath);
    });

    // Main curve stroke
    const curve = document.createElementNS('http://www.w3.org/2000/svg', 'path');
    curve.setAttribute('d', pathD);
    curve.setAttribute('fill', 'none');
    curve.setAttribute('stroke', '#38bdf8');
    curve.setAttribute('stroke-width', '2.5');
    curve.setAttribute('stroke-linecap', 'round');
    this.svg.appendChild(curve);

    // Render Blunder & Mistake Markers. Colour and radius come from the shared
    // severity table, so MISSED_MATE is marked here exactly as the server
    // considers it coachable.
    points.forEach((pt, idx) => {
      const sev = pt.ply.severity;
      if (isCoachable(sev)) {
        const circle = document.createElementNS('http://www.w3.org/2000/svg', 'circle');
        circle.setAttribute('cx', pt.x);
        circle.setAttribute('cy', pt.y);
        circle.setAttribute('r', String(severityRadius(sev)));
        circle.setAttribute('fill', severityColor(sev));
        circle.setAttribute('stroke', '#ffffff');
        circle.setAttribute('stroke-width', '1.5');
        circle.setAttribute('class', 'blunder-marker');
        circle.dataset.ply = idx;

        const title = document.createElementNS('http://www.w3.org/2000/svg', 'title');
        title.textContent = `Ply ${idx}: ${pt.ply.san || 'Move'} (${sev}) - Eval: ${pt.ply.evalAfterRender}`;
        circle.appendChild(title);

        this.svg.appendChild(circle);
      }
    });

    // Scrubber line
    const scrubber = document.createElementNS('http://www.w3.org/2000/svg', 'line');
    scrubber.setAttribute('class', 'graph-scrubber');
    scrubber.setAttribute('x1', '0');
    scrubber.setAttribute('y1', '0');
    scrubber.setAttribute('x2', '0');
    scrubber.setAttribute('y2', this.height);
    scrubber.setAttribute('stroke', '#facc15');
    scrubber.setAttribute('stroke-width', '2');
    this.svg.appendChild(scrubber);

    // Cursor dot
    const cursorDot = document.createElementNS('http://www.w3.org/2000/svg', 'circle');
    cursorDot.setAttribute('class', 'graph-cursor-dot');
    cursorDot.setAttribute('cx', '0');
    cursorDot.setAttribute('cy', mid);
    cursorDot.setAttribute('r', '4.5');
    cursorDot.setAttribute('fill', '#facc15');
    cursorDot.setAttribute('stroke', '#0d1117');
    cursorDot.setAttribute('stroke-width', '1.5');
    this.svg.appendChild(cursorDot);

    this.setCursor(this.currentPly);
  }

  setupInteractions() {
    let isDragging = false;

    const handlePointer = (e) => {
      if (!this.plies || this.plies.length <= 1) return;
      const rect = this.svg.getBoundingClientRect();
      const clientX = e.clientX || (e.touches && e.touches[0] ? e.touches[0].clientX : 0);
      const ratio = Math.max(0, Math.min(1, (clientX - rect.left) / rect.width));
      const targetPly = Math.round(ratio * (this.plies.length - 1));
      if (this.onSeek) {
        this.onSeek(targetPly);
      }
    };

    this.svg.addEventListener('pointerdown', (e) => {
      isDragging = true;
      this.svg.setPointerCapture(e.pointerId);
      handlePointer(e);
    });

    this.svg.addEventListener('pointermove', (e) => {
      if (isDragging) {
        handlePointer(e);
      }
    });

    this.svg.addEventListener('pointerup', (e) => {
      if (isDragging) {
        isDragging = false;
        try { this.svg.releasePointerCapture(e.pointerId); } catch (_) {}
      }
    });

    this.svg.addEventListener('pointercancel', () => {
      isDragging = false;
    });
  }
}
