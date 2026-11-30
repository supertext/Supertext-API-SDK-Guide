// Compares how API v1 (Classic) and API v2 (platform) keep links and formatting in HTML segments:
// each sample sentence is translated by both into a few languages and printed side by side, with
// whether the links (href values, as a set and in order) and the inline tags came back intact.
// Diagnostic only: it always exits 0. Needs a built sdk/typescript and SUPERTEXT_API_KEY (v1)
// and/or SUPERTEXT_API_KEY_V2 (v2).
//
//     SUPERTEXT_API_KEY=… SUPERTEXT_API_KEY_V2=… node scripts/compare-links.mjs
import { SupertextClient as V1 } from '../sdk/typescript/dist/v1/index.js'
import { SupertextClient as V2 } from '../sdk/typescript/dist/v2/index.js'

const SAMPLES = [
  ['two links in one list', '<p>Damaged on arrival? See <a href="/kb/damaged#photos">damaged chocolate</a>, <a href="#before">the first step</a> or <a href="/contact">our shop</a>.</p>'],
  ['one link mid-sentence', '<p>You can <a href="/returns">return any order</a> within 14 days of delivery.</p>'],
  ['link at the start', '<p><a href="/shipping">Free shipping</a> applies to all orders over CHF 50.</p>'],
  ['two adjacent links', '<p>Please read our <a href="/terms">terms and conditions</a> and our <a href="/privacy">privacy policy</a> before ordering.</p>'],
  ['link inside bold', '<p>Questions? <b>Call us or <a href="/contact">write to us</a></b> any time.</p>'],
  ['bold, italic and a link', '<p>Our <b>new</b> <i>autumn</i> pralines are <a href="/shop/autumn">in the shop</a> now.</p>'],
  ['long link text', '<p>Before you order, <a href="/guide">read our short guide to choosing the right chocolate for your occasion</a>.</p>'],
  ['link on one word', '<p>Track your parcel <a href="/track">here</a>.</p>'],
  ['three links, short sentence', '<p>Pay with <a href="/pay/card">card</a>, <a href="/pay/twint">TWINT</a> or <a href="/pay/invoice">invoice</a>.</p>'],
  ['link with a list', '<ul><li>See <a href="/faq">the FAQ</a></li><li>or <a href="/contact">contact us</a>.</li></ul>'],
]
const TARGETS = ['de-CH', 'fr-CH', 'it-CH']

const hrefs = (html) => [...html.matchAll(/href="([^"]*)"/g)].map((m) => m[1])
const tags = (html) => [...html.matchAll(/<\/?([a-z]+)/g)].map((m) => m[1]).sort().join(',')
function verdict(source, out) {
  const s = hrefs(source)
  const t = hrefs(out)
  if ([...s].sort().join(' ') !== [...t].sort().join(' ')) return `LINKS ${t.length}/${s.length}: ${t.join(' ')}`
  if (tags(source) !== tags(out)) return `TAGS ${tags(out)} (source ${tags(source)})`
  return s.join(' ') === t.join(' ') ? 'ok' : `ok, order ${t.join(' ')}`
}

const clients = []
if (process.env.SUPERTEXT_API_KEY) clients.push(['v1', new V1(process.env.SUPERTEXT_API_KEY, { userAgent: 'Supertext-API-SDK-Guide-compare' })])
if (process.env.SUPERTEXT_API_KEY_V2) clients.push(['v2', new V2(process.env.SUPERTEXT_API_KEY_V2, { userAgent: 'Supertext-API-SDK-Guide-compare' })])
if (clients.length === 0) {
  console.log('No key set: nothing to compare.')
  process.exit(0)
}

const tally = Object.fromEntries(clients.map(([name]) => [name, { ok: 0, problems: 0 }]))
for (const target of TARGETS) {
  // One request per API and language (v1: one document; v2: text requests), so the rate limit isn't a problem.
  const segments = Object.fromEntries(SAMPLES.map(([name, html]) => [name, { text: html, html: true }]))
  const results = {}
  for (const [name, client] of clients) {
    try {
      results[name] = await client.translateTexts(segments, target, { sourceLang: 'en' })
    } catch (error) {
      results[name] = null
      console.log(`${name} ${target}: ${error.code ?? error} ${error.detail ?? ''}`)
    }
  }
  for (const [sample, source] of SAMPLES) {
    console.log(`\n=== ${target} · ${sample}\n    en  ${source}`)
    for (const [name] of clients) {
      const out = results[name]?.[sample]
      if (out === undefined) continue
      const v = verdict(source, out)
      tally[name][v.startsWith('ok') ? 'ok' : 'problems']++
      console.log(`    ${name}  ${out}\n        → ${v}`)
    }
  }
}
console.log('\nSummary (links and tags intact, per API):')
for (const [name, t] of Object.entries(tally)) console.log(`  ${name}: ${t.ok} ok, ${t.problems} with problems`)
process.exit(0)
