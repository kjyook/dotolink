# ADR 0044: 마이룸 Closure의 policy fixture 입력 고정

Status: Accepted
Date: 2026-10-31

## Authority and boundary



## Observed failure and correction

ADR0043의 수동 preparation은 Pass이고 원 command1–5는 exit0이다. Command6 `bash scripts/harness/test-policy.sh full`은 `PostgreSQL budget exact forward`에서61.493초/exit1이다. 현재 V43 workflow를 읽어 V42용 budget fixture로 사용했기 때문이다. 첫3그룹107 cases 뒤 matrix 내부에서 중단됐으며 나머지 matrix·policy-reuse·post-merge와 command7–29는 미실행이다. 원 로그 `/private/tmp/pinpop-native-original-closures/myhome/command-6.log`와 기존 results.json을 보존하고 raw full을 Pass로 바꾸지 않는다.

원 group script blob `205b62328a610b0cf19d30b53bcc605c1dfc6986` 전체를 읽어 private 사본에서 initializer 한 곳만 고정한다. Assertions/imports/case 순서, shell prefix/suffix와 마지막 세 constituent 호출은 그대로다. 수정 사본 SHA256은 `0c3a5cf9c9ab6b2eeb1e2ff977ef54d21f9eb895b0c6e64df930e856558c8ebe`다.


## Execution and evidence handoff

Approved/Planned 선병합 → 이 ADR Work의 독립 verifier/reviewer·fresh gate·실제 merge M → clean own E=M의 문서 recipe/AC5·source-free Reviewed Closure 순서를 지킨다. Own Work/Closure는 아래 payload 문법·exact correction·입력/hash·12그룹/세 constituent와 identity 인계만 검증하며 원 policy/product를 실행하지 않는다.

Own Reviewed 병합 뒤에만 원 clean E에서 실행한다. Main은 Approved/이 ADR의 실제 Work merge/own Reviewed ref를 확인하고 trusted merged ADR의 아래 두 fence를 private temporary 파일로 byte-identical하게 추출한다. 각각의 SHA256을 고정하고 전후 재대조한다. 원 E의 candidate-identity와 ADR0043 frozen consumer/control 입력도 전후 확인한다. Payload는 대상 E·원 blobs·clean tree·정확한 입력을 확인하며 source에 쓰지 않는다.

1. `python3 -B prepare-policy-copy.py <clean-E-root> <fresh-private-output>`로 사본을 만든다.
2. Clean E를 cwd로 `env -u PINPOP_ROOT_DIR bash scripts/harness/test-policy.sh classifier backend-selection shared-selection`을 실행한다.
3. 같은 cwd에서 `env -u PINPOP_ROOT_DIR bash run-policy-group.sh <clean-E-root> <private-output>/spec-selection.sh`를 실행한다. 전체 matrix, 원 policy-reuse.mjs, 원 post-merge-validation.sh를 수행한다.
4. 같은 cwd에서 `env -u PINPOP_ROOT_DIR bash scripts/harness/test-policy.sh current-content legacy-compatibility secret-scanning lifecycle-v2 artifact-validation execution-v2 public-interface dispatcher`를 실행한다.

세 policy 실행은 기존 full_groups의12그룹을 같은 순서로 모두 담당한다. 원 helper/API를 사용하고 root override를 제거한다. 각 명령의 actual argv/env·exit/signal·case 수·시간·로그를 별도로 남기며 앞 명령 실패 시 후속 명령을 실행하지 않는다. 원 full 실패와 이 승인된 대체 실행 결과를 구분한다. 일반 skip/filter·다른 program 치환·다른 failure의 자동 복구는 없다.

성공해야 ADR0043의 기존 command7–29를 계속한다. Shared 전체/export/강제 Web·Native typecheck, Native 전체, Backend aggregate, infra5와 명시 integration·DB/asset pack/verify/decode 의무를 그대로 유지한다. Command1–5는 같은 E/identity와 독립 확인이 유지되면 보존하며 재실행 의무를 추가하지 않는다. 독립 역할이 실제 전체 결과와 원 AC를 대조한 뒤 별도 원 Closure를 작성한다. 원 Implementation/Verification Base는 원 E이고 새 승인·actual ADR Work/own Reviewed ref·실패/새 실행을 Results/Review에 연결한다. Final harness는 source-free 완료 문서 gate이며 제품 실행의 자동 증명이 아니다. 다른 실패와 identity drift에는 같은 E에서 중단한다.

## prepare-policy-copy.py

```python
from pathlib import Path
import hashlib
import subprocess
import sys

assert len(sys.argv) == 3, 'usage: prepare-policy-copy.py clean-E-root fresh-private-output'
root, out = (Path(value).resolve() for value in sys.argv[1:])
assert out != root and root not in out.parents, 'output must be outside the checkout'
git = lambda *args: subprocess.check_output(['git', *args], cwd=root)
assert git('rev-parse', 'HEAD').decode().strip() == E
assert git('status', '--porcelain=v1', '--untracked-files=all') == b''
for path, blob in [
    ('docs/specs/features/native-my-home-five-themes/spec.md', '5abd93d6a5c0607ee2c9ced5af7f019261dc161e'),
    ('docs/specs/features/native-my-home-five-themes/work-items/integrate-five-my-home-themes.md', 'bd6699009b996024094e4d7be708de882a019328'),
    ('scripts/harness/tests/spec-selection.sh', '205b62328a610b0cf19d30b53bcc605c1dfc6986'),
]:
    assert git('rev-parse', E + ':' + path).decode().strip() == blob
    assert (root / path).read_bytes() == git('show', E + ':' + path)
workflow = '.github/workflows/postgresql-local.yml'
entry = git('ls-tree', ref, '--', workflow).decode()
assert entry.startswith('100644 blob ') and entry.endswith('\t' + workflow + '\n')
before = git('show', ref + ':' + workflow)
sha = lambda value: hashlib.sha256(value).hexdigest()
assert sha(before) == '6deb5d57e550318fe5c4313b353f70b2fb4c1d84fa49d400014070522802678e'
assert before.count(b'    timeout-minutes: 30\n') == 1
assert b'    timeout-minutes: 60\n' not in before
after = before.replace(b'    timeout-minutes: 30\n', b'    timeout-minutes: 60\n')
assert sha(after) == 'e47d587ad7099894a28b9e808246342563480e347c3f9eb4e11bea3cfdc5d4d5'
assert sha(after).encode() in git('show', E + ':scripts/harness/select-infra-checks.mjs')
source = git('show', E + ':scripts/harness/tests/spec-selection.sh')
old = b"  const after=readFileSync(join(sourceRoot,path),'utf8'), before=after.replace('    timeout-minutes: 60\\n','    timeout-minutes: 30\\n');\n"
assert source.count(old) == 1
prefix, suffix = source.split(old)
corrected = prefix + new + suffix
assert corrected.replace(new, old) == source
assert sha(corrected) == '0c3a5cf9c9ab6b2eeb1e2ff977ef54d21f9eb895b0c6e64df930e856558c8ebe'
out.mkdir(parents=True, exist_ok=False)
copy = out / 'spec-selection.sh'
copy.write_bytes(corrected)
assert copy.read_bytes() == corrected
assert git('status', '--porcelain=v1', '--untracked-files=all') == b''
print('Prepared whole group copy:', copy, sha(corrected))
print('No policy test executed; original full failure remains recorded.')
```

## run-policy-group.sh

```bash
#!/usr/bin/env bash
set -euo pipefail
[ "$#" -eq 2 ] || { echo 'usage: run-policy-group.sh clean-E-root private-group-copy' >&2; exit 2; }
ROOT_DIR="$(cd "$1" && pwd -P)"
POLICY_COPY="$2"
unset PINPOP_ROOT_DIR
TEST_DIR="$ROOT_DIR/scripts/harness/tests"
HARNESS_DIR="$ROOT_DIR/scripts/harness"
cd "$ROOT_DIR"
for command_name in git node cmp sed grep; do
  command -v "$command_name" >/dev/null 2>&1 || { echo "error: required command not found: $command_name" >&2; exit 1; }
done
[ -z "$(git status --porcelain=v1 --untracked-files=all)" ]
node --input-type=module - "$POLICY_COPY" <<'JS'
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {createHash} from 'node:crypto';
assert.equal(createHash('sha256').update(readFileSync(process.argv[2])).digest('hex'),
  '0c3a5cf9c9ab6b2eeb1e2ff977ef54d21f9eb895b0c6e64df930e856558c8ebe');
JS
TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/pinpop-policy-tests.XXXXXX")"
trap 'rm -rf "$TMP_DIR"' EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM
passed=0
source "$TEST_DIR/lib.sh"
echo 'policy group: spec-selection (approved private fixture input)'
source "$POLICY_COPY"
echo "MyHome private spec-selection group passed ($passed cases)"
```

## Payload identity

- `prepare-policy-copy.py`: SHA256 `5714f8ca3c391d814e3cc2f97db066a1a9501ea42ca0a70d21576b224a1ae2c2`.
- `run-policy-group.sh`: SHA256 `05e736d9bd63d252cb390bd34f4c82a4aa65e6d4cab130e0f554b373b2e5058c`.

## Limits and rollback

기존 공용 실패는 다른 호출에서 그대로 남는다. 이 절차는 원 MyHome 하나의 검증 입력만 정정하며 실제 운영 실행이나 새로운 E 선택 권위가 아니다. 철회 시 임시 사본을 더 실행하지 않고 원 실패 상태와 기존 완료 기록을 보존한다. 새 policy/product 성공은 실제 실행·독립 대조 전에는 기록하지 않는다.
