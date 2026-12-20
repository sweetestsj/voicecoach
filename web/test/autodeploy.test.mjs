import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const REPO_ROOT = path.resolve(__dirname, '..', '..');
const AUTO_DEPLOY_SCRIPT = path.join(REPO_ROOT, 'scripts', 'mac-auto-deploy.sh');
const INSTALL_SCRIPT = path.join(REPO_ROOT, 'scripts', 'install-mac-autodeploy.sh');
const COMPOSE_FILE = path.join(REPO_ROOT, 'docker-compose.yml');

function runBash(scriptPath, args = [], env = {}) {
  return spawnSync('bash', [scriptPath, ...args], {
    env: {
      ...process.env,
      ...env,
    },
    encoding: 'utf8',
  });
}

function runGit(cwd, args) {
  return execFileSync('git', args, {
    cwd,
    encoding: 'utf8',
    env: {
      ...process.env,
      GIT_AUTHOR_NAME: 'VoiceCoach Test',
      GIT_AUTHOR_EMAIL: 'test@example.com',
      GIT_COMMITTER_NAME: 'VoiceCoach Test',
      GIT_COMMITTER_EMAIL: 'test@example.com',
    },
  }).trim();
}

async function writeExecutable(filePath, content) {
  await fs.writeFile(filePath, content, { encoding: 'utf8', mode: 0o755 });
  await fs.chmod(filePath, 0o755);
}

test('auto-deploy scripts are executable, pass bash -n, and docker-compose preserves loopback binding + GIT_SHA', async () => {
  for (const scriptPath of [AUTO_DEPLOY_SCRIPT, INSTALL_SCRIPT]) {
    const stat = await fs.stat(scriptPath);
    assert.ok(
      (stat.mode & 0o111) !== 0,
      `Expected executable bit set on ${path.basename(scriptPath)}`,
    );
    const syntax = spawnSync('bash', ['-n', scriptPath], { encoding: 'utf8' });
    assert.equal(syntax.status, 0, `bash -n failed for ${scriptPath}: ${syntax.stderr}`);
  }

  const autoDeployContent = await fs.readFile(AUTO_DEPLOY_SCRIPT, 'utf8');
  assert.match(
    autoDeployContent,
    /export PATH="\/opt\/homebrew\/bin:\/usr\/local\/bin:\/usr\/bin:\/bin:\/usr\/sbin:\/sbin:\$\{PATH:-\}"/,
  );

  const composeContent = await fs.readFile(COMPOSE_FILE, 'utf8');
  assert.match(composeContent, /"127\.0\.0\.1:\$\{VOICECOACH_PORT:-8765\}:8765"/);
  assert.match(composeContent, /GIT_SHA:\s*"\$\{VOICECOACH_GIT_SHA:-dev\}"/);
  assert.match(composeContent, /VOICECOACH_GIT_SHA:\s*"\$\{VOICECOACH_GIT_SHA:-dev\}"/);
});

test('mac-auto-deploy.sh exits 0 gracefully when repo dir is missing or not a git repository', async () => {
  const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), 'vc-autodeploy-missing-'));
  const dockerLog = path.join(tmpDir, 'docker.log');
  const fakeDocker = path.join(tmpDir, 'docker');
  await writeExecutable(
    fakeDocker,
    `#!/usr/bin/env bash
printf '%s\\n' "$*" >> "${dockerLog}"
exit 0
`,
  );

  try {
    const missingDir = path.join(tmpDir, 'does-not-exist');
    const missingRes = runBash(AUTO_DEPLOY_SCRIPT, [], {
      VOICECOACH_REPO_DIR: missingDir,
      VOICECOACH_LOCK_DIR: path.join(tmpDir, 'lock-missing'),
      VOICECOACH_DOCKER_BIN: fakeDocker,
    });
    assert.equal(missingRes.status, 0, missingRes.stderr);
    assert.match(missingRes.stdout, /Repo directory not found/);

    const plainDir = path.join(tmpDir, 'not-a-repo');
    await fs.mkdir(plainDir);
    const nonGitRes = runBash(AUTO_DEPLOY_SCRIPT, [], {
      VOICECOACH_REPO_DIR: plainDir,
      VOICECOACH_LOCK_DIR: path.join(tmpDir, 'lock-nongit'),
      VOICECOACH_DOCKER_BIN: fakeDocker,
    });
    assert.equal(nonGitRes.status, 0, nonGitRes.stderr);
    assert.match(nonGitRes.stdout, /not a git repository/);

    await assert.rejects(() => fs.access(dockerLog));
  } finally {
    await fs.rm(tmpDir, { recursive: true, force: true });
  }
});

test('mac-auto-deploy.sh exits 0 gracefully when docker info fails', async () => {
  const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), 'vc-autodeploy-nodocker-'));
  const repoDir = path.join(tmpDir, 'repo');
  const dockerLog = path.join(tmpDir, 'docker.log');
  const fakeDocker = path.join(tmpDir, 'docker');
  await fs.mkdir(repoDir);
  runGit(repoDir, ['init', '-b', 'main']);

  await writeExecutable(
    fakeDocker,
    `#!/usr/bin/env bash
printf '%s\\n' "$*" >> "${dockerLog}"
if [[ "\${1:-}" == "info" ]]; then
  exit 1
fi
exit 0
`,
  );

  try {
    const lockDir = path.join(tmpDir, 'lock');
    const res = runBash(AUTO_DEPLOY_SCRIPT, [], {
      VOICECOACH_REPO_DIR: repoDir,
      VOICECOACH_LOCK_DIR: lockDir,
      VOICECOACH_DOCKER_BIN: fakeDocker,
    });
    assert.equal(res.status, 0, res.stderr);
    assert.match(res.stdout, /Docker daemon is not ready/);
    const logged = await fs.readFile(dockerLog, 'utf8');
    assert.equal(logged.trim(), 'info');
    await assert.rejects(() => fs.access(lockDir));
  } finally {
    await fs.rm(tmpDir, { recursive: true, force: true });
  }
});

test('mac-auto-deploy.sh skips unchanged HEAD silently, respects active lock, and deploys with VOICECOACH_GIT_SHA on remote advance', async () => {
  const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), 'vc-autodeploy-git-'));
  const bareDir = path.join(tmpDir, 'origin.git');
  const workDir = path.join(tmpDir, 'work');
  const pusherDir = path.join(tmpDir, 'pusher');
  const lockDir = path.join(tmpDir, 'autodeploy.lock');
  const dockerLog = path.join(tmpDir, 'docker.log');
  const fakeDocker = path.join(tmpDir, 'docker');

  await writeExecutable(
    fakeDocker,
    `#!/usr/bin/env bash
if [[ "\${1:-}" == "info" ]]; then
  exit 0
fi
printf 'SHA=%s ARGS=%s\\n' "\${VOICECOACH_GIT_SHA:-}" "$*" >> "${dockerLog}"
exit 0
`,
  );

  try {
    await fs.mkdir(bareDir);
    runGit(bareDir, ['init', '--bare', '-b', 'main']);

    runGit(tmpDir, ['clone', bareDir, workDir]);
    runGit(workDir, ['checkout', '-B', 'main']);
    await fs.writeFile(path.join(workDir, 'README.md'), 'v1\n', 'utf8');
    runGit(workDir, ['add', 'README.md']);
    runGit(workDir, ['commit', '-m', 'initial commit']);
    runGit(workDir, ['push', '-u', 'origin', 'main']);
    const initialSha = runGit(workDir, ['rev-parse', 'HEAD']);

    // Case 1: HEAD == origin/main -> quiet exit 0, zero docker compose calls, lock released
    const noopRes = runBash(AUTO_DEPLOY_SCRIPT, [], {
      VOICECOACH_REPO_DIR: workDir,
      VOICECOACH_BRANCH: 'main',
      VOICECOACH_LOCK_DIR: lockDir,
      VOICECOACH_DOCKER_BIN: fakeDocker,
    });
    assert.equal(noopRes.status, 0, noopRes.stderr);
    assert.equal(noopRes.stdout, '');
    assert.equal(noopRes.stderr, '');
    await assert.rejects(() => fs.access(dockerLog));
    await assert.rejects(() => fs.access(lockDir));

    // Advance origin/main via a separate pusher clone
    runGit(tmpDir, ['clone', '-b', 'main', bareDir, pusherDir]);
    await fs.writeFile(path.join(pusherDir, 'README.md'), 'v2\n', 'utf8');
    runGit(pusherDir, ['add', 'README.md']);
    runGit(pusherDir, ['commit', '-m', 'second commit']);
    runGit(pusherDir, ['push', 'origin', 'main']);
    const newSha = runGit(pusherDir, ['rev-parse', 'HEAD']);
    assert.notEqual(newSha, initialSha);

    // Case 2: Active lock dir -> skips quietly without clobbering existing lock
    await fs.mkdir(lockDir);
    const lockedRes = runBash(AUTO_DEPLOY_SCRIPT, [], {
      VOICECOACH_REPO_DIR: workDir,
      VOICECOACH_BRANCH: 'main',
      VOICECOACH_LOCK_DIR: lockDir,
      VOICECOACH_DOCKER_BIN: fakeDocker,
    });
    assert.equal(lockedRes.status, 0, lockedRes.stderr);
    assert.equal(lockedRes.stdout, '');
    await assert.rejects(() => fs.access(dockerLog));
    const stillLocked = await fs.stat(lockDir);
    assert.ok(stillLocked.isDirectory());
    assert.equal(runGit(workDir, ['rev-parse', 'HEAD']), initialSha);
    await fs.rmdir(lockDir);

    // Case 3: Remote advanced & unlocked -> pulls ff-only, exports VOICECOACH_GIT_SHA, recreates container
    const deployRes = runBash(AUTO_DEPLOY_SCRIPT, [], {
      VOICECOACH_REPO_DIR: workDir,
      VOICECOACH_BRANCH: 'main',
      VOICECOACH_LOCK_DIR: lockDir,
      VOICECOACH_DOCKER_BIN: fakeDocker,
    });
    assert.equal(deployRes.status, 0, deployRes.stderr);
    assert.equal(runGit(workDir, ['rev-parse', 'HEAD']), newSha);
    assert.equal(await fs.readFile(path.join(workDir, 'README.md'), 'utf8'), 'v2\n');
    assert.match(deployRes.stdout, new RegExp(`${initialSha}\\s*->\\s*${newSha}`));
    assert.match(deployRes.stdout, new RegExp(`VOICECOACH_GIT_SHA=${newSha}`));

    const composeCalls = (await fs.readFile(dockerLog, 'utf8')).trim().split('\n');
    assert.deepEqual(composeCalls, [
      `SHA=${newSha} ARGS=compose up -d --build --force-recreate`,
    ]);
    await assert.rejects(() => fs.access(lockDir));

    // Case 4: Running again right after deploy is a quiet no-op
    const postDeployNoop = runBash(AUTO_DEPLOY_SCRIPT, [], {
      VOICECOACH_REPO_DIR: workDir,
      VOICECOACH_BRANCH: 'main',
      VOICECOACH_LOCK_DIR: lockDir,
      VOICECOACH_DOCKER_BIN: fakeDocker,
    });
    assert.equal(postDeployNoop.status, 0, postDeployNoop.stderr);
    assert.equal(postDeployNoop.stdout, '');
    const composeCallsAfter = (await fs.readFile(dockerLog, 'utf8')).trim().split('\n');
    assert.equal(composeCallsAfter.length, 1);
  } finally {
    await fs.rm(tmpDir, { recursive: true, force: true });
  }
});

test('install-mac-autodeploy.sh writes valid LaunchAgent plist idempotently, escapes XML, and supports --uninstall', async () => {
  const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), 'vc-install-launchd-'));
  const fakeHome = path.join(tmpDir, 'home');
  const fakeRepo = path.join(tmpDir, 'repo&demo');
  const scriptsDir = path.join(fakeRepo, 'scripts');
  const fakeLaunchctl = path.join(tmpDir, 'launchctl');
  const launchctlLog = path.join(tmpDir, 'launchctl.log');
  const uid = process.getuid();

  await fs.mkdir(fakeHome, { recursive: true });
  await fs.mkdir(scriptsDir, { recursive: true });
  await writeExecutable(path.join(scriptsDir, 'mac-auto-deploy.sh'), '#!/usr/bin/env bash\nexit 0\n');
  await writeExecutable(
    fakeLaunchctl,
    `#!/usr/bin/env bash
printf '%s\\n' "$*" >> "${launchctlLog}"
exit 0
`,
  );

  const expectedPlist = path.join(
    fakeHome,
    'Library',
    'LaunchAgents',
    'com.voicecoach.autodeploy.plist',
  );
  const expectedLogDir = path.join(fakeHome, 'Library', 'Logs');

  try {
    const env = {
      HOME: fakeHome,
      VOICECOACH_REPO_DIR: fakeRepo,
      VOICECOACH_LAUNCHCTL: fakeLaunchctl,
    };

    // Install twice to prove idempotency
    const first = runBash(INSTALL_SCRIPT, [], env);
    assert.equal(first.status, 0, first.stderr);
    const second = runBash(INSTALL_SCRIPT, [], env);
    assert.equal(second.status, 0, second.stderr);

    assert.ok((await fs.stat(expectedLogDir)).isDirectory());
    const plist = await fs.readFile(expectedPlist, 'utf8');
    assert.match(plist, /<key>Label<\/key>\s*<string>com\.voicecoach\.autodeploy<\/string>/);
    assert.match(plist, /<string>\/bin\/bash<\/string>/);
    assert.match(plist, /repo&amp;demo\/scripts\/mac-auto-deploy\.sh/);
    assert.match(plist, /<key>WorkingDirectory<\/key>\s*<string>.*repo&amp;demo<\/string>/);
    assert.match(plist, /<key>RunAtLoad<\/key>\s*<true\/>/);
    assert.match(plist, /<key>StartInterval<\/key>\s*<integer>60<\/integer>/);
    assert.match(plist, /voicecoach-autodeploy\.log/);
    assert.match(plist, /\/opt\/homebrew\/bin:\/usr\/local\/bin/);
    assert.match(plist, /<key>VOICECOACH_REPO_DIR<\/key>\s*<string>.*repo&amp;demo<\/string>/);

    // Uninstall
    const uninstall = runBash(INSTALL_SCRIPT, ['--uninstall'], env);
    assert.equal(uninstall.status, 0, uninstall.stderr);
    await assert.rejects(() => fs.access(expectedPlist));

    const calls = (await fs.readFile(launchctlLog, 'utf8')).trim().split('\n');
    assert.deepEqual(calls, [
      `bootout gui/${uid} ${expectedPlist}`,
      `bootstrap gui/${uid} ${expectedPlist}`,
      `bootout gui/${uid} ${expectedPlist}`,
      `bootstrap gui/${uid} ${expectedPlist}`,
      `bootout gui/${uid} ${expectedPlist}`,
    ]);

    // Fail-closed checks: unknown flag and missing deploy script
    const badArg = runBash(INSTALL_SCRIPT, ['--bogus'], env);
    assert.notEqual(badArg.status, 0);

    const missingScript = runBash(INSTALL_SCRIPT, [], {
      HOME: fakeHome,
      VOICECOACH_REPO_DIR: path.join(tmpDir, 'empty-repo'),
      VOICECOACH_LAUNCHCTL: fakeLaunchctl,
    });
    assert.notEqual(missingScript.status, 0);
  } finally {
    await fs.rm(tmpDir, { recursive: true, force: true });
  }
});
