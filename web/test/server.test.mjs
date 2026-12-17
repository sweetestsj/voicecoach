import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';

import { createVoiceCoachServer, sanitizeBasePath } from '../server.mjs';

function rawHttpRequest(port, method, requestPath) {
  return new Promise((resolve, reject) => {
    const req = http.request(
      {
        host: '127.0.0.1',
        port,
        method,
        path: requestPath,
      },
      (res) => {
        const chunks = [];
        res.on('data', (chunk) => chunks.push(chunk));
        res.on('end', () => {
          resolve({
            status: res.statusCode,
            headers: res.headers,
            body: Buffer.concat(chunks),
          });
        });
      },
    );
    req.on('error', reject);
    req.end();
  });
}

async function withServer(options, fn) {
  const server = createVoiceCoachServer({
    host: '127.0.0.1',
    port: 0,
    basePath: '/voicecoach',
    ...options,
  });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const addr = server.address();
  const port = typeof addr === 'object' && addr ? addr.port : 0;
  try {
    await fn(port);
  } finally {
    await new Promise((resolve) => {
      server.close(resolve);
      server.closeAllConnections?.();
    });
  }
}

test('sanitizeBasePath enforces canonical leading slash without trailing slash or allows empty root', () => {
  assert.equal(sanitizeBasePath(undefined), '/voicecoach');
  assert.equal(sanitizeBasePath('/voicecoach'), '/voicecoach');
  assert.equal(sanitizeBasePath('/voicecoach/'), '/voicecoach');
  assert.equal(sanitizeBasePath('voicecoach/'), '/voicecoach');
  assert.equal(sanitizeBasePath(''), '');
  assert.equal(sanitizeBasePath('/'), '');
  assert.equal(sanitizeBasePath('/../bad'), '/voicecoach');
});

test('HTTP server serves /voicecoach/*, stripped /*, redirects /voicecoach -> /voicecoach/, and sets correct MIME types', async () => {
  const missingApk = path.join(os.tmpdir(), `voicecoach-missing-${Date.now()}.apk`);
  await withServer({ apkPath: missingApk }, async (port) => {
    const redir = await rawHttpRequest(port, 'GET', '/voicecoach');
    assert.equal(redir.status, 302);
    assert.equal(redir.headers.location, '/voicecoach/');

    const redirQuery = await rawHttpRequest(port, 'GET', '/voicecoach?mode=drive');
    assert.equal(redirQuery.status, 302);
    assert.equal(redirQuery.headers.location, '/voicecoach/?mode=drive');

    const indexPrefixed = await rawHttpRequest(port, 'GET', '/voicecoach/');
    assert.equal(indexPrefixed.status, 200);
    assert.match(indexPrefixed.headers['content-type'], /^text\/html/);
    const html = indexPrefixed.body.toString('utf8');
    assert.match(html, /href="\.\/styles\.css"/);
    assert.match(html, /src="\.\/app\.js"/);
    assert.doesNotMatch(html, /https:\/\/cdn/i);

    const indexRoot = await rawHttpRequest(port, 'GET', '/');
    assert.equal(indexRoot.status, 200);
    assert.match(indexRoot.headers['content-type'], /^text\/html/);

    const healthPrefixed = await rawHttpRequest(port, 'GET', '/voicecoach/healthz');
    assert.equal(healthPrefixed.status, 200);
    assert.deepEqual(JSON.parse(healthPrefixed.body.toString('utf8')), {
      ok: true,
      basePath: '/voicecoach',
    });

    const healthRoot = await rawHttpRequest(port, 'GET', '/healthz');
    assert.equal(healthRoot.status, 200);
    assert.deepEqual(JSON.parse(healthRoot.body.toString('utf8')), {
      ok: true,
      basePath: '/voicecoach',
    });

    const headHealth = await rawHttpRequest(port, 'HEAD', '/voicecoach/healthz');
    assert.equal(headHealth.status, 200);
    assert.equal(headHealth.body.length, 0);

    const statusMissing = await rawHttpRequest(port, 'GET', '/voicecoach/api/status');
    assert.equal(statusMissing.status, 200);
    assert.deepEqual(JSON.parse(statusMissing.body.toString('utf8')), {
      ok: true,
      basePath: '/voicecoach',
      apkAvailable: false,
      apkSizeBytes: 0,
    });

    const apkMissing = await rawHttpRequest(port, 'GET', '/voicecoach/apk/app-release.apk');
    assert.equal(apkMissing.status, 404);

    const coreModule = await rawHttpRequest(port, 'GET', '/voicecoach/src/core/music.mjs');
    assert.equal(coreModule.status, 200);
    assert.match(coreModule.headers['content-type'], /^text\/javascript/);

    const css = await rawHttpRequest(port, 'GET', '/voicecoach/styles.css');
    assert.equal(css.status, 200);
    assert.match(css.headers['content-type'], /^text\/css/);
  });
});

test('HTTP server streams Release APK when present and strictly rejects traversal and unsupported methods', async () => {
  const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), 'voicecoach-apk-test-'));
  const apkFile = path.join(tmpDir, 'app-release.apk');
  const apkPayload = Buffer.from('PK\x03\x04FAKE_APK_BINARY_PAYLOAD');
  await fs.writeFile(apkFile, apkPayload);

  try {
    await withServer({ apkPath: apkFile }, async (port) => {
      const statusRes = await rawHttpRequest(port, 'GET', '/api/status');
      assert.equal(statusRes.status, 200);
      assert.deepEqual(JSON.parse(statusRes.body.toString('utf8')), {
        ok: true,
        basePath: '/voicecoach',
        apkAvailable: true,
        apkSizeBytes: apkPayload.length,
      });

      const apkRes = await rawHttpRequest(port, 'GET', '/voicecoach/apk/app-release.apk');
      assert.equal(apkRes.status, 200);
      assert.equal(apkRes.headers['content-type'], 'application/vnd.android.package-archive');
      assert.equal(
        apkRes.headers['content-disposition'],
        'attachment; filename="voicecoach-release.apk"',
      );
      assert.deepEqual(apkRes.body, apkPayload);

      // Method guard
      const postRes = await rawHttpRequest(port, 'POST', '/voicecoach/healthz');
      assert.equal(postRes.status, 405);
      assert.equal(postRes.headers.allow, 'GET, HEAD');

      // Traversal & confinement rejections
      for (const badPath of [
        '/%2e%2e/server.mjs',
        '/voicecoach/../../../etc/passwd',
        '/voicecoach/src/core/../../server.mjs',
        '/voicecoach/..%2fserver.mjs',
        '/voicecoach/%00index.html',
      ]) {
        const res = await rawHttpRequest(port, 'GET', badPath);
        assert.equal(res.status, 403, `Expected 403 for ${badPath}, got ${res.status}`);
      }

      const serverLeak = await rawHttpRequest(port, 'GET', '/voicecoach/server.mjs');
      assert.equal(serverLeak.status, 404);
    });
  } finally {
    await fs.rm(tmpDir, { recursive: true, force: true });
  }
});

test('HTTP server supports root basePath="" cleanly', async () => {
  await withServer({ basePath: '' }, async (port) => {
    const rootRes = await rawHttpRequest(port, 'GET', '/');
    assert.equal(rootRes.status, 200);
    assert.match(rootRes.headers['content-type'], /^text\/html/);

    const healthRes = await rawHttpRequest(port, 'GET', '/healthz');
    assert.equal(healthRes.status, 200);
    assert.deepEqual(JSON.parse(healthRes.body.toString('utf8')), {
      ok: true,
      basePath: '',
    });
  });
});
