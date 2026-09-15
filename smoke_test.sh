#!/bin/bash
set -e

echo "=== Chess Coach Smoke Test (Opera Game) ==="
curl -s -X POST http://localhost:8080/api/v1/analyse \
  -H 'Content-Type: application/json' \
  -d '{
    "pgn": "[Event \"A Night at the Opera\"]\n[Site \"Paris FRA\"]\n[Date \"1858.10.21\"]\n[White \"Paul Morphy\"]\n[Black \"Duke Karl\"]\n[Result \"1-0\"]\n\n1.e4 e5 2.Nf3 d6 3.d4 Bg4 4.dxe5 Bxf3 5.Qxf3 dxe5 6.Bc4 Nf6 7.Qb3 Qe7 8.Nc3 c6 9.Bg5 b5 10.Nxb5 cxb5 11.Bxb5+ Nbd7 12.O-O-O Rd8 13.Rxd7 Rxd7 14.Rd1 Qe6 15.Bxd7+ Nxd7 16.Qb8+ Nxb8 17.Rd8# 1-0",
    "depth": 16,
    "rating": 1200
  }' | jq
