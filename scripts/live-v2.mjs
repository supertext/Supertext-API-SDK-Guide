// Live check of the TypeScript v2 client against Supertext's platform API: key check, account, features,
// a quote, one small translateTexts (plain and HTML; costs a few characters of credit) and the error for a
// wrong key. Needs SUPERTEXT_API_KEY_V2 and a built sdk/typescript (npm run build). Exit code 1 on a failure.
//
//     SUPERTEXT_API_KEY_V2=… node scripts/live-v2.mjs
import { SupertextClient, SupertextError } from '../sdk/typescript/dist/v2/index.js'

const key = process.env.SUPERTEXT_API_KEY_V2 ?? ''
if (!key) {
  console.error('SUPERTEXT_API_KEY_V2 is not set')
  process.exit(2)
}
const client = new SupertextClient(key, { userAgent: 'Supertext-API-SDK-Guide-live-check' })
let failed = 0
async function check(name, run) {
  try {
    const note = await run()
    console.log(`ok   ${name}${note ? `: ${note}` : ''}`)
  } catch (error) {
    failed++
    const e = error instanceof SupertextError ? `${error.code} (HTTP ${error.status ?? '-'}) ${error.detail ?? ''}` : String(error)
    console.log(`FAIL ${name}: ${e}`)
  }
}
const expect = (ok, message) => {
  if (!ok) throw new Error(message)
}

await check('checkApiKey', async () => {
  const c = await client.checkApiKey()
  expect(c.status === 'ok', `status ${c.status}, HTTP ${c.httpStatus}, ${c.errorCode ?? ''}`)
})
await check('getAccount', async () => {
  const a = await client.getAccount()
  expect(a.workspaceId !== '', 'no workspace id')
  return `key prefix ${a.apiKeyPrefix}`
})
await check('getFeatures', async () => {
  const f = await client.getFeatures({ sourceLang: 'en', targetLang: 'de-CH' })
  expect(f.length > 0, 'en → de-CH not listed')
  return f[0].features.join(', ')
})
await check('quoteText', async () => {
  const q = await client.quoteText(['Hello world'], 'de-CH', { sourceLang: 'en' })
  expect(q.characterCount > 0, `character count ${q.characterCount}`)
  return `${q.characterCount} characters`
})
await check('translateTexts', async () => {
  const out = await client.translateTexts(
    { title: 'Good morning', body: { text: '<p>Our <b>new</b> shop opens on Monday.</p>', html: true }, blank: ' ' },
    'de-CH',
    { sourceLang: 'en' },
  )
  expect(Object.keys(out).join() === 'title,body,blank', `keys ${Object.keys(out).join()}`)
  expect(out.blank === ' ', 'blank segment changed')
  expect(out.title.trim() !== '' && out.title !== 'Good morning', `title ${JSON.stringify(out.title)}`)
  expect(/<b>[^<]+<\/b>/.test(out.body), `markup lost: ${out.body}`)
  return `${JSON.stringify(out.title)} / ${out.body}`
})
// A paragraph with three links, two of them in one sentence (the HubSpot plugin's sample article):
// every link must come back once, with its own text.
const LINKS =
  '<p>Damaged on arrival? See <a href="/en/knowledge-base/damaged-chocolate#photos">damaged chocolate</a>, <a href="#before">the first step</a> or <a href="https://www.swiss-chocolate.example/contact">our shop</a>.</p>'
const hrefs = (html) => [...html.matchAll(/href="([^"]*)"/g)].map((m) => m[1])
for (const target of ['de-CH', 'fr-CH', 'it-CH']) {
  await check(`links kept (${target})`, async () => {
    const out = await client.translateTexts({ p: { text: LINKS, html: true } }, target, { sourceLang: 'en' })
    console.log(`     ${out.p}`)
    const got = hrefs(out.p).sort().join(' ')
    expect(got === hrefs(LINKS).sort().join(' '), `links ${hrefs(out.p).join(' ')}`)
  })
}
// The same paragraph through the file endpoint (an HTML document, as in API v1), for comparison.
for (const target of ['de-CH', 'fr-CH']) {
  await check(`links kept, file endpoint (${target})`, async () => {
    const html = await client.translateHtml(`<!DOCTYPE html>\n<html><head><meta charset="utf-8"></head><body>\n<div data-st-id="0">${LINKS}</div>\n</body></html>\n`, target, { sourceLang: 'en' })
    const inner = /<div data-st-id="0">([\s\S]*?)<\/div>/.exec(html)?.[1] ?? html
    console.log(`     ${inner}`)
    expect(hrefs(inner).sort().join(' ') === hrefs(LINKS).sort().join(' '), `links ${hrefs(inner).join(' ')}`)
  })
}
await check('wrong key', async () => {
  try {
    await new SupertextClient('st_live_wrong').getAccount()
  } catch (error) {
    expect(error instanceof SupertextError && error.code === 'authentication_failure', `got ${error?.code ?? error}`)
    expect(!String(error.message).includes('st_live_wrong'), 'key in message')
    return `${error.status} ${error.apiErrorCode ?? ''}`
  }
  throw new Error('no error')
})
process.exit(failed ? 1 : 0)
