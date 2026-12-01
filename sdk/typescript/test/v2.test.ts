// API v2: the shared vectors in spec/v2/ and the client against a fake fetch.
import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'
import {
  SupertextClient,
  SupertextError,
  apiKeyFingerprint,
  authHeader,
  errorForStatus,
  errorForStatusValue,
  filenameFrom,
  planRequests,
  verifyWebhook,
  WEBHOOK_TEST_EVENT_TYPE,
  WebhookEventTypes,
  type FetchLike,
} from '../src/v2/index.js'
import { v2 } from '../src/index.js'

const spec = (name: string): any => JSON.parse(readFileSync(new URL(`../../../spec/v2/${name}`, import.meta.url), 'utf8'))

const codeOf = async (fn: () => unknown): Promise<string> => {
  try {
    await fn()
  } catch (e) {
    expect(e).toBeInstanceOf(SupertextError)
    return (e as SupertextError).code
  }
  throw new Error('expected a SupertextError')
}

describe('spec/v2/auth-header.json', () => {
  for (const c of spec('auth-header.json').cases) {
    it(JSON.stringify(c.apiKey), async () => {
      if (c.error) expect(await codeOf(() => authHeader(c.apiKey))).toBe(c.error)
      else expect(authHeader(c.apiKey)).toBe(c.header)
    })
  }
})

describe('spec/v2/errors.json', () => {
  const s = spec('errors.json')
  for (const c of s.http) {
    it(`HTTP ${c.status} ${c.body.slice(0, 40)}`, () => {
      const e = errorForStatus(c.status, c.body)
      expect(e.code).toBe(c.code)
      expect(e.status).toBe(c.status)
      expect(e.apiErrorCode ?? null).toBe(c.apiErrorCode)
      expect(e.errorId ?? null).toBe(c.errorId)
      expect(e.reason ?? null).toBe(c.reason)
      expect(e.detail ?? null).toBe(c.detail)
    })
  }
  for (const c of s.fileStatus) {
    it(`${c.kind} status ${c.status}`, () => {
      const e = errorForStatusValue(c.kind, c.status, c.error)
      expect(e?.code ?? null).toBe(c.code)
      expect(e?.detail ?? null).toBe(c.detail)
    })
  }
})

describe('spec/v2/batching.json', () => {
  const s = spec('batching.json')
  it('default', () => expect(s.defaultMaxCharacters).toBe(10_000))
  for (const c of s.cases) {
    it(c.name, () => {
      const plan = planRequests(c.segments, c.maxCharacters).map((r) => ({ kind: r.kind, keys: r.segments.map((x) => x.key) }))
      expect(plan).toEqual(c.batches)
    })
  }
})

describe('spec/v2/webhooks.json', () => {
  const s = spec('webhooks.json')
  for (const c of s.cases) {
    it(c.name, async () => {
      if (c.error) expect(await codeOf(() => verifyWebhook(c.secret, c.headers, c.body, c.now))).toBe(c.error)
      else expect(await verifyWebhook(c.secret, c.headers, c.body, c.now)).toEqual(c.event)
    })
  }
  it('event type constants', () => {
    expect({ ...WebhookEventTypes }).toEqual(s.eventTypes)
    expect(WEBHOOK_TEST_EVENT_TYPE).toBe(s.testEventType.WEBHOOK_TEST)
  })
  it('takes a Headers object', async () => {
    const c = s.cases[0]
    expect(await verifyWebhook(c.secret, new Headers(c.headers), c.body, c.now)).toEqual(c.event)
  })
})

describe('spec/v2/api-key-check.json', () => {
  const s = spec('api-key-check.json')
  for (const c of s.fingerprint) it(`fingerprint ${JSON.stringify(c.apiKey)}`, () => expect(apiKeyFingerprint(c.apiKey)).toBe(c.fingerprint))
  for (const c of s.apiKeyCheck) {
    it(`check ${JSON.stringify(c.answer).slice(0, 60)}`, async () => {
      const calls: string[] = []
      const fetch: FetchLike = async (url) => {
        calls.push(url)
        if (c.answer.transportError) throw new TypeError('fetch failed')
        return new Response(c.answer.body, { status: c.answer.status })
      }
      const check = await new SupertextClient('st_live_abc123', { fetch, now: () => Date.UTC(2026, 10, 1) }).checkApiKey()
      expect(check).toEqual({ status: c.status, httpStatus: c.httpStatus, errorCode: c.errorCode, checkedAt: '2026-11-01T00:00:00Z', fingerprint: apiKeyFingerprint('st_live_abc123') })
      expect(calls).toEqual(['https://api-platform.supertext.com/v1/account'])
    })
  }
  it('a blank key is missing, nothing sent', async () => {
    const check = await new SupertextClient('Bearer ', { fetch: async () => expect.unreachable() }).checkApiKey()
    expect(check.status).toBe('missing')
  })
})

interface Call {
  method: string
  url: string
  headers: Record<string, string>
  body: string
}

function fake(answers: (Response | ((call: Call) => Response))[]) {
  const calls: Call[] = []
  const fetch: FetchLike = async (url, init) => {
    const body = init.body ? new TextDecoder().decode(init.body as ArrayBuffer) : ''
    const call = { method: init.method ?? 'GET', url, headers: init.headers as Record<string, string>, body }
    calls.push(call)
    const next = answers.shift()
    if (!next) throw new Error(`unexpected ${call.method} ${url}`)
    return typeof next === 'function' ? next(call) : next
  }
  return { calls, fetch }
}
const json = (value: unknown, status = 200, headers: Record<string, string> = {}) => new Response(JSON.stringify(value), { status, headers: { 'Content-Type': 'application/json', ...headers } })
const noSleep = async () => {}

describe('v2 client', () => {
  it('is exported as v2 from the package root', () => expect(v2.SupertextClient).toBe(SupertextClient))

  it('translateText sends the documented body and reads the answer', async () => {
    const { calls, fetch } = fake([json({ request_id: 'r1', detected_source_lang: 'en', translated_text: ['Hallo', 'Welt'], enforced_terms: { shop: 'Laden' } })])
    const client = new SupertextClient(' Bearer st_live_k ', { fetch })
    const result = await client.translateText(['Hello', 'World'], 'de-CH', { sourceLang: 'en', politeness: 'more', glossary: { shop: 'Laden' }, tagHandling: 'html' })
    expect(result).toEqual({ translations: ['Hallo', 'Welt'], detectedSourceLang: 'en', enforcedTerms: { shop: 'Laden' }, requestId: 'r1' })
    expect(calls[0]!.url).toBe('https://api-platform.supertext.com/v1/translate/ai/text')
    expect(calls[0]!.headers.Authorization).toBe('Bearer st_live_k')
    expect(calls[0]!.headers['Content-Type']).toBe('application/json')
    expect(JSON.parse(calls[0]!.body)).toEqual({ text: ['Hello', 'World'], target_lang: 'de-CH', source_lang: 'en', politeness: 'more', glossary: { shop: 'Laden' }, tag_handling: 'html' })
  })

  it('a wrong number of translations is incomplete', async () => {
    const { fetch } = fake([json({ translated_text: ['only one'] })])
    expect(await codeOf(() => new SupertextClient('k', { fetch }).translateText(['a', 'b'], 'de-CH'))).toBe('incomplete_response')
  })

  it('retries a 429 with Retry-After, then maps problem+json', async () => {
    const waits: number[] = []
    const problem = { code: 'payment_required', detail: 'Top up.', error_id: 'e1', reason: 'insufficient_credit' }
    const { calls, fetch } = fake([json({ code: 'rate_limited' }, 429, { 'Retry-After': '2' }), json(problem, 402)])
    const client = new SupertextClient('k', { fetch, sleep: async (ms) => void waits.push(ms) })
    try {
      await client.translateText(['a'], 'de-CH')
      expect.unreachable()
    } catch (e) {
      expect(e).toMatchObject({ code: 'insufficient_credit', status: 402, reason: 'insufficient_credit', errorId: 'e1', detail: 'Top up.' })
    }
    expect(waits).toEqual([2000])
    expect(calls).toHaveLength(2)
  })

  it('never puts the key into a message', async () => {
    const { fetch } = fake([new Response('bad key st_live_secret123', { status: 401 })])
    try {
      await new SupertextClient('st_live_secret123', { fetch }).getAccount()
      expect.unreachable()
    } catch (e) {
      expect(String((e as Error).message)).not.toContain('st_live_secret123')
      expect((e as SupertextError).detail).toBe('bad key ***')
    }
  })

  it('translateTexts: plain and HTML requests, a long segment as a file, blanks kept', async () => {
    const { calls, fetch } = fake([
      (c) => json({ translated_text: JSON.parse(c.body).text.map((t: string) => `T:${t}`) }),
      (c) => json({ translated_text: JSON.parse(c.body).text.map((t: string) => `H:${t}`) }),
      json({ file_id: 'f1' }, 202),
      json({ file_id: 'f1', status: 'done' }),
      new Response('<div data-st-id="0">LONG</div>\n', { status: 200, headers: { 'Content-Disposition': 'attachment; filename="content.de-CH.html"' } }),
      json({ file_id: 'f1', status: 'deleted' }),
    ])
    const client = new SupertextClient('k', { fetch, sleep: noSleep })
    const out = await client.translateTexts({ a: 'one', b: { text: '<b>two</b>', html: true }, c: ' ', d: 'long text here' }, 'de-CH', { maxCharacters: 10 })
    expect(out).toEqual({ a: 'T:one', b: 'H:<b>two</b>', c: ' ', d: 'LONG' })
    expect(calls.map((c) => `${c.method} ${c.url.replace('https://api-platform.supertext.com/v1/', '')}`)).toEqual([
      'POST translate/ai/text',
      'POST translate/ai/text',
      'POST translate/ai/file',
      'GET translate/ai/file/f1/status',
      'GET translate/ai/file/f1/translation',
      'DELETE translate/ai/file/f1',
    ])
    expect(JSON.parse(calls[0]!.body).tag_handling).toBeUndefined()
    expect(JSON.parse(calls[1]!.body).tag_handling).toBe('html')
    expect(calls[2]!.body).toContain('Content-Type: text/html\r\n')
    expect(calls[2]!.body).toContain('name="target_lang"\r\n\r\nde-CH')
  })

  it('a failed file translation throws translation_error and still deletes', async () => {
    const { calls, fetch } = fake([json({ file_id: 'f1' }, 202), json({ status: 'translating' }), json({ status: 'error', error: 'Corrupt.' }), json({})])
    const client = new SupertextClient('k', { fetch, sleep: noSleep })
    try {
      await client.translateFile(new Uint8Array([1, 2, 3]), 'a.docx', 'fr-CH', { useOcr: false, glossary: { a: 'b' } })
      expect.unreachable()
    } catch (e) {
      expect(e).toMatchObject({ code: 'translation_error', detail: 'Corrupt.' })
    }
    expect(calls.at(-1)!.method).toBe('DELETE')
    expect(calls[0]!.body).toContain('Content-Type: application/vnd.openxmlformats-officedocument.wordprocessingml.document')
    expect(calls[0]!.body).toContain('name="glossary"\r\n\r\n{"a":"b"}')
    expect(calls[0]!.body).toContain('name="use_ocr"\r\n\r\nfalse')
  })

  it('downloads answer null while not ready', async () => {
    const { fetch } = fake([json({ status: 'in_progress' }, 202), json({ status: 'in_progress' }, 202), json({ translated_text: 'Geprüft' })])
    const client = new SupertextClient('k', { fetch })
    expect(await client.downloadFile('x')).toBeNull()
    expect(await client.getFusedText('t')).toBeNull()
    expect(await client.getFusedText('t')).toBe('Geprüft')
  })

  it('fused text order with briefing and idempotency key', async () => {
    const { calls, fetch } = fake([json({ translation_id: 'u-1', briefing_applied: true, service_label: 'Optimisation', request_id: 'r' }, 202)])
    const order = await new SupertextClient('k', { fetch }).orderFusedText('Hello', 'en', 'de-CH', { briefing: 'Friendly', idempotencyKey: 'idem-1' })
    expect(order).toEqual({ translationId: 'u-1', briefingApplied: true, serviceLabel: 'Optimisation', requestId: 'r' })
    expect(calls[0]!.headers['Idempotency-Key']).toBe('idem-1')
    expect(JSON.parse(calls[0]!.body)).toEqual({ text: 'Hello', source_lang: 'en', target_lang: 'de-CH', briefing: 'Friendly' })
  })

  it('fused file: order (HTML, briefing, OCR), status, download, quote', async () => {
    const { calls, fetch } = fake([
      json({ translation_id: 'ff-1', briefing_applied: false, service_label: 'Verification' }, 202),
      json({ status: 'in_progress', estimated_duration_left_in_seconds: 0 }),
      json({ status: 'failed', error: 'The document held no text.' }),
      json({ status: 'in_progress' }, 202),
      new Response('<html><body><p data-st-id="1">Hallo</p></body></html>', { status: 200, headers: { 'Content-Type': 'text/html', 'Content-Disposition': "attachment; filename*=UTF-8''seite-de.html" } }),
      json({ prices: { chf: 40 }, estimated_duration_in_seconds: 14400, word_count: 120, character_count: 700, briefing_applied: true, service_label: 'Optimisation' }),
    ])
    const client = new SupertextClient('k', { fetch })
    const html = new TextEncoder().encode('<html><body><p data-st-id="1">Hello</p></body></html>')
    expect(await client.orderFusedFile(html, 'page.html', 'en', 'de-CH', { politeness: 'more', useOcr: false })).toEqual({ translationId: 'ff-1', briefingApplied: false, serviceLabel: 'Verification', requestId: null })
    expect(calls[0]!.url).toBe('https://api-platform.supertext.com/v1/translate/fused/file')
    expect(calls[0]!.body).toContain('name="source_lang"\r\n\r\nen')
    expect(calls[0]!.body).toContain('name="target_lang"\r\n\r\nde-CH')
    expect(calls[0]!.body).toContain('name="politeness"\r\n\r\nmore')
    expect(calls[0]!.body).toContain('name="use_ocr"\r\n\r\nfalse')
    expect(calls[0]!.body).toContain('filename="page.html"\r\nContent-Type: text/html')
    expect(calls[0]!.body).not.toContain('name="briefing"')
    expect(await client.getFusedFileStatus('ff-1')).toEqual({ status: 'in_progress', detectedSourceLang: null, estimatedSecondsLeft: 0, error: null })
    expect(calls[1]!.url).toBe('https://api-platform.supertext.com/v1/translate/fused/file/ff-1/status')
    expect(await client.getFusedFileStatus('ff-1')).toMatchObject({ status: 'failed', error: 'The document held no text.' })
    expect(await client.downloadFusedFile('ff-1')).toBeNull()
    const file = await client.downloadFusedFile('ff-1')
    expect(calls[4]!.url).toBe('https://api-platform.supertext.com/v1/translate/fused/file/ff-1/translation')
    expect(file!.filename).toBe('seite-de.html')
    expect(new TextDecoder().decode(file!.content)).toContain('Hallo')
    expect(await client.quoteFusedFile(html, 'page.html', 'en', 'de-CH', { briefing: 'Formal, for customers' })).toEqual({ prices: { chf: 40 }, estimatedDurationSeconds: 14400, wordCount: 120, characterCount: 700, briefingApplied: true, serviceLabel: 'Optimisation' })
    expect(calls[5]!.url).toBe('https://api-platform.supertext.com/v1/translate/fused/file/quote')
    expect(calls[5]!.body).toContain('name="briefing"\r\n\r\nFormal, for customers')
  })

  it('a fused file order needs both languages; nothing sent', async () => {
    const { calls, fetch } = fake([])
    expect(await codeOf(() => new SupertextClient('k', { fetch }).orderFusedFile(new Uint8Array([1]), 'a.html', '', 'de-CH'))).toBe('unsupported_language')
    expect(calls).toHaveLength(0)
  })

  it('account, features, detection, quotes', async () => {
    const { calls, fetch } = fake([
      json({ workspace_id: 'w', workspace_name: 'W', api_key_name: 'CMS', api_key_prefix: 'st_live_ab', api_key_expires_at: '2027-01-01T00:00:00Z' }),
      json({ supported_features: [{ source_lang: 'en', target_lang: 'de-CH', features: ['supports_politeness'] }, { bad: 1 }] }),
      json({ detected_languages: [{ lang_code: 'en', confidence: 0.9, supports_translation: true }] }),
      json({ character_count: 5, prices: { chf: 0.0001, bad: 'x' } }),
      json({ prices: { chf: 12.5 }, estimated_duration_in_seconds: 3600, word_count: 10, briefing_applied: false, service_label: 'Verification' }),
    ])
    const client = new SupertextClient('k', { fetch })
    expect((await client.getAccount()).workspaceName).toBe('W')
    expect(await client.getFeatures({ sourceLang: 'en', targetLang: 'de-CH' })).toEqual([{ sourceLang: 'en', targetLang: 'de-CH', features: ['supports_politeness'] }])
    expect(calls[1]!.url).toBe('https://api-platform.supertext.com/v1/features?source_lang=en&target_lang=de-CH')
    expect(await client.detectLanguage('Hello')).toEqual([{ langCode: 'en', confidence: 0.9, supportsTranslation: true }])
    expect(await client.quoteText(['Hello'], 'de-CH')).toEqual({ characterCount: 5, prices: { chf: 0.0001 } })
    expect(await client.quoteFusedText('Hello', 'en', 'de-CH')).toMatchObject({ prices: { chf: 12.5 }, wordCount: 10, characterCount: null, briefingApplied: false })
  })

  it('webhooks', async () => {
    const hook = { id: 'h1', url: 'https://cms.example/hook', event_types: ['translation.ai_file.completed'], description: null, status: 'active', disabled_reason: null, created_at: '2026-11-01T00:00:00Z', last_delivery_at: null, last_failure_at: null, last_failure_reason: null, consecutive_failures: 0 }
    const { calls, fetch } = fake([json({ ...hook, secret: 'whsec_abc' }, 201), json({ items: [hook] }), json({ ...hook, status: 'active' }), new Response(null, { status: 204 }), json({ delivered: true, status_code: 200, error: null, duration_ms: 42 })])
    const client = new SupertextClient('k', { fetch })
    expect((await client.createWebhook({ url: hook.url, eventTypes: hook.event_types })).secret).toBe('whsec_abc')
    expect(JSON.parse(calls[0]!.body)).toEqual({ url: hook.url, event_types: hook.event_types })
    expect(await client.listWebhooks()).toHaveLength(1)
    await client.updateWebhook('h1', { enabled: true, description: null })
    expect(JSON.parse(calls[2]!.body)).toEqual({ description: null, enabled: true })
    expect(calls[2]!.method).toBe('PATCH')
    await client.deleteWebhook('h1')
    expect(await client.testWebhook('h1')).toEqual({ delivered: true, statusCode: 200, error: null, durationMs: 42 })
  })

  it('a blank target or key sends nothing', async () => {
    const client = new SupertextClient('k', { fetch: async () => expect.unreachable() })
    expect(await codeOf(() => client.translateTexts({ a: 'x' }, ' '))).toBe('unsupported_language')
    expect(await codeOf(() => new SupertextClient(' ', { fetch: async () => expect.unreachable() }).getAccount())).toBe('missing_api_key')
  })

  it('reads file names from Content-Disposition', () => {
    expect(filenameFrom('attachment; filename="a b.docx"')).toBe('a b.docx')
    expect(filenameFrom("attachment; filename=x.pdf; filename*=UTF-8''Z%C3%BCrich.docx")).toBe('Zürich.docx')
    expect(filenameFrom(null)).toBeNull()
  })
})
