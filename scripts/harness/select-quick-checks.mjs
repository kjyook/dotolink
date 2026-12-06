import { writeFileSync, readFileSync } from 'node:fs';
import { readPolicyPaths, quickPolicyTriggered, selectPolicy } from './select-policy-checks.mjs';

if (![5, 6].includes(process.argv.length) || !['quick', 'scoped', 'full', 'check'].includes(process.argv[4])) {
  console.error('usage: select-quick-checks.mjs <paths.nul> <output> <requested-mode>');
  process.exit(2);
}

const [pathsFile, output, requestedMode] = process.argv.slice(2);
let paths;
try { paths = readPolicyPaths(pathsFile); }
catch (cause) { console.error(`error: ${cause.message}`); process.exit(1); }
const parity = paths.some((path) => path === 'package.json' || path === 'AGENTS.md' || path === 'CLAUDE.md'
  || path === '.codex/config.toml' || path === 'docs/harness/sdd.md'
  || path === 'scripts/harness/check-agent-parity.sh'
  || path.startsWith('.agents/') || path.startsWith('.claude/') || path.startsWith('.codex/agents/')
  || path.startsWith('docs/harness/roles/'));
// Only direct quick has the historical trigger exception. Automatic quick depth
// still honors the closed map, including unknown paths classified as documentation.
const contributions = process.argv[5] ? JSON.parse(readFileSync(process.argv[5], 'utf8')).contributions : {};
const policy = requestedMode === 'quick' ? quickPolicyTriggered(paths) : selectPolicy(paths, { contributions }).kind !== 'none';
writeFileSync(output, `parity=${parity ? 1 : 0}\npolicy=${policy ? 1 : 0}\n`);
