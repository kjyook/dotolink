# ADR 0045: 마이룸 Closure V43 fixture의 historical 입력 고정

Status: Accepted
Date: 2026-10-31

## Authority and boundary



## Observed failure and exact correction

원 자동 preparation exit1/0-command, raw full exit1/61.493초, 첫 final8 ENOSPC exit1/3909.091초/1349성공을 보존한다. 공간 확보 후 같은 E/명령 재시도는1368개 성공 뒤 마지막 V43 case에서 exit1/3484.628초로 끝났다. 원 command7–29는 미실행이다. 원 결과와 실패를 Pass로 바꾸지 않는다.

재시도 로그 `/private/tmp/pinpop-myhome-policy-fixture/original-resume-retry/command-6-last8.log` SHA256은 `10cb4770da3e25245e04df2f45be540ca6fd688639fd2556f3f9771f913c07d5`다. `theme-v43-mapping.mjs:30`은 H42에 V43 세 변경만 더한 H43/30을 기대하지만 after reader는 현재 E의 B43/60을 읽는다. 유일한 workflow 차이는 timeout30→60이다. 이후 mapping/필수입력/역방향/unknown assertions는 미도달이다.

원 module blob `da2d82324775dfbe6d00cc5e1a836f1359c9ef86` 전체의 private 사본에서 세 곳만 바꾼다. Root와 selector import는 wrapper가 생성한 원 E root의 trailing-slash file URL에 결속한다. Reader는 `snapshot === 'after' && path === '.github/workflows/postgresql-local.yml'`일 때만 원 actual Work M의 Git blob을 읽고 before/나머지 after reader는 유지한다. 모든 assertion/body·순서·negative checks와 기타 bytes는 불변이며 세 변경을 역적용하면 원 전체 module bytes와 같아야 한다. 사본 SHA256은 `b4768415caaa471d0c7ca9f4c8441359953f3b7c7ba24265b6ee2279192f3c3b`다.


## Prefix reuse and coverage

같은 E/source/control/lockfile·도구/환경·103-path와 실행 전후 identity 및 기존 성공 로그를 독립 대조한다. 원 command1–5 exit0, ADR0044 first3의107 cases와 전체 spec-selection(matrix/policy-reuse/post-merge) 성공은 해당 입력 동일성이 유지될 때 보존한다. 최신 final8 로그는 exact hash와 `ok 1`–`ok 1368`의 순서/각1회·유일한 마지막 V43 실패를 확인한다. 앞선 누락·실패가 없고 새 세 변경이 prefix의 코드/입력에 영향을 주지 않으면 그1368 prefix를 한정 재사용한다. 새 cache/receipt/범용 API는 없다.

1368 prefix는 앞7그룹 전체와 dispatcher의 V43 이전 전부다. V43 호출은 dispatcher.sh 마지막 줄이고 그 뒤 outer case가 없다. V43 module 내부의 line30 이전 assertions도 전체 module 재실행에 포함한다. Prefix와 새 전체 V43 성공을 first3/전체 spec-selection과 합쳐12그룹 coverage를 독립 확인한다. 원 raw full/final8 명령은 여전히 exit1이며 별도 대체 실행과 구별한다. 입력 불명확 시 재사용하지 않고 같은 E에서 필요한 원 검사를 보완한다. 다른 assertion 실패에는 중단한다.

## Execution and evidence handoff

Approved/Planned 선병합 → 이 ADR 단일 Work의 독립 verifier/reviewer·fresh gate·actual merge → clean own E=actual Work merge에서 자기 문서 recipe/원 refs/AC5와 source-free Reviewed Closure → 원 E의 실제 대체 검증 순서를 지킨다. Work/own Closure는 payload 문법·exact changes·불변 body·hash·inputs·prefix 조건과 인계를 확인하며 원 V43/product 검사를 실행하지 않는다.

Own Reviewed 병합 뒤 Main은 현재 Reviewed Work의 actual Merged ref와 ADR blob, Approved snapshot 및 own Reviewed ref가 trusted develop first-parent에 있음을 확인한다. 그 actual Work merge의 이 문서에서 아래 두 fence를 byte-identical하게 private 파일로 추출하고 hash를 확인한다. 원 E와 원 canonical artifacts·frozen103-path·consumer/control·사본/payload hash를 전후 대조한다. 기존 `candidate-identity.mjs` 출력은 원 pre-run identity SHA256 `13a9b731e0480215ead4caa23e3efe4b6ad14f630e6994d5dc15f3304090fc06`와 같아야 한다. 로그를 준비 입력에 쓰거나 원 checkout을 변경하지 않는다.

원 E root를 cwd로 다음 두 명령을 수행한다. `E_ROOT`와 `PRIVATE_OUT`은 위 exact clean E와 checkout 밖 새 private output이다. Node22.13+/pnpm11.10/JDK21/Docker/dwebp, CI=true, 원 invocation의 고정 env/force와 app ROOT override 제거를 유지한다. Main은 실제 argv/cwd/env·exit/signal·시작/종료·시간·로그와 payload/source/control 전후 identity를 기록한다.

1. `python3 -B prepare-v43-copy.py "$E_ROOT" "$PRIVATE_OUT"`
2. `env -u PINPOP_ROOT_DIR node run-v43.mjs "$E_ROOT" "$PRIVATE_OUT/theme-v43-mapping.mjs"`

대체 전체 V43와 policy coverage 확인이 성공해야 ADR0043의 기존 command7–29를 원 argv/env/force로 계속한다. Shared 전체/export/강제 Web·Native typecheck, Native 전체, Backend aggregate와 NaverQuest3건·기존 fixture 소비자, infra5·명시 focused/DB/asset4suite·v2/v3 pack/verify/actual decode·Native pin 및 원 AC1–AC8을 유지한다. Backend aggregate JUnit은 focused 재실행 전에 보존한다. 같은 literal 검사를 중복 추가하지 않는다. 독립 aggregate verifier/reviewer 뒤 원 spec/Work/review만 source-free 완료한다. Implementation/Verification Base는 원 E이고 새 승인/actual ADR Work/own Reviewed ref와 실제 결과를 보조 근거로 연결한다. Final harness는 완료 문서 gate이며 실제 실행의 자동 증명이 아니다. 다른 실패·signal/spawn 오류·identity drift에는 같은 E에서 중단한다. 실제 provider/공유 DB/배포·활성화 권위는 추가하지 않는다.

## Payload integrity

- prepare-v43-copy.py SHA256: `bb185bba2c2c921501bdab7641a384eeb239000658c3586f622d41025aff0a40`
- run-v43.mjs SHA256: `e6f3b45efb9e3aae41917eba903e2f2196a7d20ba906ced6069e4c315cff0a7f`

## prepare-v43-copy.py

```python
from pathlib import Path
import hashlib
import subprocess
import sys

assert len(sys.argv) == 3, 'usage: prepare-v43-copy.py clean-E-root fresh-private-output'
root, out = (Path(value).resolve() for value in sys.argv[1:])
assert out != root and root not in out.parents
git = lambda *args: subprocess.check_output(['git', *args], cwd=root)
sha = lambda value: hashlib.sha256(value).hexdigest()
assert git('rev-parse', 'HEAD').decode().strip() == E
assert git('status', '--porcelain=v1', '--untracked-files=all') == b''
for path, blob in [
    ('docs/specs/features/native-my-home-five-themes/spec.md', '5abd93d6a5c0607ee2c9ced5af7f019261dc161e'),
    ('docs/specs/features/native-my-home-five-themes/work-items/integrate-five-my-home-themes.md', 'bd6699009b996024094e4d7be708de882a019328'),
    ('scripts/harness/tests/theme-v43-mapping.mjs', 'da2d82324775dfbe6d00cc5e1a836f1359c9ef86'),
]:
    assert git('rev-parse', E + ':' + path).decode().strip() == blob
    assert (root / path).read_bytes() == git('show', E + ':' + path)
workflow = '.github/workflows/postgresql-local.yml'
for ref in [P, M, E]:
    assert git('ls-tree', ref, '--', workflow).decode().startswith('100644 blob ')
before, historical, current = (git('show', ref + ':' + workflow) for ref in [P, M, E])
assert sha(before) == '6deb5d57e550318fe5c4313b353f70b2fb4c1d84fa49d400014070522802678e'
assert sha(historical) == 'e98d9b8251ae9137913298c885002da6e349e217febacc01f2003b6f073233b5'
assert sha(current) == '8e1cc5615cd4cdb558906f00b7a8340b7aef3411b9ab998c75b688e3db6049f6'
assert historical.count(b'    timeout-minutes: 30\n') == 1
assert historical.replace(b'    timeout-minutes: 30\n', b'    timeout-minutes: 60\n') == current
source = git('show', E + ':scripts/harness/tests/theme-v43-mapping.mjs')
changes = [
    (b"const root = fileURLToPath(new URL('../../../', import.meta.url));\n",
     b"const root = fileURLToPath(new URL(process.argv[2]));\n"),
    (b"import { MY_HOME_V43_PATHS, registeredInfra, infraContribution, closureInfraContribution } from '../select-infra-checks.mjs';\n",
     b"const { MY_HOME_V43_PATHS, registeredInfra, infraContribution, closureInfraContribution } = await import(new URL('scripts/harness/select-infra-checks.mjs', process.argv[2]));\n"),
    (b"    const text = snapshot === 'before' ? execFileSync('git', ['-C', root, 'show', `${predecessor}:${path}`], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }) : readFileSync(join(root, path), 'utf8');\n",
]
corrected = source
for old, new in changes:
    assert corrected.count(old) == 1
    corrected = corrected.replace(old, new)
restored = corrected
for old, new in reversed(changes):
    assert restored.count(new) == 1
    restored = restored.replace(new, old)
assert restored == source
assert sha(corrected) == 'b4768415caaa471d0c7ca9f4c8441359953f3b7c7ba24265b6ee2279192f3c3b'
out.mkdir(parents=True, exist_ok=False)
copy = out / 'theme-v43-mapping.mjs'
copy.write_bytes(corrected)
assert copy.read_bytes() == corrected
assert git('status', '--porcelain=v1', '--untracked-files=all') == b''
print('Prepared whole V43 module copy:', copy, sha(corrected))
print('No V43 or product test executed; original failures remain recorded.')
```

## run-v43.mjs

```javascript
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {execFileSync,spawnSync} from 'node:child_process';
import {readFileSync,realpathSync} from 'node:fs';
import {join,dirname} from 'node:path';
import {pathToFileURL} from 'node:url';
assert.equal(process.argv.length,4,'usage: run-v43.mjs clean-E-root private-module-copy');
const root=realpathSync(process.argv[2]),copy=realpathSync(process.argv[3]);
assert(!copy.startsWith(root+'/'));
const env={...process.env,GIT_NO_REPLACE_OBJECTS:'1'};delete env.PINPOP_ROOT_DIR;
const git=(...args)=>execFileSync('git',args,{cwd:root,env,encoding:'utf8'}).trim();
const guard=()=>{assert.equal(git('rev-parse','HEAD'),E);assert.equal(git('status','--porcelain=v1','--untracked-files=all'),'');assert.equal(createHash('sha256').update(readFileSync(copy)).digest('hex'),'b4768415caaa471d0c7ca9f4c8441359953f3b7c7ba24265b6ee2279192f3c3b');};
const identity=name=>{const path=join(dirname(copy),'identity-'+name);execFileSync(process.execPath,['scripts/harness/candidate-identity.mjs',path,E,E,E,'-'],{cwd:root,env});return readFileSync(path);};
guard();const before=identity('before');
const result=spawnSync(process.execPath,[copy,pathToFileURL(root+'/').href],{cwd:root,env,stdio:'inherit'});
guard();assert(before.equals(identity('after')));
if(result.error)throw result.error;
assert.equal(result.signal,null,'V43 module terminated by signal');
process.exit(result.status===0?0:1);
```
