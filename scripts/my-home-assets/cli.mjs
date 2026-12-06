import { parseArgs } from 'node:util';
import { realpathSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { DEFAULT_RELEASE, fail } from './manifest.mjs';
import { REPO_ROOT, packRelease, readRelease, verifyPackage } from './package.mjs';
import { publicationPlan, publishPackage, awsStore } from './publication.mjs';
import { servePackage } from './local-server.mjs';

export async function runCli(args, { repoRoot = REPO_ROOT, output = value => process.stdout.write(`${JSON.stringify(value)}\n`) } = {}) {
  const [command, ...rest] = args;
  const supported = {
    pack: ['release', 'output'], verify: ['release', 'root'], plan: ['release', 'root'],
    serve: ['release', 'root', 'host', 'port'], publish: ['release', 'root', 'execute', 'account-id', 'region', 'bucket'],
  }[command];
  if (!supported) fail('CLI_COMMAND');
  let values;
  try { ({ values } = parseArgs({ args: rest, strict: true, allowPositionals: false,
    options: Object.fromEntries(supported.map(key => [key, { type: key === 'execute' ? 'boolean' : 'string' }])) })); }
  catch { fail('CLI_ARGUMENT'); }
  const releaseId = values.release ?? DEFAULT_RELEASE;
  if (command === 'pack') {
    if (!values.output) fail('CLI_OUTPUT');
    const release = await packRelease({ repoRoot, releaseId, output: values.output });
    const result = publicationPlan(release); output(result); return result;
  }
  if (!values.root) fail('CLI_ROOT');
  const release = await readRelease(repoRoot, releaseId);
  const binding = { root: values.root, releaseId, manifestSha256: release.sha256 };
  if (command === 'serve') {
    if (values.port !== undefined && !/^[1-9][0-9]{0,4}$/.test(values.port)) fail('CLI_PORT');
    const server = await servePackage({ ...binding, host: values.host ?? '127.0.0.1', port: Number(values.port ?? 8787) });
    output({ releaseId, manifestSha256: release.sha256, listening: true });
    return server;
  }
  const verified = await verifyPackage(binding);
  if (command === 'publish') {
    if (!values.execute) { const result = { ...publicationPlan(verified), executed: false }; output(result); return result; }
    const result = await publishPackage({ ...binding, store: awsStore({ accountId: values['account-id'],
      region: values.region, bucket: values.bucket }) });
    output(result); return result;
  }
  const result = publicationPlan(verified); output(result); return result;
}

if (process.argv[1] && realpathSync(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    const result = await runCli(process.argv.slice(2));
    if (result?.close) {
      let closing = false;
      const close = async () => { if (!closing) { closing = true; await result.close(); } };
      process.once('SIGINT', close); process.once('SIGTERM', close);
    }
  } catch (error) {
    process.stderr.write(`${JSON.stringify({ error: /^[A-Z_]+$/.test(error.code ?? '') ? error.code : 'ASSET_COMMAND_FAILED' })}\n`);
    process.exitCode = 1;
  }
}
