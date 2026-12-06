import { spawn } from 'node:child_process';
import { rmSync } from 'node:fs';
import { lstat, mkdir, open, rm } from 'node:fs/promises';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const repositoryRoot = fileURLToPath(new URL('../../../../', import.meta.url));
const webRoot = fileURLToPath(new URL('../', import.meta.url));
const probe = join(webRoot, 'out', 'api', '__pinpop_cache_safety_probe__', 'route.js');
const auditScript = join(webRoot, 'scripts', 'verify-static-export.mjs');
const buildEnvironment = { ...process.env };
for (const key of Object.keys(buildEnvironment)) {
  if (key.toUpperCase() === 'TURBO_FORCE') delete buildEnvironment[key];
}

const windowsCommandProcessor =
  Object.entries(buildEnvironment).find(([key]) => key.toUpperCase() === 'COMSPEC')?.[1] ??
  'cmd.exe';
const maxBuffer = 64 * 1024 * 1024;
const shutdownGracePeriodMs = 5_000;
const shutdownKillPeriodMs = 5_000;
let activeChild = null;
let probeCreated = false;
let handlingSignal = false;
let signalExitPromise = null;
let processTreeShutdownFailed = false;
let probeCreationPromise = null;
let outputDestinationFailure = null;
let activeOutputFailureHandler = null;
const signalHandlers = new Map();

function handleOutputDestinationFailure(error) {
  outputDestinationFailure ??= new Error(`command output destination failed: ${error.message}`, {
    cause: error,
  });
  if (activeOutputFailureHandler) activeOutputFailureHandler(outputDestinationFailure);
  else process.exitCode = 1;
}

process.stdout.on('error', handleOutputDestinationFailure);
process.stderr.on('error', handleOutputDestinationFailure);

function wait(delayMs) {
  return new Promise((resolve) => setTimeout(resolve, delayMs));
}

function processGroupExists(processGroupId) {
  try {
    process.kill(-processGroupId, 0);
    return true;
  } catch (error) {
    if (error?.code === 'ESRCH') return false;
    if (error?.code === 'EPERM') return true;
    throw error;
  }
}

async function waitForProcessGroupExit(processGroupId, timeoutMs) {
  const deadline = Date.now() + timeoutMs;
  while (processGroupExists(processGroupId)) {
    if (Date.now() >= deadline) return false;
    await wait(50);
  }
  return true;
}

function signalProcessGroup(processGroupId, signal) {
  try {
    process.kill(-processGroupId, signal);
  } catch (error) {
    if (error?.code !== 'ESRCH') throw error;
  }
}

async function waitForChildExit(child, timeoutMs) {
  if (child.exitCode !== null || child.signalCode !== null) return true;
  return new Promise((resolve) => {
    const onClose = () => {
      clearTimeout(timeout);
      resolve(true);
    };
    const timeout = setTimeout(() => {
      child.off('close', onClose);
      resolve(false);
    }, timeoutMs);
    child.once('close', onClose);
  });
}

async function terminateWindowsProcessTree(child) {
  await new Promise((resolve, reject) => {
    const terminator = spawn('taskkill.exe', ['/pid', String(child.pid), '/t', '/f'], {
      env: buildEnvironment,
      stdio: 'ignore',
      windowsHide: true,
    });
    let settled = false;
    const timeout = setTimeout(() => {
      terminator.kill();
      finish(new Error('taskkill process-tree termination timed out'));
    }, shutdownGracePeriodMs);
    const finish = (error) => {
      if (settled) return;
      settled = true;
      clearTimeout(timeout);
      if (error) reject(error);
      else resolve();
    };
    terminator.once('error', (error) => finish(error));
    terminator.once('close', (status, signal) => {
      if (status === 0 && signal === null) finish();
      else finish(new Error(`taskkill process-tree termination failed with status ${status}`));
    });
  });
  if (!(await waitForChildExit(child, shutdownKillPeriodMs))) {
    throw new Error('Windows process tree did not exit after taskkill completed');
  }
}

async function terminateProcessTree(child, signal) {
  if (!child?.pid) return;
  if (process.platform === 'win32') {
    await terminateWindowsProcessTree(child);
    return;
  }

  signalProcessGroup(child.pid, signal);
  if (await waitForProcessGroupExit(child.pid, shutdownGracePeriodMs)) return;
  signalProcessGroup(child.pid, 'SIGKILL');
  if (!(await waitForProcessGroupExit(child.pid, shutdownKillPeriodMs))) {
    throw new Error('process group survived SIGKILL escalation');
  }
}

function run(command, args) {
  if (outputDestinationFailure) return Promise.reject(outputDestinationFailure);

  return new Promise((resolve, reject) => {
    const child = spawn(command, args, {
      cwd: repositoryRoot,
      detached: process.platform !== 'win32',
      env: buildEnvironment,
      stdio: ['inherit', 'pipe', 'pipe'],
    });
    activeChild = child;

    const stdout = [];
    const stderr = [];
    const outputStreams = [child.stdout, child.stderr];
    let capturedBytes = 0;
    let outputFailure = null;
    let treeTerminationResult = null;

    const beginOutputFailure = (error) => {
      if (outputFailure) return;
      outputFailure = error;
      for (const outputStream of outputStreams) outputStream.resume();
      treeTerminationResult = terminateProcessTree(child, 'SIGTERM').then(
        () => null,
        (terminationError) => {
          processTreeShutdownFailed = true;
          if (activeChild === child) activeChild = null;
          child.stdout.destroy();
          child.stderr.destroy();
          child.unref();
          reject(terminationError);
          return terminationError;
        },
      );
    };
    activeOutputFailureHandler = beginOutputFailure;

    const capture = (stream, chunks, destination) => {
      stream.on('data', (chunk) => {
        if (outputFailure) return;
        capturedBytes += chunk.length;
        if (capturedBytes > maxBuffer) {
          beginOutputFailure(new Error(`command output exceeded ${maxBuffer} bytes`));
          return;
        }
        chunks.push(chunk);
        try {
          if (!destination.write(chunk)) {
            stream.pause();
            destination.once('drain', () => {
              if (!outputFailure) stream.resume();
            });
          }
        } catch (error) {
          handleOutputDestinationFailure(error);
        }
      });
    };

    capture(child.stdout, stdout, process.stdout);
    capture(child.stderr, stderr, process.stderr);

    child.once('error', (error) => {
      if (activeChild === child) activeChild = null;
      if (activeOutputFailureHandler === beginOutputFailure) activeOutputFailureHandler = null;
      reject(error);
    });
    child.once('close', async (status, signal) => {
      if (activeChild === child) activeChild = null;
      if (activeOutputFailureHandler === beginOutputFailure) activeOutputFailureHandler = null;
      if (outputFailure) {
        const terminationError = await treeTerminationResult;
        if (terminationError) {
          processTreeShutdownFailed = true;
          reject(terminationError);
          return;
        }
        reject(outputFailure);
        return;
      }
      if (signal !== null) {
        reject(new Error(`command terminated by signal: ${signal}`));
        return;
      }
      resolve({
        status,
        stdout: Buffer.concat(stdout).toString('utf8'),
        stderr: Buffer.concat(stderr).toString('utf8'),
      });
    });
  });
}

async function exists(path) {
  try {
    await lstat(path);
    return true;
  } catch (error) {
    if (error?.code === 'ENOENT') return false;
    throw error;
  }
}

function build() {
  if (process.platform === 'win32') {
    return run(windowsCommandProcessor, ['/d', '/s', '/c', 'pnpm.cmd run web:build']);
  }
  return run('pnpm', ['run', 'web:build']);
}

async function cleanupProbe() {
  if (!probeCreated) return;
  await rm(probe, { force: true });
  probeCreated = false;
}

async function createProbe() {
  const handle = await open(probe, 'wx', 0o600);
  probeCreated = true;
  try {
    await handle.writeFile('pinpop cache safety probe\n');
  } finally {
    await handle.close();
  }
}

function removeSignalHandlers() {
  for (const [signal, handler] of signalHandlers) process.off(signal, handler);
  signalHandlers.clear();
}

async function handleSignal(signal) {
  if (handlingSignal) return;
  handlingSignal = true;
  let processTreeTerminated = false;
  try {
    await terminateProcessTree(activeChild, signal);
    processTreeTerminated = true;
  } catch {
    processTreeShutdownFailed = true;
    process.stderr.write('cache-safety process tree shutdown could not be confirmed\n');
  } finally {
    if (probeCreationPromise) {
      try {
        await probeCreationPromise;
      } catch {
        // Ownership is recorded after open succeeds; cleanup below handles partial writes.
      }
    }
    try {
      if (processTreeTerminated && probeCreated) {
        rmSync(probe, { force: true });
        probeCreated = false;
      }
    } finally {
      removeSignalHandlers();
      if (process.platform === 'win32') {
        process.exit(signal === 'SIGINT' ? 130 : 143);
      }
      process.kill(process.pid, signal);
    }
  }
}

for (const signal of ['SIGINT', 'SIGTERM']) {
  const handler = () => {
    if (!signalExitPromise) signalExitPromise = handleSignal(signal);
  };
  signalHandlers.set(signal, handler);
  process.on(signal, handler);
}

try {
  if (await exists(probe)) {
    throw new Error('cache-safety probe already exists; refusing to overwrite it');
  }

  const baseline = await build();
  if (baseline.status !== 0) {
    throw new Error(`baseline public Web build failed with status ${baseline.status}`);
  }

  await mkdir(dirname(probe), { recursive: true });
  probeCreationPromise = createProbe();
  try {
    await probeCreationPromise;
  } finally {
    probeCreationPromise = null;
  }
  if (handlingSignal) await signalExitPromise;
  if (outputDestinationFailure) throw outputDestinationFailure;

  const rebuilt = await build();
  const probeRemains = await exists(probe);
  if (outputDestinationFailure) throw outputDestinationFailure;
  if (rebuilt.status === 0) {
    if (probeRemains) {
      throw new Error('public Web build returned success while the forbidden probe remained');
    }
    const audit = await run(process.execPath, [auditScript]);
    if (audit.status !== 0) {
      throw new Error(`standalone static export audit failed with status ${audit.status}`);
    }
  } else {
    const output = `${rebuilt.stdout ?? ''}\n${rebuilt.stderr ?? ''}`.replaceAll('\\', '/');
    const expectedDiagnostic =
      'api-artifact-forbidden: out/api/__pinpop_cache_safety_probe__/route.js';
    if (!probeRemains || !output.includes(expectedDiagnostic)) {
      throw new Error(
        `public Web build failed without rejecting the remaining probe via the live audit (status ${rebuilt.status})`,
      );
    }
  }

  process.stdout.write('Web build cache safety: pass\n');
} finally {
  if (signalExitPromise) {
    await signalExitPromise;
  } else {
    if (!processTreeShutdownFailed) await cleanupProbe();
    removeSignalHandlers();
  }
}
