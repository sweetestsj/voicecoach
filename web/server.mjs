import fs from 'node:fs';
import fsp from 'node:fs/promises';
import http from 'node:http';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const DEFAULT_PORT = 8765;
const DEFAULT_HOST = '0.0.0.0';
const DEFAULT_BASE_PATH = '/voicecoach';
const DEFAULT_APK_PATH = '/workspace/app/build/outputs/apk/release/app-release.apk';
const DEFAULT_GIT_SHA = 'dev';

const MIME_TYPES = Object.freeze({
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.ico': 'image/x-icon',
  '.txt': 'text/plain; charset=utf-8',
  '.apk': 'application/vnd.android.package-archive',
});

/**
 * Normalizes BASE_PATH so it always starts with `/` and has no trailing slash,
 * or returns `""` when configured as root (`""` or `"/"`).
 * Fails closed to `"/voicecoach"` on unsafe characters or traversal segments.
 * @param {unknown} raw
 * @returns {string}
 */
export function sanitizeBasePath(raw) {
  if (raw === undefined || raw === null) {
    return DEFAULT_BASE_PATH;
  }
  if (typeof raw !== 'string') {
    return DEFAULT_BASE_PATH;
  }
  const trimmed = raw.trim();
  if (trimmed === '' || trimmed === '/') {
    return '';
  }
  if (/[\0\\?#\s]/.test(trimmed)) {
    return DEFAULT_BASE_PATH;
  }
  const collapsed = trimmed.replace(/\/+/g, '/').replace(/\/+$/, '');
  const withLeading = collapsed.startsWith('/') ? collapsed : `/${collapsed}`;
  if (withLeading === '/') {
    return '';
  }
  const segments = withLeading.split('/').slice(1);
  for (const seg of segments) {
    if (seg === '' || seg === '.' || seg === '..' || seg.includes('%')) {
      return DEFAULT_BASE_PATH;
    }
  }
  return withLeading;
}

function sanitizePort(rawPort) {
  if (rawPort === undefined || rawPort === null || rawPort === '') {
    return DEFAULT_PORT;
  }
  const parsed = typeof rawPort === 'number' ? rawPort : Number.parseInt(String(rawPort), 10);
  if (Number.isInteger(parsed) && parsed >= 0 && parsed <= 65535) {
    return parsed;
  }
  return DEFAULT_PORT;
}

/**
 * Sanitizes build/deploy git SHA metadata for status and health responses.
 * Fails closed to `"dev"` on non-strings, blanks, overlong values, or unsafe characters.
 * @param {unknown} raw
 * @returns {string}
 */
export function sanitizeGitSha(raw) {
  if (typeof raw !== 'string') {
    return DEFAULT_GIT_SHA;
  }
  const trimmed = raw.trim();
  if (trimmed.length === 0 || trimmed.length > 64) {
    return DEFAULT_GIT_SHA;
  }
  if (!/^[A-Za-z0-9._-]+$/.test(trimmed)) {
    return DEFAULT_GIT_SHA;
  }
  return trimmed;
}

function sendJson(res, statusCode, payload, method = 'GET') {
  const body = JSON.stringify(payload);
  res.writeHead(statusCode, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
    'Referrer-Policy': 'no-referrer',
    'X-Frame-Options': 'SAMEORIGIN',
  });
  if (method === 'HEAD') {
    res.end();
    return;
  }
  res.end(body);
}

function hasUnsafePathTokens(rawPathname) {
  if (typeof rawPathname !== 'string' || rawPathname.length === 0) {
    return true;
  }
  if (rawPathname.includes('\0') || rawPathname.includes('\\')) {
    return true;
  }
  const lower = rawPathname.toLowerCase();
  if (lower.includes('%00') || lower.includes('%5c')) {
    return true;
  }
  const rawSegments = rawPathname.split('/');
  for (const seg of rawSegments) {
    const segLower = seg.toLowerCase();
    if (
      segLower === '.' ||
      segLower === '..' ||
      segLower === '%2e' ||
      segLower === '%2e%2e' ||
      segLower === '.%2e' ||
      segLower === '%2e.'
    ) {
      return true;
    }
  }
  return false;
}

async function resolveSafeFile(rootRealDir, relativePath) {
  if (typeof relativePath !== 'string' || relativePath.length === 0) {
    return null;
  }
  const cleanRel = relativePath.replace(/^\/+/, '');
  if (cleanRel.length === 0 || cleanRel.includes('\0') || cleanRel.includes('\\')) {
    return null;
  }
  const segments = cleanRel.split('/');
  for (const seg of segments) {
    if (seg.length === 0 || seg === '.' || seg === '..' || seg.startsWith('.')) {
      return null;
    }
  }
  const candidate = path.resolve(rootRealDir, cleanRel);
  if (candidate !== rootRealDir && !candidate.startsWith(rootRealDir + path.sep)) {
    return null;
  }
  let realCandidate;
  try {
    realCandidate = await fsp.realpath(candidate);
  } catch {
    return null;
  }
  if (realCandidate !== rootRealDir && !realCandidate.startsWith(rootRealDir + path.sep)) {
    return null;
  }
  let stat;
  try {
    stat = await fsp.stat(realCandidate);
  } catch {
    return null;
  }
  if (!stat.isFile()) {
    return null;
  }
  return { filePath: realCandidate, stat };
}

function streamFile(res, filePath, stat, contentType, method, extraHeaders = {}) {
  res.writeHead(200, {
    'Content-Type': contentType,
    'Content-Length': stat.size,
    'X-Content-Type-Options': 'nosniff',
    'Referrer-Policy': 'no-referrer',
    'X-Frame-Options': 'SAMEORIGIN',
    ...extraHeaders,
  });
  if (method === 'HEAD') {
    res.end();
    return;
  }
  const stream = fs.createReadStream(filePath);
  stream.on('error', () => {
    if (!res.headersSent) {
      sendJson(res, 500, { ok: false, error: 'Failed to read file' }, method);
    } else {
      res.destroy();
    }
  });
  stream.pipe(res);
}

async function inspectApk(apkPath) {
  if (!apkPath || typeof apkPath !== 'string') {
    return { apkAvailable: false, apkSizeBytes: 0, stat: null };
  }
  try {
    const stat = await fsp.stat(apkPath);
    if (!stat.isFile()) {
      return { apkAvailable: false, apkSizeBytes: 0, stat: null };
    }
    return { apkAvailable: true, apkSizeBytes: stat.size, stat };
  } catch {
    return { apkAvailable: false, apkSizeBytes: 0, stat: null };
  }
}

/**
 * Creates a zero-dependency VoiceCoach HTTP server supporting both `${basePath}/*` and `/*` routes.
 * @param {object} [options]
 * @param {number} [options.port]
 * @param {string} [options.host]
 * @param {string} [options.basePath]
 * @param {string} [options.apkPath]
 * @param {string} [options.publicDir]
 * @param {string} [options.coreDir]
 * @param {string} [options.gitSha]
 * @returns {http.Server}
 */
export function createVoiceCoachServer(options = {}) {
  const port = sanitizePort(options.port ?? process.env.PORT);
  const host =
    typeof options.host === 'string' && options.host.trim().length > 0
      ? options.host.trim()
      : typeof process.env.HOST === 'string' && process.env.HOST.trim().length > 0
        ? process.env.HOST.trim()
        : DEFAULT_HOST;
  const basePath = sanitizeBasePath(
    options.basePath !== undefined ? options.basePath : process.env.BASE_PATH,
  );
  const gitSha = sanitizeGitSha(
    options.gitSha !== undefined ? options.gitSha : process.env.VOICECOACH_GIT_SHA,
  );
  const apkPath = path.resolve(
    typeof options.apkPath === 'string' && options.apkPath.trim().length > 0
      ? options.apkPath.trim()
      : typeof process.env.APK_PATH === 'string' && process.env.APK_PATH.trim().length > 0
        ? process.env.APK_PATH.trim()
        : DEFAULT_APK_PATH,
  );
  const publicDir = path.resolve(options.publicDir ?? path.join(__dirname, 'public'));
  const coreDir = path.resolve(options.coreDir ?? path.join(__dirname, 'src', 'core'));

  let publicRealDirPromise = null;
  let coreRealDirPromise = null;

  const getPublicRealDir = () => {
    if (!publicRealDirPromise) {
      publicRealDirPromise = fsp.realpath(publicDir).catch(() => publicDir);
    }
    return publicRealDirPromise;
  };
  const getCoreRealDir = () => {
    if (!coreRealDirPromise) {
      coreRealDirPromise = fsp.realpath(coreDir).catch(() => coreDir);
    }
    return coreRealDirPromise;
  };

  const server = http.createServer(async (req, res) => {
    const method = (req.method || 'GET').toUpperCase();
    if (method !== 'GET' && method !== 'HEAD') {
      res.setHeader('Allow', 'GET, HEAD');
      sendJson(res, 405, { ok: false, error: 'Method Not Allowed' }, method);
      return;
    }

    const rawUrl = req.url || '/';
    const queryIndex = rawUrl.indexOf('?');
    const rawPathname = queryIndex >= 0 ? rawUrl.slice(0, queryIndex) : rawUrl;
    const querySuffix = queryIndex >= 0 ? rawUrl.slice(queryIndex) : '';

    if (hasUnsafePathTokens(rawPathname)) {
      sendJson(res, 403, { ok: false, error: 'Forbidden' }, method);
      return;
    }

    let pathname;
    try {
      pathname = decodeURIComponent(rawPathname);
    } catch {
      sendJson(res, 400, { ok: false, error: 'Malformed URL encoding' }, method);
      return;
    }

    if (hasUnsafePathTokens(pathname)) {
      sendJson(res, 403, { ok: false, error: 'Forbidden' }, method);
      return;
    }

    // Redirect `/voicecoach` -> `/voicecoach/` so relative `./` URLs resolve under `/voicecoach/`.
    if (basePath !== '' && pathname === basePath) {
      res.writeHead(302, {
        Location: `${basePath}/${querySuffix}`,
        'Cache-Control': 'no-store',
        'X-Content-Type-Options': 'nosniff',
      });
      res.end();
      return;
    }

    let routePath = pathname;
    if (basePath !== '' && (pathname === `${basePath}/` || pathname.startsWith(`${basePath}/`))) {
      routePath = pathname.slice(basePath.length);
    }

    if (routePath === '/healthz') {
      sendJson(res, 200, { ok: true, basePath, gitSha }, method);
      return;
    }

    if (routePath === '/api/status') {
      const apk = await inspectApk(apkPath);
      sendJson(
        res,
        200,
        {
          ok: true,
          basePath,
          gitSha,
          apkAvailable: apk.apkAvailable,
          apkSizeBytes: apk.apkSizeBytes,
        },
        method,
      );
      return;
    }

    if (routePath === '/apk/app-release.apk') {
      const apk = await inspectApk(apkPath);
      if (!apk.apkAvailable || !apk.stat) {
        sendJson(
          res,
          404,
          {
            ok: false,
            error: 'Release APK not yet built. Run: docker compose run --rm build',
          },
          method,
        );
        return;
      }
      streamFile(res, apkPath, apk.stat, MIME_TYPES['.apk'], method, {
        'Content-Disposition': 'attachment; filename="voicecoach-release.apk"',
        'Cache-Control': 'no-store',
      });
      return;
    }

    if (routePath.startsWith('/src/core/')) {
      const relCore = routePath.slice('/src/core/'.length);
      const ext = path.extname(relCore).toLowerCase();
      if (ext !== '.mjs' && ext !== '.js') {
        sendJson(res, 404, { ok: false, error: 'Not Found' }, method);
        return;
      }
      const coreRealDir = await getCoreRealDir();
      const found = await resolveSafeFile(coreRealDir, relCore);
      if (!found) {
        sendJson(res, 404, { ok: false, error: 'Not Found' }, method);
        return;
      }
      streamFile(res, found.filePath, found.stat, MIME_TYPES[ext], method, {
        'Cache-Control': 'no-cache',
      });
      return;
    }

    const publicRealDir = await getPublicRealDir();
    const relPublic = routePath === '/' ? 'index.html' : routePath.replace(/^\/+/, '');
    const found = await resolveSafeFile(publicRealDir, relPublic);
    if (!found) {
      sendJson(res, 404, { ok: false, error: 'Not Found' }, method);
      return;
    }

    const ext = path.extname(found.filePath).toLowerCase();
    const mimeType = MIME_TYPES[ext] || 'application/octet-stream';
    streamFile(res, found.filePath, found.stat, mimeType, method, {
      'Cache-Control': ext === '.html' ? 'no-cache' : 'public, max-age=300',
    });
  });

  server.voiceCoachConfig = Object.freeze({
    port,
    host,
    basePath,
    gitSha,
    apkPath,
    publicDir,
    coreDir,
  });

  return server;
}

const isMainEntry =
  typeof process.argv[1] === 'string' &&
  import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href;

if (isMainEntry) {
  const server = createVoiceCoachServer();
  const { port, host, basePath, apkPath } = server.voiceCoachConfig;

  server.listen(port, host, () => {
    const addr = server.address();
    const boundPort = typeof addr === 'object' && addr ? addr.port : port;
    console.log(
      `[voicecoach] listening on http://${host}:${boundPort}${basePath || '/'} (apkPath=${apkPath})`,
    );
  });

  const shutdown = (signal) => {
    console.log(`[voicecoach] received ${signal}, shutting down...`);
    server.close(() => process.exit(0));
    server.closeAllConnections?.();
    setTimeout(() => process.exit(0), 2_000).unref();
  };

  process.on('SIGINT', () => shutdown('SIGINT'));
  process.on('SIGTERM', () => shutdown('SIGTERM'));
}
