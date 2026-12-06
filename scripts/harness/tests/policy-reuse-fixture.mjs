import { renameSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

// Routing fixtures replace expensive components with sentinels. Keep their
// one-plan/one-component assertions; policy-reuse.mjs tests exercise the real driver.
// Exact separate infra contributions (including local observability) stay empty:
// this router must not turn registration into an implicit integration invocation.
export function stubPolicyRouting(root) {
  const path = join(root, 'scripts/harness/policy-reuse.mjs');
  renameSync(path, join(root, 'scripts/harness/policy-reuse.real.mjs'));
  writeFileSync(path, `export * from './policy-reuse.real.mjs';
import { readFileSync, realpathSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import { policyArguments } from './select-policy-checks.mjs';
if (process.argv[1] && process.argv[1] !== '-' && realpathSync(process.argv[1]) === fileURLToPath(import.meta.url)) {
  let command, args;
  if (process.argv[2] === 'run') {
    const context = JSON.parse(readFileSync(process.argv[3]));
    command = 'bash'; args = [fileURLToPath(new URL('./test-policy.sh', import.meta.url)), ...policyArguments(JSON.parse(readFileSync(context.plan)).policy)];
  } else { command = process.execPath; args = [fileURLToPath(new URL('./policy-reuse.real.mjs', import.meta.url)), ...process.argv.slice(2)]; }
  const result = spawnSync(command, args, {stdio:'inherit'}); process.exit(result.status ?? 1);
}
`);
}
