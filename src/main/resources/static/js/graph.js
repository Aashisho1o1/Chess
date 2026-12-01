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
    const defs = svgEl('defs');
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
    this.svg.appendChild(svgEl('line', {
      x1: 0, y1: mid, x2: this.width, y2: mid,
      stroke: 'rgba(255, 255, 255, 0.15)', 'stroke-dasharray': '4 4',
    }));

    if (n === 1) {
      // Only ply 0
      const y0 = this.cpToY(this.plies[0].evalAfterWhiteCp);
      this.svg.appendChild(svgEl('circle', { cx: 0, cy: y0, r: 4, fill: '#ffffff' }));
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
      this.svg.appendChild(svgEl('path', { d: areaD, fill: half.fill, 'clip-path': `url(#${half.clip})` }));
    });

    // Main curve stroke
    this.svg.appendChild(svgEl('path', {
      d: pathD, fill: 'none', stroke: '#38bdf8', 'stroke-width': 2.5, 'stroke-linecap': 'round',
    }));

    // Render Blunder & Mistake Markers. Colour and radius come from the shared
    // severity table, so MISSED_MATE is marked here exactly as the server
    // considers it coachable.
    points.forEach((pt, idx) => {
      const sev = pt.ply.severity;
      if (isCoachable(sev)) {
        const circle = svgEl('circle', {
          cx: pt.x, cy: pt.y, r: severityRadius(sev), fill: severityColor(sev),
          stroke: '#ffffff', 'stroke-width': 1.5,
        });
        const title = svgEl('title');
        title.textContent = `Ply ${idx}: ${pt.ply.san || 'Move'} (${sev}) - Eval: ${pt.ply.evalAfterRender}`;
        circle.appendChild(title);

        this.svg.appendChild(circle);
      }
    });

    // Scrubber line
    this.svg.appendChild(svgEl('line', {
      class: 'graph-scrubber', x1: 0, y1: 0, x2: 0, y2: this.height, stroke: '#facc15', 'stroke-width': 2,
    }));

    // Cursor dot
    this.svg.appendChild(svgEl('circle', {
      class: 'graph-cursor-dot', cx: 0, cy: mid, r: 4.5,
      fill: '#facc15', stroke: '#0d1117', 'stroke-width': 1.5,
    }));

    this.setCursor(this.currentPly);
  }

  setupInteractions() {
    let isDragging = false;

    const handlePointer = (e) => {
      if (!this.plies || this.plies.length <= 1) return;
      const rect = this.svg.getBoundingClientRect();
      const ratio = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width));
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
