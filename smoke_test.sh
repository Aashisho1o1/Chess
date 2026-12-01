#!/bin/bash
# End-to-end smoke test. Unlike the previous version, this one FAILS when the
# server is wrong: `curl | jq` exits 0 for any well-formed JSON, including a
# JSON error body, so it passed whatever the server said.
set -euo pipefail

BASE=${BASE:-http://localhost:8080}
DEPTH=${DEPTH:-16}

echo "=== Chess Coach Smoke Test (Opera Game, depth $DEPTH) ==="

echo "-- engine health"
curl -sf "$BASE/actuator/health" > /tmp/cc_health.json
python3 - <<'PY'
import json, sys
d = json.load(open('/tmp/cc_health.json'))
pool = d.get('components', {}).get('enginePool', {}).get('details', {})
assert pool.get('engines', 0) > 0, f"no engines alive: {pool}"
print(f"   {pool['engines']}/{pool['poolSize']} engines, {pool['available']} idle, binary={pool['binary']}")
PY

echo "-- POST /api/v1/analyse"
python3 - "$DEPTH" > /tmp/cc_req.json <<'PY'
import json, sys
pgn = ('[Event "A Night at the Opera"]\n[Site "Paris FRA"]\n[Date "1858.10.21"]\n'
       '[White "Paul Morphy"]\n[Black "Duke Karl"]\n[Result "1-0"]\n\n'
       '1.e4 e5 2.Nf3 d6 3.d4 Bg4 4.dxe5 Bxf3 5.Qxf3 dxe5 6.Bc4 Nf6 7.Qb3 Qe7 '
       '8.Nc3 c6 9.Bg5 b5 10.Nxb5 cxb5 11.Bxb5+ Nbd7 12.O-O-O Rd8 13.Rxd7 Rxd7 '
       '14.Rd1 Qe6 15.Bxd7+ Nxd7 16.Qb8+ Nxb8 17.Rd8# 1-0')
print(json.dumps({"pgn": pgn, "depth": int(sys.argv[1]), "rating": 1200}))
PY
curl -sf -X POST "$BASE/api/v1/analyse" \
  -H 'Content-Type: application/json' \
  -d @/tmp/cc_req.json > /tmp/cc_opera.json

python3 - <<'PY'
import json
d = json.load(open('/tmp/cc_opera.json'))
plies = d['plies']

assert len(plies) == 34, f"expected the start position + 33 moves, got {len(plies)}"
assert d['gameMetadata']['white'] == 'Paul Morphy', d['gameMetadata']
assert d['gameMetadata']['result'] == '1-0', d['gameMetadata']

by_san = {p['san']: p for p in plies[1:]}

# Castling is not a fault. The rights detector used to fire on O-O-O itself.
castle = by_san['O-O-O']
assert 'LOSES_CASTLING' not in castle['motifs'], castle

# The game ends in mate, and the mating move is never a mistake.
last = plies[-1]
assert last['terminal'], f"last ply not terminal: {last}"
assert last['san'] == 'Rd8#', last['san']
assert last['severity'] == 'BEST', last['severity']

# Principal variations are SAN, not UCI -- the verifier compares against these.
pv = next((p['principalVariation'] for p in plies[1:] if p['principalVariation']), [])
assert pv and not all(len(m) == 4 and m[0].islower() and m[1].isdigit() for m in pv), \
    f"principal variation looks like UCI, not SAN: {pv}"

# Every coached move carries an explanation and a practice link.
coached = [p for p in plies[1:] if p['coaching']]
for p in coached:
    assert p['coaching']['text'], f"coached move without explanation: {p['ply']}"
    assert p['coaching']['practiceUrl'], f"coached move without practice link: {p['ply']}"

sev = {}
for p in plies[1:]:
    sev[p['severity']] = sev.get(p['severity'], 0) + 1
print(f"   {len(plies) - 1} plies in {d['elapsedMs']}ms, {len(coached)} coached")
print(f"   severities: {sev}")
PY

echo "-- stalemate is not checkmate"
# Qf7 stalemates where Qf8# mated: throwing away a win must not grade as BEST.
curl -sf -X POST "$BASE/api/v1/analyse" -H 'Content-Type: application/json' -d '{"pgn":"[FEN \"7k/8/6K1/8/8/8/8/5Q2 w - - 0 1\"]\n\n1. Qf7 1/2-1/2","depth":12,"coaching":false}' \
  | python3 -c 'import sys,json; p=json.load(sys.stdin)["plies"][1]; assert p["severity"]=="MISSED_MATE" and p["terminal"], p; print("   Qf7 stalemate graded", p["severity"])'

echo "-- input validation"
expect() { # expect <code> <label> <curl args...>
  local want=$1 label=$2; shift 2
  code=$(curl -s -o /dev/null -w '%{http_code}' "$@")
  [ "$code" = "$want" ] || { echo "   FAIL: $label returned $code, expected $want"; exit 1; }
  echo "   $label -> $code"
}
expect 400 "depth=99" -X POST "$BASE/api/v1/analyse" -H 'Content-Type: application/json' -d '{"pgn":"1.e4","depth":99}'
expect 400 "bad SAN" -X POST "$BASE/api/v1/analyse" -H 'Content-Type: application/json' -d '{"pgn":"1. e4 e9","depth":8}'
expect 400 "depth=abc" "$BASE/api/v1/analyse/stream?pgn=1.e4&depth=abc"
expect 415 "text/plain body" -X POST "$BASE/api/v1/analyse" -H 'Content-Type: text/plain' -d 'x'

echo "-- streaming session"
SID=$(curl -sf -X POST "$BASE/api/v1/analyse/session" \
  -H 'Content-Type: application/json' -d '{"pgn":"1.e4 e5 2.Nf3","depth":10}' \
  | python3 -c 'import sys,json; print(json.load(sys.stdin)["session"])')
events=$(curl -sf -N --max-time 60 "$BASE/api/v1/analyse/stream?session=$SID" | grep -c '^event:')
[ "$events" -ge 5 ] || { echo "   FAIL: only $events SSE events"; exit 1; }
echo "   $events SSE events received"

echo "=== PASS ==="
