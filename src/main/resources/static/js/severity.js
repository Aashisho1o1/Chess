/**
 * The single source of truth for what each engine severity means to the UI.
 *
 * This file exists because the answer used to be copied into four places --
 * the blunder index, the notation dots, the board highlight and the graph
 * markers -- and every copy listed MISTAKE/BLUNDER/ALLOWS_MATE while the server
 * also coaches MISSED_MATE. A missed forced mate therefore produced a coaching
 * card that nothing in the interface would navigate you to.
 */
const SEVERITY = {
  BEST:        { coachable: false, color: null,                      radius: 0 },
  GOOD:        { coachable: false, color: null,                      radius: 0 },
  IMPRECISE:   { coachable: false, color: null,                      radius: 0 },
  INACCURACY:  { coachable: false, color: 'var(--sev-inaccuracy)',   radius: 3.5 },
  MISTAKE:     { coachable: true,  color: 'var(--sev-mistake)',      radius: 4 },
  BLUNDER:     { coachable: true,  color: 'var(--sev-blunder)',      radius: 5 },
  ALLOWS_MATE: { coachable: true,  color: 'var(--sev-mate)',         radius: 5.5 },
  MISSED_MATE: { coachable: true,  color: 'var(--sev-mate)',         radius: 5 },
};

/** Severities the server sends a coaching card for. Keep in step with Severity.worthCoaching(). */
function isCoachable(severity) {
  return Boolean(SEVERITY[severity] && SEVERITY[severity].coachable);
}

/** Marker colour, or null for severities that should not be marked at all. */
function severityColor(severity) {
  return (SEVERITY[severity] || {}).color || null;
}

function severityRadius(severity) {
  return (SEVERITY[severity] || {}).radius || 4;
}

/**
 * Centipawn loss for display. Above the mate threshold the number is a mate
 * DISTANCE on the unified axis, so "-99633 cp" is not a quantity of anything a
 * human can act on -- forced mate is the fact worth reporting.
 */
function formatLoss(lossCp) {
  if (!lossCp || lossCp <= 0) return '0 cp';
  if (lossCp >= 50000) return 'forced mate';
  return `-${lossCp} cp`;
}
