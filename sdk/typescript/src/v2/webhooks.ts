import { SupertextError } from './errors.js'

/** How far a webhook's timestamp may be from now, either way. */
export const WEBHOOK_TOLERANCE_SECONDS = 300

/** A verified webhook event. `id` is the `webhook-id` header: de-duplicate on it (delivery is at least once). */
export interface WebhookEvent {
  id: string
  type: string
  timestamp: string
  data: Record<string, unknown>
}

export type WebhookHeaders = Headers | Readonly<Record<string, string | readonly string[] | undefined>>

const invalid = () => new SupertextError('invalid_webhook')

function header(headers: WebhookHeaders, name: string): string | undefined {
  if (typeof (headers as Headers).get === 'function') return (headers as Headers).get(name) ?? undefined
  for (const [key, value] of Object.entries(headers as Record<string, string | readonly string[] | undefined>)) {
    if (key.toLowerCase() === name) return typeof value === 'string' ? value : value?.[0]
  }
  return undefined
}

function base64Decode(text: string): Uint8Array {
  if (!/^[A-Za-z0-9+/]*={0,2}$/.test(text) || text.length % 4 !== 0) throw invalid()
  const binary = atob(text)
  const out = new Uint8Array(binary.length)
  for (let i = 0; i < binary.length; i++) out[i] = binary.charCodeAt(i)
  return out
}

function base64Encode(bytes: Uint8Array): string {
  let binary = ''
  for (const b of bytes) binary += String.fromCharCode(b)
  return btoa(binary)
}

function equalConstantTime(a: string, b: string): boolean {
  if (a.length !== b.length) return false
  let diff = 0
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i)
  return diff === 0
}

/**
 * Verifies a webhook request the Standard Webhooks way and returns its event
 * (spec/v2/webhooks.json). Pass the raw body exactly as received, before any JSON
 * parsing. Throws `invalid_webhook` if anything doesn't match.
 */
export async function verifyWebhook(secret: string, headers: WebhookHeaders, rawBody: string, nowSeconds: number = Math.floor(Date.now() / 1000)): Promise<WebhookEvent> {
  const key = base64Decode((secret ?? '').startsWith('whsec_') ? secret.slice('whsec_'.length) : secret ?? '')
  if (key.length === 0) throw invalid()
  const id = header(headers, 'webhook-id')
  const timestamp = header(headers, 'webhook-timestamp')
  const signatures = header(headers, 'webhook-signature')
  if (!id || !timestamp || !signatures || !/^[0-9]+$/.test(timestamp)) throw invalid()
  if (Math.abs(nowSeconds - Number(timestamp)) > WEBHOOK_TOLERANCE_SECONDS) throw invalid()

  const subtle = globalThis.crypto.subtle
  const hmacKey = await subtle.importKey('raw', key as BufferSource, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign'])
  const signed = new TextEncoder().encode(`${id}.${timestamp}.${rawBody}`)
  const expected = base64Encode(new Uint8Array(await subtle.sign('HMAC', hmacKey, signed)))
  let matched = false
  for (const entry of signatures.split(' ')) {
    const comma = entry.indexOf(',')
    if (comma > 0 && entry.slice(0, comma) === 'v1' && equalConstantTime(entry.slice(comma + 1), expected)) matched = true
  }
  if (!matched) throw invalid()

  let body: unknown
  try {
    body = JSON.parse(rawBody)
  } catch {
    throw invalid()
  }
  if (!body || typeof body !== 'object' || Array.isArray(body)) throw invalid()
  const o = body as Record<string, unknown>
  if (typeof o.type !== 'string' || typeof o.timestamp !== 'string') throw invalid()
  const data = o.data && typeof o.data === 'object' && !Array.isArray(o.data) ? (o.data as Record<string, unknown>) : {}
  return { id, type: o.type, timestamp: o.timestamp, data }
}
