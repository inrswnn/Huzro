# Server security evaluation

Security evaluation of the Digital Home server (`server/`): authentication, isolation between accounts, the Telegram bot, resource limits, data at rest and the dashboard.

- Harness: `server/security_eval_test.go` (runs only when `EVAL_OUT` is set)
- Results: `results/server_findings.json` (22 checks; `vulnerable: true` marks a weakness)
- Paper: `paper/huzro_server.tex`

Reproduce:

```sh
cd server
EVAL_OUT=/tmp/srv go test -run TestSecurityEval -count=1 ./
```

All checks are deterministic except the guessing throughput in A4, which depends on the machine.
