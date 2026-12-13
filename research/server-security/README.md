# Server security evaluation

Security evaluation of the Digital Home server (`server/`): authentication, isolation between accounts, the Telegram bot, resource limits, data at rest and the dashboard.

The Telegram bot and buyer licences have since moved to the paid Huzro server build. Checks A5, C1 and C2 now run there; the harness in this repository runs the other checks. The published results below are unchanged.

- Harness: `server/security_eval_test.go` (runs only when `EVAL_OUT` is set)
- Results: `results/server_findings.json` (22 checks; `vulnerable: true` marks a weakness)
- Paper: `paper/huzro_server.tex`

Reproduce:

```sh
cd server
EVAL_OUT=/tmp/srv go test -run TestSecurityEval -count=1 ./
```

All checks are deterministic except the guessing throughput in A4, which depends on the machine.
