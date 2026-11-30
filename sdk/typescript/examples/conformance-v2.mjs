#!/usr/bin/env node
// v2 conformance program for stand-in/conformance.mjs --v2 (see spec/v2/conformance.json).
// Needs the built package: `npm run build` first.
//
//   node stand-in/conformance.mjs --v2 -- node sdk/typescript/examples/conformance-v2.mjs
import { SupertextClient, SupertextError } from '../dist/v2/index.js'

let input = ''
for await (const chunk of process.stdin) input += chunk
const request = JSON.parse(input)

const client = new SupertextClient(process.env.SUPERTEXT_API_KEY ?? '', {
  baseUrl: process.env.SUPERTEXT_API_URL,
  pollIntervalMs: 100,
  userAgent: 'conformance',
})
const segments = new Map(request.segments.map((s) => [s.key, { text: s.text, html: s.html }]))

let output
try {
  const options = { sourceLang: request.sourceLang, politeness: request.politeness }
  if (request.maxCharacters !== undefined) options.maxCharacters = request.maxCharacters
  const translations = await client.translateTexts(segments, request.targetLang, options)
  output = { translations: Object.fromEntries(translations) }
} catch (error) {
  if (!(error instanceof SupertextError)) throw error
  output = { error: { code: error.code, status: error.status ?? null } }
}
process.stdout.write(`${JSON.stringify(output)}\n`)
