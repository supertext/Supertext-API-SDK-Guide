#!/usr/bin/env node
/**
 * Stand-in for the Supertext API v2 (api-platform.supertext.com/v1), for tests,
 * CI and screenshots. Node 22+, no dependencies. It covers what the SDKs' v2
 * translateTexts, translateHtml, the key check and the conformance scenarios
 * use: GET account, GET features, POST translate/ai/text (+ /quote), the AI
 * file endpoints (+ /quote) and POST detect-languages/text. Human review
 * (`fused`) and webhooks are not simulated.
 *
 * It behaves like the live API where integrations can go wrong:
 *   - Authorization must be exactly `Bearer <key>`: otherwise 401. The key
 *     `invalid` is rejected with 401; the key `no-credit` gets 402
 *     (reason `insufficient_credit`) on every billable endpoint.
 *   - Errors are problem+json with `code`, `detail` and `error_id`.
 *   - target_lang and source_lang must be codes of spec/languages.json: else 422
 *     validation_error. More than 10,000 characters per text request, or more than
 *     100 glossary terms: 422.
 *   - The first status poll of a file answers `translating`, the next the result;
 *     the download answers 202 until then.
 *
 * "Translations": each text, and each `<div data-st-id>` of an HTML file, comes
 * back with `[<target_lang>] ` in front of its text (after any leading tags).
 *
 * Test hooks:
 *   - rateLimit (STAND_IN_RATE_LIMIT=1): the first billable request gets 429 (Retry-After: 1).
 *   - A file containing `STAND-IN:error` / `STAND-IN:deleted` gets that status.
 *   - GET /__stand-in/stats: counters and the last request's fields.
 *   - POST /__stand-in/reset.
 *
 * CLI: `node stand-in/stand-in-v2.mjs` listens on PORT (default 8766) and prints
 * the base URL, e.g. http://127.0.0.1:8766/v1/.
 */
import http from 'node:http';
import { randomBytes } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const MAX_TEXT_CHARACTERS = 10_000;
const MAX_FILE_BYTES = 30 * 1024 * 1024;
const LANGUAGES = JSON.parse(readFileSync(fileURLToPath(new URL('../spec/languages.json', import.meta.url)), 'utf8'));
const SOURCES = new Set(LANGUAGES.sources.map((l) => l.code));
const TARGETS = new Map(LANGUAGES.targets.map((l) => [l.code, l]));
const FEATURES = LANGUAGES.sources.flatMap((s) =>
  LANGUAGES.targets
    .filter((t) => t.code.split('-')[0] !== s.code)
    .map((t) => ({ source_lang: s.code, target_lang: t.code, features: t.politeness ? ['supports_politeness', 'supports_glossary'] : ['supports_glossary'] })),
);
const PRICE_PER_CHARACTER = 0.00002;

const translate = (text, target) => text.replace(/^((?:\s*<[^>]+>)*)/, `$1[${target}] `);

/**
 * @param {{ rateLimit?: boolean, log?: (line: string) => void }} [options]
 * @returns {http.Server}
 */
export function createStandInV2(options = {}) {
  const log = options.log ?? (() => {});
  let files;
  let stats;
  const reset = () => {
    files = new Map();
    stats = { textRequests: 0, quotes: 0, submitted: 0, deleted: 0, polls: 0, downloads: 0, detections: 0, rateLimited: 0, rejected: 0, lastText: null, lastUpload: null, lastAuthorization: null };
  };
  reset();

  return http.createServer(async (req, res) => {
    const url = new URL(req.url ?? '/', 'http://stand-in');
    const path = url.pathname.replace(/^\/v1(?=\/)/, '');
    const requestId = randomBytes(6).toString('hex');
    const send = (status, body, headers = {}) => {
      res.writeHead(status, { 'Content-Type': 'application/json', 'X-Request-ID': requestId, ...headers });
      res.end(JSON.stringify(body));
    };
    const problem = (status, code, detail, extra = {}, headers = {}) => {
      stats.rejected++;
      log(`${req.method} ${path} -> ${status} ${code}: ${detail}`);
      res.writeHead(status, { 'Content-Type': 'application/problem+json', 'X-Request-ID': requestId, ...headers });
      res.end(JSON.stringify({ type: `urn:supertext:error:${code}`, title: http.STATUS_CODES[status], status, detail, code, error_id: randomBytes(4).toString('hex'), ...extra }));
    };
    const body = async () => {
      const chunks = [];
      for await (const chunk of req) chunks.push(chunk);
      return Buffer.concat(chunks);
    };

    if (path === '/__stand-in/stats') return send(200, stats);
    if (path === '/__stand-in/reset' && req.method === 'POST') {
      reset();
      return send(200, {});
    }

    const auth = req.headers.authorization ?? '';
    stats.lastAuthorization = auth;
    const key = auth.startsWith('Bearer ') ? auth.slice('Bearer '.length) : '';
    if (!/^\S+$/.test(key) || key === 'invalid') {
      return problem(401, 'unauthorized', 'Missing or invalid API key.', {}, { 'WWW-Authenticate': 'Bearer' });
    }
    // Billable endpoints: rate limit and credit checks.
    const billable = req.method === 'POST' && /^\/(translate\/ai\/(text|file)|detect-languages\/text)$/.test(path);
    if (billable && options.rateLimit && stats.rateLimited === 0) {
      stats.rateLimited++;
      await body();
      return problem(429, 'rate_limited', 'Too many requests.', {}, { 'Retry-After': '1' });
    }
    if (billable && key === 'no-credit') {
      await body();
      return problem(402, 'payment_required', 'The credit balance does not cover this request.', { reason: 'insufficient_credit' });
    }

    const checkLanguages = (target, source) => {
      if (!TARGETS.has(target)) return 'body.target_lang: unsupported target language';
      if (source !== null && !SOURCES.has(source)) return 'body.source_lang: unsupported source language';
      return null;
    };

    if (req.method === 'GET' && path === '/account') {
      return send(200, { workspace_id: 'ws_standin', workspace_name: 'Stand-in workspace', api_key_name: 'Conformance', api_key_prefix: key.slice(0, 12), api_key_expires_at: '2027-12-31T00:00:00Z' });
    }
    if (req.method === 'GET' && path === '/features') {
      const s = url.searchParams.get('source_lang');
      const t = url.searchParams.get('target_lang');
      return send(200, { supported_features: FEATURES.filter((p) => (!s || p.source_lang === s) && (!t || p.target_lang === t)) });
    }

    if (req.method === 'POST' && (path === '/translate/ai/text' || path === '/translate/ai/text/quote')) {
      let input;
      try {
        input = JSON.parse((await body()).toString('utf8'));
      } catch {
        return problem(422, 'validation_error', 'body: invalid JSON');
      }
      const texts = input?.text;
      if (!Array.isArray(texts) || texts.some((t) => typeof t !== 'string')) return problem(422, 'validation_error', 'body.text: a list of strings is required');
      const target = typeof input.target_lang === 'string' ? input.target_lang : '';
      const source = typeof input.source_lang === 'string' ? input.source_lang : null;
      const language = checkLanguages(target, source);
      if (language) return problem(422, 'validation_error', language);
      const politeness = input.politeness ?? 'default';
      if (!['default', 'more', 'less'].includes(politeness)) return problem(422, 'validation_error', 'body.politeness: invalid');
      const tagHandling = input.tag_handling ?? 'none';
      if (!['none', 'xml', 'html'].includes(tagHandling)) return problem(422, 'validation_error', 'body.tag_handling: invalid');
      const characters = texts.reduce((n, t) => n + [...t].length, 0);
      if (characters > MAX_TEXT_CHARACTERS) return problem(422, 'validation_error', `body.text: at most ${MAX_TEXT_CHARACTERS} characters per request`);
      const glossary = input.glossary ?? null;
      if (glossary !== null && Object.keys(glossary).length > 100) return problem(422, 'validation_error', 'body.glossary: at most 100 terms');
      if (path.endsWith('/quote')) {
        stats.quotes++;
        return send(200, { character_count: characters, prices: { chf: characters * PRICE_PER_CHARACTER } });
      }
      stats.textRequests++;
      stats.lastText = { source_lang: source, target_lang: target, politeness, tag_handling: tagHandling, count: texts.length, characters, glossary };
      log(`POST text target_lang=${target} source_lang=${source ?? '-'} tag_handling=${tagHandling} texts=${texts.length}`);
      return send(200, {
        request_id: requestId,
        detected_source_lang: source ?? 'en',
        translated_text: texts.map((t) => (t.trim() === '' ? t : translate(t, target))),
        enforced_terms: glossary,
      });
    }

    if (req.method === 'POST' && path === '/detect-languages/text') {
      await body();
      stats.detections++;
      return send(200, { detected_languages: [{ lang_code: 'en', confidence: 0.99, supports_translation: true }] });
    }

    if (req.method === 'POST' && (path === '/translate/ai/file' || path === '/translate/ai/file/quote')) {
      const raw = await body();
      if (raw.length > MAX_FILE_BYTES) return problem(413, 'payload_too_large', 'The file is larger than 30 MiB.');
      let form;
      try {
        form = await new Request('http://stand-in', { method: 'POST', headers: req.headers, body: raw }).formData();
      } catch (error) {
        return problem(422, 'validation_error', `body: invalid multipart (${error.message})`);
      }
      const file = form.get('file');
      if (!file || typeof file === 'string') return problem(422, 'validation_error', 'body.file: required');
      const target = String(form.get('target_lang') ?? '');
      const source = form.has('source_lang') ? String(form.get('source_lang')) : null;
      const language = checkLanguages(target, source);
      if (language) return problem(422, 'validation_error', language);
      const politeness = form.has('politeness') ? String(form.get('politeness')) : null;
      const content = await file.text();
      if (path.endsWith('/quote')) {
        stats.quotes++;
        return send(200, { character_count: [...content].length, prices: { chf: [...content].length * PRICE_PER_CHARACTER } });
      }
      const id = randomBytes(16).toString('hex');
      const status = content.includes('STAND-IN:error') ? 'error' : content.includes('STAND-IN:deleted') ? 'deleted' : 'done';
      files.set(id, { content, name: file.name, target, source, status, polls: 0 });
      stats.submitted++;
      stats.lastUpload = { target_lang: target, source_lang: source, politeness, glossary: form.has('glossary') ? String(form.get('glossary')) : null, file_name: file.name, content_type: file.type };
      log(`POST file target_lang=${target} source_lang=${source ?? '-'} -> ${id}`);
      return send(202, { request_id: requestId, file_id: id });
    }

    const match = path.match(/^\/translate\/ai\/file\/([a-f0-9]+)(\/status|\/translation)?$/);
    if (!match || !files.has(match[1])) return problem(404, 'not_found', 'No such file.');
    const entry = files.get(match[1]);
    const ready = entry.polls >= 2;

    if (req.method === 'DELETE' && !match[2]) {
      files.delete(match[1]);
      stats.deleted++;
      return send(200, { file_id: match[1], status: 'deleted' });
    }
    if (req.method === 'GET' && match[2] === '/status') {
      stats.polls++;
      entry.polls++;
      const status = entry.polls === 1 ? 'translating' : entry.status;
      return send(200, {
        file_id: match[1],
        status,
        error: status === 'error' ? 'The document could not be translated.' : null,
        estimated_duration_left_in_seconds: status === 'translating' ? 2 : 0,
        detected_source_lang: entry.source ?? 'en',
      });
    }
    if (req.method === 'GET' && match[2] === '/translation') {
      if (!ready || entry.status !== 'done') return send(202, { status: 'in_progress' });
      stats.downloads++;
      const out = entry.content.replace(/(<div data-st-id="[^"]+">)([\s\S]*?)(<\/div>\n)/g, (all, open, inner, close) =>
        inner.trim() === '' ? all : open + translate(inner, entry.target) + close,
      );
      const dot = entry.name.lastIndexOf('.');
      const name = dot > 0 ? `${entry.name.slice(0, dot)}.${entry.target}${entry.name.slice(dot)}` : `${entry.name}.${entry.target}`;
      res.writeHead(200, { 'Content-Type': 'application/octet-stream', 'Content-Disposition': `attachment; filename="${name}"`, 'X-Request-ID': requestId });
      return res.end(out);
    }
    return problem(405, 'method_not_allowed', 'Method not allowed.');
  });
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const port = Number(process.env.PORT || 8766);
  const server = createStandInV2({ rateLimit: process.env.STAND_IN_RATE_LIMIT === '1', log: (line) => console.log(line) });
  server.listen(port, '127.0.0.1', () => console.log(`Supertext v2 stand-in on http://127.0.0.1:${port}/v1/`));
}
