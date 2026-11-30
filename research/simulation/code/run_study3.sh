#!/bin/sh
# Study 3 runs: two at a time. Usage: sh run_study3.sh
cd "$(dirname "$0")" && go test -c -o /tmp/exptest3 . && mkdir -p ../results/s3conf
for seed in 201 202 203 204 205 206 207 208 209 210; do
  for cell in v1:none v2:none v3:none v3:skills v3:semfull v3:semshuffled; do
    e=${cell%%:*}; m=${cell#*:}; f=../results/s3conf/${e}_${m}_${seed}.json
    [ -f "$f" ] && continue
    echo "EXP_ENGINE=$e EXP_MEM=$m EXP_SEED=$seed EXP_OUT=$f /tmp/exptest3 -test.run TestExp3 -test.timeout 0 > /dev/null 2>&1"
  done
done | xargs -P 2 -I{} sh -c "{}"
