// Run from the repository root against an isolated Vite dev server.
const { chromium } = require('../../frontend/node_modules/playwright');
const load = require('./editor_load.json');
const { writeFileSync } = require('node:fs');
const assert = require('node:assert/strict');

async function main() {
  const [url, generation, file] = process.argv.slice(2);
  assert.match(url, /^http:\/\/127\.0\.0\.1:2\d{4}$/);
  const browser = await chromium.launch();
  try {
    const page = await browser.newPage();
    const network = {};
    page.on('response', res => {
      if (res.url().endsWith('/editor/analyze')) {
        network[res.status()] = (network[res.status()] ?? 0) + 1;
      }
    });
    await page.goto(url + '/api/v1/workspace');
    assert.equal(JSON.parse(await page.locator('body').innerText()).generation, generation);
    const result = await page.evaluate(async load => {
      const { api } = await import('/src/api.ts');
      const records = [];
      const { prefix, suffix, language } = load;
      const offset = prefix.lastIndexOf('twice');
      async function query(phase, operation, value, signal = new AbortController().signal) {
        const start = performance.now();
        const data = { code: prefix + value + suffix, language, operation, offset };
        let status = 200;
        try {
          const result = await api('/editor/analyze', { method: 'POST', data, signal });
          if (signal.aborted || !Array.isArray(result) ||
              (operation === 'definition' && result[0]?.from !== prefix.indexOf('twice'))) {
            throw Error(`Invalid ${operation}`);
          }
        } catch (error) {
          if (error.name === 'AbortError') status = 'aborted';
          else if (error.status === 429) status = 429;
          else throw error;
        }
        records.push({ phase, operation, status, ms: performance.now() - start });
      }
      await query('initial', 'definition', 0);
      const start = performance.now();
      for (let i = 0; i < load.rounds; i++) {
        await Promise.all(load.burst.map(op => query('burst', op, i)));
        await query('recovery', 'definition', i);
      }
      const burstMs = performance.now() - start;
      for (let i = 0; i < 10; i++) {
        const pending = [];
        let controller;
        for (const delay of load.typingMs) {
          controller?.abort();
          controller = new AbortController();
          pending.push(query('typing', 'diagnostics', pending.length, controller.signal));
          await new Promise(resolve => setTimeout(resolve, delay));
        }
        await Promise.all(pending);
      }
      return { records, burstMs };
    }, load);
    writeFileSync(file, JSON.stringify({ ...result, network }, null, 2) + '\n', { flag: 'wx' });
    console.log({ network, burstMs: result.burstMs });
    for (const phase of ['burst', 'recovery', 'typing']) {
      const batch = result.records.filter(r => r.phase === phase);
      const times = batch.filter(r => r.status === 200).map(r => r.ms).sort((a, b) => a - b);
      console.log(phase, times.length, '/', batch.length, 'p50/p95/p99 ms',
        [0.5, 0.95, 0.99].map(q => times[Math.ceil(times.length * q) - 1]));
    }
  } finally {
    await browser.close();
  }
}

main().catch(error => { console.error(error); process.exitCode = 1; });
