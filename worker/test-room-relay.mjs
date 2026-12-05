import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { webcrypto } from 'node:crypto';
if (!globalThis.crypto) globalThis.crypto = webcrypto;

const source = await readFile(new URL('./room-durable.js', import.meta.url), 'utf8');
const moduleUrl = `data:text/javascript;base64,${Buffer.from(source).toString('base64')}`;
const { default: relay, RoomDO } = await import(moduleUrl);
const durableStorage = new Map();
const namespace = {
  idFromName(name) { return name; },
  get(id) {
    return { fetch: request => {
      const storage = {
        get: async key => durableStorage.get(`${id}:${key}`),
        put: async (key, value) => durableStorage.set(`${id}:${key}`, structuredClone(value)),
        delete: async key => durableStorage.delete(`${id}:${key}`),
      };
      const state = { storage, blockConcurrencyWhile: fn => fn() };
      // New instance per request deliberately simulates eviction/restart; persisted state remains.
      return new RoomDO(state).fetch(request);
    } };
  },
};
async function request(path, method = 'GET', body, credential = '') {
  const headers = {};
  if (credential) headers.Authorization = `Bearer ${credential}`;
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  const response = await relay.fetch(new Request(`https://relay.test${path}`, {
    method, headers, body: body === undefined ? undefined : JSON.stringify(body),
  }), { ROOMS: namespace });
  return { status: response.status, body: await response.json() };
}
function status(result, expected, label) { assert.equal(result.status, expected, `${label}: ${result.status} != ${expected}`); }

const created = await request('/room/create', 'POST', { name: 'Host' });
status(created, 200, 'create room');
const { code, client_id: host, member_id: hostMember } = created.body;
assert.match(code, /^[A-Z0-9]{6}$/);
assert.match(host, /^[A-Za-z0-9_-]{43}$/);
assert.match(hostMember, /^[a-f0-9]{32}$/);
status(await request(`/room/state?code=${code}&client_id=${host}`), 401, 'query credential rejected');
status(await request(`/room/state?code=${code}`), 401, 'missing bearer rejected');
let state = await request(`/room/state?code=${code}`, 'GET', undefined, host);
status(state, 200, 'state uses Authorization header');
assert.equal(JSON.stringify(state.body).includes(host), false, 'credentials are not exposed in state');

const joined = await request('/room/join', 'POST', { code, name: 'Guest' });
status(joined, 200, 'join room');
const { client_id: guest, member_id: guestMember } = joined.body;
status(await request(`/room/command?code=${code}`, 'POST', { type: 'video', data: { realid: 'movie-1' } }, guest), 403, 'guest cannot command');
status(await request(`/room/command?code=${code}`, 'POST', { type: 'video', data: { realid: 'movie-1', title: 'Movie', pos: 10, playing: true, rate: 1 } }, host), 200, 'host command');
status(await request(`/room/chat?code=${code}`, 'POST', { name: 'spoof', text: 'Hello' }, guest), 200, 'guest chat');
state = await request(`/room/poll?code=${code}`, 'GET', undefined, host);
assert.ok(state.body.chat.some(message => message.name === 'Guest' && message.text === 'Hello'));
assert.equal(state.body.video.realid, 'movie-1', 'state persisted across new DO instances');
status(await request(`/room/mute?code=${code}`, 'POST', { target_id: guestMember, muted: true }, host), 200, 'host mutes guest');
status(await request(`/room/chat?code=${code}`, 'POST', { text: 'Muted' }, guest), 403, 'muted guest cannot chat');
status(await request(`/room/transfer?code=${code}`, 'POST', { target_id: guestMember }, host), 200, 'host transfer');
state = await request(`/room/state?code=${code}`, 'GET', undefined, guest);
assert.equal(state.body.members.find(member => member.member_id === guestMember)?.role, 'host');
status(await request(`/room/command?code=${code}`, 'POST', { type: 'video', data: { realid: 'movie-2' } }, guest), 200, 'new host command');
status(await request(`/room/kick?code=${code}`, 'POST', { target_id: hostMember }, guest), 200, 'new host kicks former host');
status(await request(`/room/state?code=${code}`, 'GET', undefined, host), 401, 'kicked host loses access');
status(await request(`/room/clear_chat?code=${code}`, 'POST', {}, guest), 200, 'clear chat');
status(await request(`/room/leave?code=${code}`, 'POST', {}, guest), 200, 'host leaves');
status(await request('/room/create', 'POST', { name: 'A'.repeat(50000) }), 400, 'oversized request rejected');
console.log('Durable Object room relay integration tests passed.');
