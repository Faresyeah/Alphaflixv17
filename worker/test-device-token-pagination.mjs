import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';

const source = await readFile(new URL('./src/index.js', import.meta.url), 'utf8');
const moduleUrl = `data:text/javascript;base64,${Buffer.from(source).toString('base64')}`;
const { activeDeviceTokens } = await import(moduleUrl);
const offsets = [];
globalThis.fetch = async (input, init = {}) => {
  const url = new URL(String(input));
  assert.equal(init.method ?? 'GET', 'GET');
  assert.equal(url.searchParams.get('order'), 'fcm_token.asc');
  assert.equal(url.searchParams.get('limit'), '500');
  const offset = Number(url.searchParams.get('offset'));
  offsets.push(offset);
  const start = offset;
  const end = Math.min(start + 500, 501);
  const rows = Array.from({ length: end - start }, (_, index) => ({ fcm_token: `token-${String(start + index).padStart(4, '0')}` }));
  return new Response(JSON.stringify(rows), { status: 200, headers: { 'Content-Type': 'application/json' } });
};

const tokens = await activeDeviceTokens({
  SUPABASE_URL: 'https://supabase.test',
  SUPABASE_SERVICE_ROLE_KEY: 'unit-test-only',
});
assert.deepEqual(offsets, [0, 500]);
assert.equal(tokens.length, 501);
assert.equal(tokens[0], 'token-0000');
assert.equal(tokens[500], 'token-0500');
console.log('Device token pagination test passed (501 rows across 2 pages).');
