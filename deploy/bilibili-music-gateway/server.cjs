'use strict';

const http = require('node:http');
const https = require('node:https');
const { URL } = require('node:url');
const bilibiliMusic = require('bilibili-music-api');
const GATEWAY_VERSION = require('./package.json').version;

function envInt(name, fallback, min, max) {
  const raw = process.env[name];
  if (raw === undefined || raw === '') return fallback;
  const value = Number(raw);
  if (!Number.isSafeInteger(value) || value < min || value > max) {
    throw new Error(`${name} must be an integer between ${min} and ${max}`);
  }
  return value;
}

const PORT = envInt('PORT', 8080, 1, 65535);
const HOST = process.env.HOST || '0.0.0.0';
const SEARCH_TIMEOUT_MS = envInt('SEARCH_TIMEOUT_MS', 15000, 1000, 120000);
const RESOLVE_TIMEOUT_MS = envInt('RESOLVE_TIMEOUT_MS', 30000, 1000, 120000);
// 只限制等待 B站 CDN 返回响应头的时间；进入响应体转发后必须关闭此超时。
// 否则播放器按实时速度消费、下游缓冲形成背压时，空闲的 B站上游连接会被误杀。
const UPSTREAM_STREAM_TIMEOUT_MS = envInt('UPSTREAM_STREAM_TIMEOUT_MS', 30000, 1000, 300000);
const SEARCH_CACHE_TTL_MS = envInt('SEARCH_CACHE_TTL_MS', 300000, 0, 3600000);
const MEDIA_CACHE_TTL_MS = envInt('MEDIA_CACHE_TTL_MS', 120000, 0, 1800000);
const API_TOKEN = process.env.BILI_API_TOKEN || '';
const BVID_PATTERN = /^[Bb][Vv][0-9A-Za-z]{10}$/;
const MAX_CACHE_ENTRIES = 200;
const QUALITY_BR = { low: 64, standard: 128, high: 192 };

let PUBLIC_BASE_URL = '';
if (process.env.PUBLIC_BASE_URL) {
  const parsed = new URL(process.env.PUBLIC_BASE_URL);
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    throw new Error('PUBLIC_BASE_URL must use http or https');
  }
  PUBLIC_BASE_URL = parsed.toString().replace(/\/+$/, '');
}

const searchCache = new Map();
const mediaCache = new Map();
const inflight = new Map();
let nextStreamLogId = 0;

function httpError(statusCode, message) {
  const error = new Error(message);
  error.statusCode = statusCode;
  return error;
}

function log(level, message, detail) {
  const suffix = detail ? ` ${detail}` : '';
  console.log(`${new Date().toISOString()} ${level} ${message}${suffix}`);
}

function isBvid(value) {
  return typeof value === 'string' && BVID_PATTERN.test(value);
}

function cacheGet(cache, key) {
  const entry = cache.get(key);
  if (!entry) return null;
  if (entry.expiresAt <= Date.now()) {
    cache.delete(key);
    return null;
  }
  cache.delete(key);
  cache.set(key, entry);
  return entry.value;
}

function cacheSet(cache, key, value, ttlMs) {
  if (ttlMs <= 0) return;
  cache.delete(key);
  cache.set(key, { value, expiresAt: Date.now() + ttlMs });
  while (cache.size > MAX_CACHE_ENTRIES) {
    cache.delete(cache.keys().next().value);
  }
}

function withTimeout(promise, timeoutMs, message) {
  let timer;
  const timeout = new Promise((resolve, reject) => {
    timer = setTimeout(() => {
      const error = new Error(message);
      error.statusCode = 504;
      reject(error);
    }, timeoutMs);
  });
  return Promise.race([promise, timeout]).finally(() => clearTimeout(timer));
}

async function coalesce(key, action) {
  const existing = inflight.get(key);
  if (existing) return existing;
  const pending = Promise.resolve().then(action);
  inflight.set(key, pending);
  try {
    return await pending;
  } finally {
    if (inflight.get(key) === pending) inflight.delete(key);
  }
}

function normalizeArtwork(value) {
  if (typeof value !== 'string' || !value.trim()) return '';
  const trimmed = value.trim();
  if (trimmed.startsWith('//')) return `https:${trimmed}`;
  if (trimmed.startsWith('http://')) return `https://${trimmed.slice('http://'.length)}`;
  return trimmed;
}

function normalizeSearchItem(item) {
  if (!item || !isBvid(item.bvid)) return null;
  const id = item.bvid;
  const title = typeof item.title === 'string' ? item.title.trim() : '';
  const artist = typeof item.artist === 'string' ? item.artist.trim() : '';
  const duration = Number(item.duration);
  return {
    id,
    title: title || id,
    artist,
    durationSeconds: Number.isFinite(duration) && duration > 0 ? Math.round(duration) : 0,
    coverUrl: normalizeArtwork(item.artwork),
  };
}

async function searchBilibili(keyword, page) {
  const normalized = String(keyword || '').replace(/\s+/g, ' ').trim();
  if (!normalized) throw httpError(400, 'Missing keyword');
  if (normalized.length > 200) throw httpError(400, 'Keyword is too long');
  const safePage = Number.isSafeInteger(page) && page > 0 ? Math.min(page, 100) : 1;
  const cacheKey = `${safePage}:${normalized}`;
  const cached = cacheGet(searchCache, cacheKey);
  if (cached) return cached;

  const result = await coalesce(`search:${cacheKey}`, async () => {
    const raw = await withTimeout(
      bilibiliMusic.search(normalized, safePage, 'music'),
      SEARCH_TIMEOUT_MS,
      'Bilibili search timed out',
    );
    if (!raw || !Array.isArray(raw.data)) {
      throw httpError(502, 'Bilibili returned an unexpected search response');
    }
    const items = raw.data.map(normalizeSearchItem).filter(Boolean);
    cacheSet(searchCache, cacheKey, items, SEARCH_CACHE_TTL_MS);
    log('INFO', `search keyword=${JSON.stringify(normalized)} page=${safePage} results=${items.length}`);
    return items;
  });
  return result;
}

function qualityFromBr(raw) {
  if (raw === null || raw === undefined || raw === '') return 'standard';
  const text = String(raw).trim().toLowerCase();
  if (text === 'low' || text === 'standard' || text === 'high') return text;
  if (text === 'super') return 'high';
  const numeric = Number(text);
  if (!Number.isFinite(numeric)) return 'standard';
  if (numeric <= 96) return 'low';
  if (numeric <= 160) return 'standard';
  return 'high';
}

function qualityFromName(raw) {
  const value = String(raw || 'standard').trim().toLowerCase();
  if (value === 'low' || value === 'standard' || value === 'high') return value;
  if (value === 'super') return 'high';
  throw httpError(400, 'quality must be low, standard, or high');
}

// B站部分视频只有 low/standard 音轨，没有 high。请求高档失败时逐级降档，
// 并把实际命中的档位随媒体信息返回，避免生成一个指向不存在音轨的 streamUrl。
const QUALITY_FALLBACKS = {
  high: ['high', 'standard', 'low'],
  standard: ['standard', 'low'],
  low: ['low'],
};

async function resolveMedia(bvid, requestedQuality, refresh) {
  const cacheKey = `${bvid}:${requestedQuality}`;
  if (!refresh) {
    const cached = cacheGet(mediaCache, cacheKey);
    if (cached) return cached;
  }
  const media = await coalesce(`media:${cacheKey}`, async () => {
    const candidates = QUALITY_FALLBACKS[requestedQuality] || [requestedQuality];
    let lastError;
    for (const quality of candidates) {
      try {
        const source = await withTimeout(
          bilibiliMusic.getMediaSource({ bvid }, quality),
          RESOLVE_TIMEOUT_MS,
          'Bilibili audio URL resolution timed out',
        );
        if (!source || typeof source.url !== 'string' || !source.url) {
          throw httpError(502, 'Bilibili did not return an audio URL for this quality');
        }
        const parsed = new URL(source.url);
        if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
          throw httpError(502, 'Bilibili returned an unsupported audio URL');
        }
        const headers = {};
        for (const [key, value] of Object.entries(source.headers || {})) {
          if (typeof value === 'string' || typeof value === 'number') {
            headers[key.toLowerCase()] = String(value);
          }
        }
        const media = { url: parsed.toString(), headers, quality };
        cacheSet(mediaCache, cacheKey, media, MEDIA_CACHE_TTL_MS);
        if (quality !== requestedQuality) {
          log('INFO', `bvid=${bvid} has no ${requestedQuality} audio; fell back to ${quality}`);
        }
        log('INFO', `resolved bvid=${bvid} requested=${requestedQuality} quality=${quality} cdn=${parsed.hostname}`);
        return media;
      } catch (error) {
        lastError = error;
        log('WARN', `audio resolution failed for bvid=${bvid} quality=${quality}:`, error && error.message ? error.message : String(error));
      }
    }
    throw lastError || httpError(502, 'Bilibili did not return an audio URL');
  });
  return media;
}

function isAuthorized(req, urlObj) {
  if (!API_TOKEN) return true;
  if (req.headers.authorization === `Bearer ${API_TOKEN}`) return true;
  if (req.headers['x-api-key'] === API_TOKEN) return true;
  return urlObj.searchParams.get('key') === API_TOKEN;
}

function publicBaseUrl(req) {
  if (PUBLIC_BASE_URL) return PUBLIC_BASE_URL;
  const forwardedProto = String(req.headers['x-forwarded-proto'] || '').split(',')[0].trim();
  const forwardedHost = String(req.headers['x-forwarded-host'] || '').split(',')[0].trim();
  const protocol = forwardedProto === 'https' ? 'https' : 'http';
  const host = forwardedHost || req.headers.host || `127.0.0.1:${PORT}`;
  return `${protocol}://${host}`;
}

function buildStreamUrl(req, bvid, quality) {
  const url = new URL(`${publicBaseUrl(req)}/stream/${bvid}.m4s`);
  url.searchParams.set('quality', quality);
  if (API_TOKEN) url.searchParams.set('key', API_TOKEN);
  return url.toString();
}

function sendJson(res, statusCode, payload) {
  const body = JSON.stringify(payload);
  res.writeHead(statusCode, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
  });
  res.end(body);
}

function sendError(res, error, logContext) {
  const statusCode = Number.isInteger(error && error.statusCode) ? error.statusCode : 500;
  if (statusCode >= 500) {
    log('ERROR', logContext, error && error.message ? error.message : String(error));
  } else {
    log('WARN', logContext, error && error.message ? error.message : String(error));
  }
  if (res.headersSent) {
    res.destroy();
    return;
  }
  sendJson(res, statusCode, { error: statusCode === 504 ? 'upstream timeout' : (error.message || 'Internal error') });
}

function toGdSearchItem(item) {
  return {
    id: item.id,
    name: item.title,
    artist: item.artist ? [item.artist] : [],
    album: '',
    pic_id: item.coverUrl,
    url_id: item.id,
    lyric_id: item.id,
    source: 'bilibili',
    from: 'local-bilibili',
    duration: item.durationSeconds,
  };
}

function upstreamHeaders(media) {
  const headers = { ...media.headers };
  delete headers.host;
  delete headers.connection;
  headers['accept-encoding'] = 'identity';
  return headers;
}

function requestUpstream(url, headers, redirectsLeft = 3) {
  return new Promise((resolve, reject) => {
    const transport = url.protocol === 'https:' ? https : http;
    const upstreamReq = transport.request(url, { method: 'GET', headers }, (upstreamRes) => {
      // 已拿到响应头：后续音频传输可能持续数分钟，且会因播放器背压而暂停读取，
      // 不能继续用收到响应头之前的 30 秒空闲超时。
      upstreamReq.setTimeout(0);
      if (upstreamReq.socket) upstreamReq.socket.setTimeout(0);
      const location = upstreamRes.headers.location;
      if (location && [301, 302, 303, 307, 308].includes(upstreamRes.statusCode)) {
        upstreamRes.resume();
        if (redirectsLeft <= 0) {
          reject(httpError(502, 'Too many audio CDN redirects'));
          return;
        }
        let next;
        try {
          next = new URL(location, url);
          if (next.protocol !== 'http:' && next.protocol !== 'https:') {
            throw new Error('Unsupported redirect protocol');
          }
        } catch (error) {
          reject(httpError(502, 'Invalid audio CDN redirect'));
          return;
        }
        resolve(requestUpstream(next, headers, redirectsLeft - 1));
        return;
      }
      resolve({ upstreamReq, upstreamRes });
    });
    upstreamReq.setTimeout(UPSTREAM_STREAM_TIMEOUT_MS, () => {
      upstreamReq.destroy(httpError(504, 'Audio CDN timed out'));
    });
    upstreamReq.on('error', reject);
    upstreamReq.end();
  });
}

function newStreamLogId() {
  nextStreamLogId = nextStreamLogId >= Number.MAX_SAFE_INTEGER ? 1 : nextStreamLogId + 1;
  return `s${nextStreamLogId}`;
}

function errorSummary(error) {
  const code = error && error.code ? ` code=${error.code}` : '';
  const message = error && error.message ? error.message : String(error);
  return `${code} message=${JSON.stringify(String(message).replace(/\s+/g, ' '))}`.trim();
}

async function proxyAudio(req, res, bvid, quality) {
  const streamId = newStreamLogId();
  const requestStartedAt = Date.now();
  const range = req.headers.range ? String(req.headers.range) : 'full';
  const elapsedMs = () => Date.now() - requestStartedAt;
  log('INFO', `stream open id=${streamId} bvid=${bvid} quality=${quality} range=${JSON.stringify(range)}`);
  for (let attempt = 0; attempt < 2; attempt += 1) {
    let media;
    try {
      media = await resolveMedia(bvid, quality, attempt > 0);
    } catch (error) {
      log('WARN', `stream resolve-failed id=${streamId} bvid=${bvid} attempt=${attempt + 1} elapsedMs=${elapsedMs()}`, errorSummary(error));
      throw error;
    }
    const headers = upstreamHeaders(media);
    if (req.headers.range) headers.range = req.headers.range;

    let upstreamReq;
    let upstreamRes;
    try {
      ({ upstreamReq, upstreamRes } = await requestUpstream(new URL(media.url), headers));
    } catch (error) {
      log('WARN', `stream upstream-open-failed id=${streamId} bvid=${bvid} attempt=${attempt + 1} elapsedMs=${elapsedMs()}`, errorSummary(error));
      throw error;
    }
    const statusCode = upstreamRes.statusCode || 502;
    if (attempt === 0 && ([403, 404, 410, 429].includes(statusCode) || statusCode >= 500)) {
      upstreamRes.resume();
      mediaCache.delete(`${bvid}:${quality}`);
      log('WARN', `stream retry id=${streamId} bvid=${bvid} attempt=${attempt + 1} status=${statusCode} elapsedMs=${elapsedMs()}`);
      continue;
    }

    const responseHeaders = { 'Cache-Control': 'no-store', 'Accept-Ranges': 'bytes' };
    for (const name of ['content-type', 'content-length', 'content-range', 'etag', 'last-modified']) {
      if (upstreamRes.headers[name] !== undefined) responseHeaders[name] = upstreamRes.headers[name];
    }
    res.writeHead(statusCode, responseHeaders);
    if (req.method === 'HEAD') {
      upstreamRes.resume();
      res.end();
      log('INFO', `stream head id=${streamId} bvid=${bvid} status=${statusCode} elapsedMs=${elapsedMs()}`);
      return;
    }

    const state = {
      upstreamBytes: 0,
      upstreamFailed: false,
      downstreamClosedEarly: false,
    };
    const upstreamHost = new URL(media.url).hostname;
    log('INFO', `stream start id=${streamId} bvid=${bvid} attempt=${attempt + 1} status=${statusCode} upstream=${upstreamHost} contentLength=${responseHeaders['content-length'] || 'unknown'} contentRange=${JSON.stringify(responseHeaders['content-range'] || '')} elapsedMs=${elapsedMs()}`);
    upstreamRes.on('data', (chunk) => {
      state.upstreamBytes += chunk.length;
    });
    upstreamRes.once('end', () => {
      log('INFO', `stream upstream-end id=${streamId} bvid=${bvid} upstreamBytes=${state.upstreamBytes} complete=${upstreamRes.complete} elapsedMs=${elapsedMs()}`);
    });
    upstreamRes.once('aborted', () => {
      if (state.downstreamClosedEarly) return;
      state.upstreamFailed = true;
      log('WARN', `stream upstream-aborted id=${streamId} bvid=${bvid} upstreamBytes=${state.upstreamBytes} complete=${upstreamRes.complete} elapsedMs=${elapsedMs()}`);
    });
    upstreamRes.once('error', (error) => {
      if (state.downstreamClosedEarly) {
        res.destroy();
        return;
      }
      state.upstreamFailed = true;
      log('WARN', `stream upstream-error id=${streamId} bvid=${bvid} upstreamBytes=${state.upstreamBytes} elapsedMs=${elapsedMs()}`, errorSummary(error));
      res.destroy();
    });
    upstreamReq.once('error', (error) => {
      if (state.downstreamClosedEarly) return;
      state.upstreamFailed = true;
      log('WARN', `stream upstream-request-error id=${streamId} bvid=${bvid} upstreamBytes=${state.upstreamBytes} elapsedMs=${elapsedMs()}`, errorSummary(error));
    });
    res.once('finish', () => {
      log('INFO', `stream completed id=${streamId} bvid=${bvid} upstreamBytes=${state.upstreamBytes} upstreamComplete=${upstreamRes.complete} elapsedMs=${elapsedMs()}`);
    });
    res.once('close', () => {
      if (!res.writableFinished) {
        state.downstreamClosedEarly = true;
        log('INFO', `stream closed-early id=${streamId} bvid=${bvid} upstreamBytes=${state.upstreamBytes} upstreamComplete=${upstreamRes.complete} upstreamFailed=${state.upstreamFailed} elapsedMs=${elapsedMs()}`);
      }
      if (!res.writableEnded) upstreamReq.destroy();
    });
    upstreamRes.pipe(res);
    return;
  }
}

function requireAuth(req, res, urlObj) {
  if (isAuthorized(req, urlObj)) return true;
  sendJson(res, 401, { error: 'Unauthorized' });
  return false;
}

async function handleRequest(req, res) {
  const urlObj = new URL(req.url || '/', 'http://localhost');
  const pathname = urlObj.pathname;
  if (pathname === '/') {
    sendJson(res, 200, {
      service: 'local-bilibili-music-gateway',
      upstream: 'bilibili',
      endpoints: ['/health', '/api/search', '/api/resolve', '/stream/<BVID>.m4s', '/api.php'],
    });
    return;
  }
  if (pathname === '/health' || pathname === '/api/health') {
    sendJson(res, 200, { status: 'ok', service: 'local-bilibili-music-gateway' });
    return;
  }
  if (req.method !== 'GET' && req.method !== 'HEAD') {
    res.setHeader('Allow', 'GET, HEAD');
    sendJson(res, 405, { error: 'Method not allowed' });
    return;
  }
  if (!requireAuth(req, res, urlObj)) return;

  if (pathname === '/api.php') {
    const type = urlObj.searchParams.get('types') || '';
    const source = urlObj.searchParams.get('source') || 'bilibili';
    if (source !== 'bilibili') {
      sendJson(res, 400, { error: 'Only source=bilibili is supported' });
      return;
    }
    if (type === 'search') {
      const keyword = urlObj.searchParams.get('name') || '';
      const page = Number.parseInt(urlObj.searchParams.get('pages') || '1', 10);
      const count = Math.min(20, Math.max(1, Number.parseInt(urlObj.searchParams.get('count') || '20', 10) || 20));
      try {
        const items = await searchBilibili(keyword, page);
        sendJson(res, 200, items.slice(0, count).map(toGdSearchItem));
      } catch (error) {
        sendError(res, error, 'GD-compatible search failed:');
      }
      return;
    }
    if (type === 'url') {
      const id = urlObj.searchParams.get('id') || '';
      if (!isBvid(id)) {
        sendJson(res, 200, { url: '', br: -1, size: 0, from: 'local-bilibili' });
        return;
      }
      const quality = qualityFromBr(urlObj.searchParams.get('br'));
      try {
        const media = await resolveMedia(id, quality, false);
        const actualQuality = media.quality || quality;
        sendJson(res, 200, {
          url: buildStreamUrl(req, id, actualQuality),
          br: QUALITY_BR[actualQuality],
          size: 0,
          from: 'local-bilibili',
        });
      } catch (error) {
        log('WARN', `audio resolution failed for ${id}:`, error && error.message ? error.message : String(error));
        sendJson(res, 200, { url: '', br: -1, size: 0, from: 'local-bilibili' });
      }
      return;
    }
    sendJson(res, 400, { error: 'types must be search or url' });
    return;
  }

  if (pathname === '/api/search') {
    const keyword = urlObj.searchParams.get('keyword') || urlObj.searchParams.get('name') || '';
    const page = Number.parseInt(urlObj.searchParams.get('page') || '1', 10);
    const count = Math.min(20, Math.max(1, Number.parseInt(urlObj.searchParams.get('count') || '8', 10) || 8));
    try {
      const items = await searchBilibili(keyword, page);
      sendJson(res, 200, { keyword: keyword.trim(), page: Number.isSafeInteger(page) && page > 0 ? page : 1, count: Math.min(count, items.length), totalReturned: items.length, list: items.slice(0, count) });
    } catch (error) {
      sendError(res, error, 'Search API failed:');
    }
    return;
  }

  if (pathname === '/api/resolve') {
    const bvid = urlObj.searchParams.get('bvid') || '';
    if (!isBvid(bvid)) {
      sendError(res, httpError(400, 'bvid must be a valid BV ID'), 'Resolve API rejected input:');
      return;
    }
    try {
      const requestedQuality = qualityFromName(urlObj.searchParams.get('quality') || 'standard');
      const media = await resolveMedia(bvid, requestedQuality, false);
      const actualQuality = media.quality || requestedQuality;
      sendJson(res, 200, {
        bvid,
        quality: actualQuality,
        requestedQuality,
        streamUrl: buildStreamUrl(req, bvid, actualQuality),
        upstreamHost: new URL(media.url).hostname,
      });
    } catch (error) {
      sendError(res, error, 'Resolve API failed:');
    }
    return;
  }

  const streamMatch = /^\/stream\/([^/]+)\.m4s$/.exec(pathname);
  if (streamMatch) {
    let bvid;
    try {
      bvid = decodeURIComponent(streamMatch[1]);
    } catch {
      sendError(res, httpError(400, 'Invalid BV ID encoding'), 'Stream API rejected input:');
      return;
    }
    if (!isBvid(bvid)) {
      sendError(res, httpError(400, 'bvid must be a valid BV ID'), 'Stream API rejected input:');
      return;
    }
    try {
      const quality = qualityFromName(urlObj.searchParams.get('quality') || 'standard');
      await proxyAudio(req, res, bvid, quality);
    } catch (error) {
      sendError(res, error, `Audio proxy failed for ${bvid}:`);
    }
    return;
  }

  sendJson(res, 404, { error: 'Not found' });
}

const server = http.createServer((req, res) => {
  handleRequest(req, res).catch((error) => {
    sendError(res, error, 'Unhandled request error:');
  });
});

server.listen(PORT, HOST, () => {
  log('INFO', `local Bilibili music gateway version=${GATEWAY_VERSION} pid=${process.pid} node=${process.version} listening on http://${HOST}:${PORT}`);
  log('INFO', `public base: ${PUBLIC_BASE_URL || 'derived from request Host header'}`);
  log('INFO', `token auth: ${API_TOKEN ? 'enabled' : 'disabled (LAN use only)'}`);
});

function shutdown(signal) {
  log('INFO', `received ${signal}, shutting down`);
  server.close(() => process.exit(0));
  setTimeout(() => process.exit(1), 5000).unref();
}
process.on('SIGTERM', () => shutdown('SIGTERM'));
process.on('SIGINT', () => shutdown('SIGINT'));
