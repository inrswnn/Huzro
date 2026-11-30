# Identity Fidelity Benchmark

Measures how faithfully a Huzro representation reproduces its owner, using the Owner Identity Vault
(`android/core/.../IdentityVault.kt`, `IdentityIngest.kt`).

- `persona.py`: a fictional owner ("Dimas Pratama") with full ground truth, and WhatsApp-format exports. Validates the
  benchmark; it says nothing about a real person.
- `bench.py items|run|score`: builds the held-out items (last 20% of the owner's messages in each chat by time), runs
  local models with and without the vault, and scores eight measures with confidence intervals.
- Kotlin side: `android/core/src/test/kotlin/id/huzro/core/eval/VaultEval.kt` parses exports and builds the vault from
  the earlier 80% only, then writes the context the vault returns for each item.
- `results/`: aggregate scores only. The owner's raw chats, items and generations stay on the machine that ran them
  and are never committed.

Run (synthetic):

```sh
python3 persona.py /tmp/syn
(cd ../../android && VAULT_DIR=/tmp/syn VAULT_OWNER="Dimas Pratama" VAULT_PHASE=parse ./gradlew :core:cleanTest :core:test --tests '*VaultEval*')
python3 -c "import json;t=json.load(open('/tmp/syn/truth.json'));json.dump({str(k):v for k,v in t['prefs'].items()},open('/tmp/syn/answers.json','w'))"
python3 bench.py items /tmp/syn "Dimas Pratama" /tmp/syn/answers.json
(cd ../../android && VAULT_DIR=/tmp/syn VAULT_OWNER="Dimas Pratama" VAULT_PHASE=context VAULT_CUTOFF=4102444800000 VAULT_MESSAGES=messages_dev.json ./gradlew :core:cleanTest :core:test --tests '*VaultEval*')
python3 bench.py run /tmp/syn <model dir>
python3 bench.py score /tmp/syn
```
