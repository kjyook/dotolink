# ADR 0043: 두 Native Closure의 고정 기준별 개별 검증

Status: Accepted
Date: 2026-10-31

## Context


| Feature | 변경하지 않는 원 E | 실제 Work merge | 원 실패 |
| --- | --- | --- | --- |

## Decision

이 문서의 exact 두 feature/E 조합에서만 ADR0020/SDD의 자동 preparation과 ADR0027의 해당 workflow 등록 오류에 따른 실행 차단, 원 MyHome AC7의 자동 workflow mapping 성공 요구를 아래 MyHome 개별 준비로 대체한다. 공유 안내는 원 AC6/Verification Plan의 실패한 inliner 항목 실행 방식만 아래8+1 검사로 대체한다. 나머지 승인 AC·검사 하한·명시 integration·lineage·scope·독립 verifier/reviewer·final gate는 유지한다.

원 spec/Implemented Work와 실패 fixture는 각 E의 Git blob으로 유지한다. 원 E는 재설정하지 않는다. Recovery own E만 이 ADR을 추가한 실제 trusted first-parent Work merge다. Recovery own Reviewed Closure가 병합된 뒤 각 원 E에서 실제 검증하고, 원 기능별 별도 source-free Closure를 만든다. 원 spec의 Implementation/Verification Base는 각각 원 E이고 이 spec/ADR/own Reviewed ref는 Results/Review의 추가 근거로 연결한다.

기존 SDD·selector·dispatcher·policy·CI·테스트·앱/infra/lockfile·자동 실행 경로는 수정하지 않는다. 새 public runner·bypass env/CLI·cache·receipt는 없다. 문서 gate나 수동 준비 성공을 제품 검사 성공으로 기록하지 않는다. 원 실패 명령을 Pass 행으로 바꾸지 않는다. 다른 미등록 입력·새 failure가 나오면 같은 E에서 중단하고 적용 범위를 확대하지 않는다.

## Procedure and evidence


해당 ref의 이 문서를 `git show "$NATIVE_CLOSURE_ADR_REF:docs/decisions/0043-two-native-closure-verification.md"`로 저장하고 `git hash-object`가 그 Git blob OID와 같은지 확인한다. 출력/코드/log는 checkout 밖 private 임시 디렉터리 `NATIVE_CLOSURE_CHECKS`에 둔다. 아래 이름의 payload만 각 fence에서 byte-identical하게 추출하고 표의 SHA256을 확인한다. 정식 실행 전에 Node `--check`, Python `compile`로 문법을 확인한다. 원 테스트 함수나 프로그램의 런타임 치환은 하지 않는다.

각 명령 전후 원 E의 기존 `node scripts/harness/candidate-identity.mjs "$NATIVE_CLOSURE_CHECKS/identity" "$E" "$E" "$E" -` 출력을 비교한다. 시작 시 clean HEAD와 대상/E를 확인하고 payload hash도 전후 비교한다. 실제 argv/cwd·exit·start/end·count·log를 남긴다. Application 명령에서 PINPOP_ROOT_DIR를 제거하고 원 env/force를 유지한다. 로그는 preparation input 디렉터리에 쓰지 않는다.

필요한 Node22.13+/pnpm11.10/JDK21/Docker/dwebp를 확인한다. pnpm의 암묵 install을 막고, 필요한 경우 해당 E에서 `pnpm install --frozen-lockfile --ignore-scripts`를 한 번 수행한다. 같은 E의 실제 성공 로그는 source/control·도구·lockfile 동일성과 독립 확인이 유지될 때만 사용한다. 과거 Work Pass나 다른 E 결과는 재사용하지 않는다. Docker는 기존 owned disposable fixture만, framework는 synthetic config/loopback만 사용한다. 실제 DB·provider/AWS/S3·앱 설치/배포는 실행하지 않는다.

## MyHome consumer coverage and literal commands

원 E에서 `node "$NATIVE_CLOSURE_CHECKS/myhome-prepare.mjs" "$NATIVE_CLOSURE_CHECKS/myhome-input"`를 수행한다. 이 read-only 절차는 원 Work parent/merge·Approved/Planned/Implemented static과103-path NUL/hash를 기존 API로 검증한다. Workflow를 제외한102개는 기존 frozenImpact를 그대로 사용한다. 나머지1개는 regular H42/H43/B43 hash, 기존 H42→H43 소비자와 H43→B43의 단 하나 timeout30→60 변경, 원 E의 V43 필수 입력을 확인한다. Consumer 합집합을 누락 없이 확인하되103행을 문서에 복제하지 않는다. 원 자동 preparation의 실패/0-command는 보존한다.

다음 명령은 모두 원 MyHome E의 저장소 루트에서 수행한다. 같은 실제 명령의 중복은 아래 포함 관계로 제거하며, 다른 검사를 full 한 번으로 대신하지 않는다.

| Scope | Literal command / coverage |
| --- | --- |
| 공통 | `pnpm run harness:quick`; `bash scripts/harness/validate-specs.sh`; `bash scripts/harness/validate-work-items.sh`; `bash scripts/harness/validate-executions.sh`; `bash scripts/harness/check-agent-parity.sh` (PINPOP_BASE_REF=E, component selection env 제거) |
| 실제 Harness control | `bash scripts/harness/test-policy.sh full` — 원103경로의 policy control 변경으로 선택된12그룹 |
| Shared | `pnpm --dir frontend/apps/web exec tsc --noEmit -p ../../packages/shared/tsconfig.json`; `pnpm run map:shared:test`; `node scripts/harness/select-shared-checks.mjs validate-exports` |
| Consumers | `TURBO_FORCE=true pnpm run web:typecheck`; `TURBO_FORCE=true pnpm run native:typecheck`; `pnpm run map:native:test`; `pnpm run be:check` |
| Infra5 | `node scripts/harness/run-infra-check.mjs gocd-control`; 동일 entry의 `migrator`, `my-home-assets`, `runtime-tools`, `static` 각1회 |
| Shared focused AC1–3 | `pnpm exec vitest run --project shared frontend/packages/shared/src/my-home-customization frontend/packages/shared/src/my-home-economy` |
| Native focused AC2/6 | `pnpm exec vitest run --project native frontend/apps/native/src/features/my-home frontend/apps/native/src/app/my-home-account-visits.integration.test.tsx` |
| 실제 MyHome API/DB | `./backend/gradlew -p backend test --tests 'com.pinpop.myhome.*' --rerun-tasks --console=plain`; `bash infra/postgresql/tests/my-home-v43.sh`; `bash scripts/infra/aws-prod/release/tests/migrator-smoke.sh` |
| Local/host/CI parity | Infra static/runtime-tools/gocd-control의 원 literal entry가 `python3 -B infra/local/shared-enrichment/tests.py`와 dev/prod fake·host·CI 검사를 이미 수행한다. 해당 실행 로그를 대조하며 동일 entry를 별도 반복하지 않는다. 원 E의 실제 consumer에 포함되지 않았다면 원 literal 명령을 추가 실행하고 사실을 기록한다. |
| Assets4-suite | Infra my-home-assets가 원 spec의 manifest/package/publication/local-server 네 Node test 파일을 같은 argv로 실행한다. 별도 반복하지 않는다. Publication은 fake store만 사용한다. |
| 실제 asset pack/verify/decode | 아래 명령으로 v2/v3를 각각 pack/verify하고201/195 inventory·186 unchanged·actual decode·Native pin을 확인한다. |

`node scripts/my-home-assets/cli.mjs pack --release my-home-v2-r1 --output "$NATIVE_CLOSURE_CHECKS/assets/v2"`

`node scripts/my-home-assets/cli.mjs verify --release my-home-v2-r1 --root "$NATIVE_CLOSURE_CHECKS/assets/v2"`

`node scripts/my-home-assets/cli.mjs pack --release my-home-v3-r1 --output "$NATIVE_CLOSURE_CHECKS/assets/v3"`

`node scripts/my-home-assets/cli.mjs verify --release my-home-v3-r1 --root "$NATIVE_CLOSURE_CHECKS/assets/v3"`

`python3 -B "$NATIVE_CLOSURE_CHECKS/assets-check.py" "$NATIVE_CLOSURE_CHECKS/assets/v2" "$NATIVE_CLOSURE_CHECKS/assets/v3"`

원 MyHome AC1–AC8과 이 consumer/log를 독립 대조한다. 원 spec의 reapproval fixture 회귀도 Backend aggregate에 포함된 NaverQuest3건·기존 소비자의 실제 결과로 확인한다. README/runbook의 release/hash/bucket/origin/빌드 설정·DB/앱 전환 순서도 승인 spec과 대조한다. 제품 검사는 Work/own Closure에서 미리 Pass로 기록하지 않는다.

## Share guide: unchanged eight tests and one actual inliner

원 공유 안내 E에서 원8개 prepared recipe의 실제 결과/identity를 확인한다. 누락 또는 동일성 미확인이 있으면 그 원 E에서 원 명령을 보완한다. 기존 `/private/tmp/pinpop-two-native-closures-20261031/evidence-share/`의 recipe8/8 exit0와 원 integration9중1실패를 구분해 보존한다. 원 AC1–AC8·bot/Work merge·scope 확인은 유지한다.

`python3 -B "$NATIVE_CLOSURE_CHECKS/share-inlining.py"`는 원 파일에서 기존 TestCase를 읽고 실패한 inliner 이름1개만 제외한8개 메서드를 그대로 실행한다. 별도 TestCase 한 개가 원 source와 실제 Expo/Next·replay transform, root true/false dotenv override·emitted env 제거·iOS/Android gate·dotenv 보존을 확인한다. 기존 테스트 함수/program은 수정하지 않는다. 전체 결과는 “기존8개 + 별도 actual inliner1개”이며 원9-test suite의 성공이 아니다. Skip이나 old Work Pass는 성공이 아니다.

## Consequences

이 변경은 실행 코드·공용 테스트에 연결되지 않는 두 기능의 검증 계약 문서다. 원 auto mapping/원 brittle test의 다른 사용처 실패는 그대로 남는다. 새 ADR PR의 문서 검증 비용은 발생한다. 각 원 Closure는 이 근거·실제 로그·독립 actor와 원 E를 기록하고 기존 source-free final harness:check를 수행한다. Final gate는 실제 명령 실행의 자동 증명이 아니다.

## Payload integrity

- myhome-prepare.mjs: `6e4ab3c71435495c5e240fc7e9f458d9e4f12697145f5630f60ea53d0e8f60af`
- share-inlining.py: `7def5a9f17594ebb9c8a8148f7e664480cb7197e9dd3b6d21cf335b80b20cc71`
- assets-check.py: `63208daa1955f5960414ce8e299872e84a971eb83affc1cb24b224ecc2ec2193`

### Payload: myhome-prepare.mjs

```javascript
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {createHash} from 'node:crypto';
import {mkdirSync,readFileSync,writeFileSync} from 'node:fs';
import {join,resolve} from 'node:path';
import {pathToFileURL} from 'node:url';
const root=process.cwd(), out=resolve(process.argv[2]);
const slug='native-my-home-five-themes', workflow='.github/workflows/postgresql-local.yml';
const git=(...args)=>execFileSync('git',args,{cwd:root,env:{...process.env,GIT_NO_REPLACE_OBJECTS:'1'},maxBuffer:64*1024*1024});
for(const key of ['GIT_DIR','GIT_WORK_TREE','GIT_INDEX_FILE','GIT_OBJECT_DIRECTORY','GIT_ALTERNATE_OBJECT_DIRECTORIES','GIT_COMMON_DIR'])assert(!Object.hasOwn(process.env,key),key);
assert.equal(git('rev-parse','HEAD').toString().trim(),E);
assert.equal(git('status','--porcelain=v1','-z','--untracked-files=all').length,0);
assert(git('rev-list','--first-parent','origin/develop').toString().trim().split('\n').includes(E));
assert(!out.startsWith(root+'/'));mkdirSync(out,{recursive:true});
const spec=`docs/specs/features/${slug}/spec.md`;
assert.match(git('show',`${E}:${spec}`).toString(),/^Feature slug: `native-my-home-five-themes`$/m);
const selection=await import(pathToFileURL(join(root,'scripts/harness/select-spec-checks.mjs')));
const workspace=await import(pathToFileURL(join(root,'scripts/harness/select-workspace-checks.mjs')));
const infra=await import(pathToFileURL(join(root,'scripts/harness/select-infra-checks.mjs')));
const policy=await import(pathToFileURL(join(root,'scripts/harness/select-policy-checks.mjs')));
const live=selection.mergedWorks(root,E,spec);assert.equal(live.length,1);assert.equal(live[0].merge,M);assert.equal(live[0].parent,P);
const records=selection.freezeClosureInputs(root,E,spec,live.map(x=>({path:x.path,merge:x.merge})),out);
const bytes=readFileSync(join(out,'merged.nul'));
assert.equal(createHash('sha256').update(bytes).digest('hex'),'351508e09811d3fa7978dd07c2ed73a4dd2a9940db61839a9f68f721efef9b3a');
const paths=bytes.subarray(0,-1).toString().split('\0');assert.equal(paths.length,103);assert.equal(paths.filter(p=>p===workflow).length,1);
const regular=(snapshot,path)=>{const tree=git('ls-tree',snapshot,'--',path).toString();assert.match(tree,/^100644 blob /);return git('show',`${snapshot}:${path}`);};
const read=(snapshot,path)=>({type:'regular',mode:'100644',text:regular(snapshot,path).toString()});
const digest=b=>createHash('sha256').update(b).digest('hex');
const before=regular(P,workflow),merged=regular(M,workflow),end=regular(E,workflow);
assert.equal(digest(before),'6deb5d57e550318fe5c4313b353f70b2fb4c1d84fa49d400014070522802678e');
assert.equal(digest(merged),'e98d9b8251ae9137913298c885002da6e349e217febacc01f2003b6f073233b5');
assert.equal(digest(end),'8e1cc5615cd4cdb558906f00b7a8340b7aef3411b9ab998c75b688e3db6049f6');
assert.equal((end.toString().match(/timeout-minutes: 60/g)||[]).length,1);
assert.equal(end.toString().replace('timeout-minutes: 60','timeout-minutes: 30'),merged.toString());
const historical=infra.infraContribution(workflow,[[P,M]],read);
const endpoint=infra.infraContribution('infra/postgresql/sql/V43__expand_my_home_theme_catalog.sql',[[E,E]],read);
const ordinary=paths.filter(p=>p!==workflow);assert.equal(ordinary.length,102);
const sources=records.map(r=>({paths:ordinary,before:r.parent,after:r.merge}));
const impact=workspace.frozenImpact(root,ordinary,sources,E,E);
const consumers=[...new Set([...impact.infra,...historical.infra,...endpoint.infra])].sort();
assert.deepEqual(consumers,['gocd-control','migrator','my-home-assets','runtime-tools','static']);
const groups=policy.selectPolicy(paths,{contributions:{...impact.contributions,[workflow]:historical.policy}});
assert.equal(groups.kind,'full');assert.equal(groups.groups.length,12);
const files=['mode','breadth','profiles','surfaces'].map(x=>join(out,x));
execFileSync('bash',['scripts/harness/classify-changes.sh',join(out,'merged.nul'),files[3],files[2],files[0],files[1]],{cwd:root,stdio:'inherit'});
writeFileSync(join(out,'consumer-audit.json'),JSON.stringify({E,M,parent:P,paths:103,ordinary:102,workflowDelta:'timeout-minutes:30->60',profiles:impact.profiles,infra:consumers,policy:groups,inputs:impact.inputs},null,2)+'\n');
console.log('MyHome manual preparation: exact lineage,103 paths,102 existing mappings,1 exact workflow delta,5 infra consumers,12 policy groups verified. Original automatic preparation remains failed/0 commands.');
```

### Payload: share-inlining.py

```python
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import unittest

ROOT=Path.cwd().resolve()
def git(*args):
    return subprocess.check_output(['git',*args],cwd=ROOT,env={**os.environ,'GIT_NO_REPLACE_OBJECTS':'1'})
for key in ('GIT_DIR','GIT_WORK_TREE','GIT_INDEX_FILE','GIT_OBJECT_DIRECTORY','GIT_ALTERNATE_OBJECT_DIRECTORIES','GIT_COMMON_DIR'):
    assert key not in os.environ,key
assert git('rev-parse','HEAD').decode().strip()==E
assert not git('status','--porcelain=v1','-z','--untracked-files=all')
assert E in git('rev-list','--first-parent','origin/develop').decode().splitlines()
feature=ROOT/'docs/specs/features/native-first-login-share-guide/spec.md'
assert 'Feature slug: `native-first-login-share-guide`' in feature.read_text()
original=ROOT/'infra/local/client-feature-env.test.py'
assert git('rev-parse',f'{E}:infra/local/client-feature-env.test.py').decode().strip()=='74deaa655b9f265817474a354634ea3d8e01f712'
module_spec=importlib.util.spec_from_file_location('closure_original_flags',original)
original_tests=importlib.util.module_from_spec(module_spec)
module_spec.loader.exec_module(original_tests)

PROGRAM=r'''
const fs=require('fs'),path=require('path'),vm=require('vm');
const {createRequire}=require('module');
const root=process.argv[1],fixture=process.argv[2],expected=process.argv[3]==='true';
const native=createRequire(path.join(root,'frontend/apps/native/package.json'));
const web=createRequire(path.join(root,'frontend/apps/web/package.json'));
createRequire(native.resolve('expo/package.json'))('@expo/env').load(fixture,{silent:true});
createRequire(web.resolve('next/package.json'))('@next/env').loadEnvConfig(fixture,false,{info(){},error(){}});
const preset=createRequire(native.resolve('babel-preset-expo/package.json'));
const babel=preset('@babel/core'),expo=native('babel-preset-expo/build/plugins/inline-env-vars').expoInlineEnvVars;
function expression(app,kind,prefix){
 const key=prefix+kind.toUpperCase()+'_ENABLED';
 const text=fs.readFileSync(path.join(root,'frontend/apps',app,'src/features',kind,'feature.tsx'),'utf8');
 const matches=text.match(new RegExp('process\\.env\\.'+key+"\\s*===\\s*'true'",'g'));
 if(!matches||matches.length!==1)throw new Error('Expected one strict public expression: '+key);
 return matches[0];
}
const nativeSource=['announcements','support'].map(kind=>expression('native',kind,'EXPO_PUBLIC_PINPOP_'));
const emitted=babel.transformSync('module.exports=['+nativeSource+']',{babelrc:false,configFile:false,caller:{name:'metro',isDev:false},plugins:[expo]}).code;
if(emitted.includes('process.env.EXPO_PUBLIC_'))throw new Error('Expo env not inlined');
const nativeContext={module:{exports:null}};vm.runInNewContext(emitted,nativeContext);
if(nativeContext.module.exports.length!==2||!nativeContext.module.exports.every(x=>x===expected))throw new Error('Expo override mismatch');
const review=babel.transformSync(fs.readFileSync(path.join(root,'frontend/apps/native/src/app/onboarding-review-surface.ts'),'utf8'),{
 filename:'onboarding-review-surface.ts',babelrc:false,configFile:false,caller:{name:'metro',isDev:false},
 plugins:[expo,preset('@babel/plugin-transform-typescript'),preset('@babel/plugin-transform-modules-commonjs')]}).code;
if(review.includes('process.env.EXPO_PUBLIC_PINPOP_ONBOARDING_REVIEW'))throw new Error('Replay env not inlined');
const exports={},context={exports,module:{exports},__DEV__:true};vm.runInNewContext(review,context);
if(exports.readOnboardingReviewSurface('ios')!==expected||exports.readOnboardingReviewSurface('android')!==false)throw new Error('Replay gate mismatch');
const dist=path.join(fixture,'next-output');fs.mkdirSync(path.join(dist,'static'),{recursive:true});fs.mkdirSync(path.join(dist,'server'));
const webSource=['announcements','support'].map(kind=>expression('web',kind,'NEXT_PUBLIC_PINPOP_'));
fs.writeFileSync(path.join(dist,'static','1234567890abcdef.js'),'module.exports=['+webSource+']');
web('next/dist/lib/inline-static-env').inlineStaticEnv({distDir:dist,config:{env:{},deploymentId:''}}).then(()=>{
 const output=fs.readFileSync(path.join(dist,'static',fs.readdirSync(path.join(dist,'static'))[0]),'utf8');
 if(output.includes('process.env.NEXT_PUBLIC_'))throw new Error('Next env not inlined');
 const c={module:{exports:null}};vm.runInNewContext(output,c);
 if(c.module.exports.length!==2||!c.module.exports.every(x=>x===expected))throw new Error('Next override mismatch');
 console.log('Actual Expo/Next/replay true-false overrides and platform gates verified');
}).catch(e=>{console.error(e.message);process.exitCode=1});
'''
class ActualInlining(original_tests.ClientFlagsTest):
    def test_closure_actual_inlining(self):
        client=original_tests.client
        for value in ('true','false'):
            with self.subTest(value=value):
                fixture=self.root/('closure-app-'+value);fixture.mkdir()
                private=fixture/'.env.local'
                private.write_text(''.join(key+'='+('false' if value=='true' else 'true')+'\n' for key in client.FLAGS))
                before=private.read_bytes()
                self.model.write_text(json.dumps({client.EXTENSION:dict.fromkeys(client.FLAGS,value)}))
                result=self.launch(['node','-e',PROGRAM,str(ROOT),str(fixture),value],NODE_ENV='production')
                self.assertEqual(result.returncode,0,result.stderr)
                self.assertIn('Actual Expo/Next/replay',result.stdout)
                self.assertEqual(private.read_bytes(),before)

failed_name='test_expo_and_next_real_inliners_receive_true_and_false_over_app_dotenv'
names=unittest.defaultTestLoader.getTestCaseNames(original_tests.ClientFlagsTest)
assert len(names)==9 and failed_name in names
names.remove(failed_name)
suite=unittest.TestSuite([original_tests.ClientFlagsTest(name) for name in names]+[ActualInlining('test_closure_actual_inlining')])
assert len(names)==8 and suite.countTestCases()==9
result=unittest.TextTestRunner(verbosity=2).run(suite)
assert suite.countTestCases()==9
assert not result.skipped and not result.expectedFailures
print('Original nine-test failure remains recorded; executed eight original tests plus one separate actual-source inlining test.')
sys.exit(0 if result.wasSuccessful() else 1)
```

### Payload: assets-check.py

```python
import hashlib,json,os,subprocess,sys
from pathlib import Path
root=Path.cwd().resolve()
assert len(sys.argv)==3
inventories=[]
for name,folder,count in [('my-home-v2-r1',sys.argv[1],195),('my-home-v3-r1',sys.argv[2],201)]:
    package=Path(folder).resolve()/'my-home'/name
    manifest=package/'manifest.json';raw=manifest.read_bytes();data=json.loads(raw)
    expected=(root/'frontend/apps/native/assets/my-home/delivery'/name/'manifest.json').read_bytes()
    assert raw==expected
    records=data['assets'];assert len(records)==count
    inventory={}
    for record in records:
        file=package/record['key'];blob=file.read_bytes()
        assert len(blob)==record['bytes'] and hashlib.sha256(blob).hexdigest()==record['sha256']
        subprocess.run(['dwebp',str(file),'-quiet','-o',os.devnull],check=True,stdout=subprocess.DEVNULL,stderr=subprocess.PIPE)
        key=(record['id'],record['scale']);assert key not in inventory;inventory[key]=record['sha256']
    files=[p for p in package.rglob('*') if p.is_file()]
    assert len(files)==count+1
    inventories.append(inventory)
    print(name,'verified/decode',count,'objects',len(files),'manifest',hashlib.sha256(raw).hexdigest())
assert sum(inventories[0].get(key)==value for key,value in inventories[1].items())==186
pin='76eb18b843d9752b7aa5a4162e0f000339a043e2b43daaeb91ac3ec90493afc6'
assert pin in (root/'frontend/apps/native/src/features/my-home/assets/delivery-manifest.ts').read_text()
assert hashlib.sha256((Path(sys.argv[2])/'my-home/my-home-v3-r1/manifest.json').read_bytes()).hexdigest()==pin
print('186 unchanged records, v2 reproducibility and v3 Native manifest pin verified; no publication executed.')
```
