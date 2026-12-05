const ALPHABET = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
const ROOM_TTL_MS = 6 * 60 * 60 * 1000;
const MEMBER_TTL_MS = 15 * 60 * 1000;
const MAX_REQUEST_BYTES = 16 * 1024;
const MAX_MEMBERS = 100;
const MAX_NAME = 40;
const MAX_CHAT = 300;
const MAX_CHAT_PER_WINDOW = 6;
const CHAT_WINDOW_MS = 10_000;
const encoder = new TextEncoder();
const cors = {
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Methods': 'GET,POST,OPTIONS',
  'Access-Control-Allow-Headers': 'Authorization,Content-Type',
  'Content-Type': 'application/json; charset=utf-8',
};
const reply = (data, status = 200) => Response.json(data, { status, headers: cors });

function randomBytes(length) { const bytes = new Uint8Array(length); crypto.getRandomValues(bytes); return bytes; }
function secretId() { return btoa(String.fromCharCode(...randomBytes(32))).replace(/=/g, '').replace(/\+/g, '-').replace(/\//g, '_'); }
function publicMemberId() { return [...randomBytes(16)].map(byte => byte.toString(16).padStart(2, '0')).join(''); }
function messageId() { return publicMemberId(); }
function code6() { let code = ''; for (const byte of randomBytes(6)) code += ALPHABET[byte % ALPHABET.length]; return code; }
function cleanName(value, fallback) {
  if (value === undefined || value === null) return fallback;
  if (typeof value !== 'string') throw new Error('invalid name');
  return value.replace(/[\u0000-\u001f\u007f]/g, ' ').replace(/\s+/g, ' ').trim().slice(0, MAX_NAME) || fallback;
}
async function readJson(request) {
  const declared = Number(request.headers.get('Content-Length') || 0);
  if (declared > MAX_REQUEST_BYTES) throw new Error('payload too large');
  const raw = await request.text();
  if (encoder.encode(raw).length > MAX_REQUEST_BYTES) throw new Error('payload too large');
  try { return JSON.parse(raw); } catch { throw new Error('invalid json'); }
}
function objectBody(body) { if (!body || typeof body !== 'object' || Array.isArray(body)) throw new Error('invalid request'); return body; }
function appendChat(room, name, text, kind = 'user') {
  room.chat.push({ id: messageId(), name, text, kind, ts: Date.now() });
  if (room.chat.length > 100) room.chat = room.chat.slice(-100);
}
function promoteHost(room, nextId) {
  const next = room.members.find(member => member.clientId === nextId && member.active);
  if (!next) return false;
  const old = room.members.find(member => member.clientId === room.hostId);
  if (old) old.role = 'guest';
  next.role = 'host'; room.hostId = nextId;
  return true;
}
function touchMember(room, request) {
  const credential = (request.headers.get('Authorization') || '').replace(/^Bearer\s+/i, '');
  if (!/^[A-Za-z0-9_-]{43}$/.test(credential)) return null;
  const member = room.members.find(value => value.clientId === credential);
  const now = Date.now();
  if (!member || !member.active || now - member.seenAt > MEMBER_TTL_MS) return null;
  member.seenAt = now; room.activityAt = now;
  return { clientId: credential, member };
}
function publicState(room) {
  const now = Date.now();
  return {
    code: room.code,
    video: { ...room.video },
    members: room.members.filter(member => member.active && now - member.seenAt <= MEMBER_TTL_MS)
      .map(member => ({ member_id: member.memberId, name: member.name, role: member.role, muted: member.muted })),
    chat: room.chat.slice(-50).map(({ id, name, text, kind, ts }) => ({ id, name, text, kind, ts })),
    now,
  };
}
function cleanVideoUpdate(data) {
  if (!data || typeof data !== 'object' || Array.isArray(data)) throw new Error('invalid video');
  const update = {};
  if (Object.hasOwn(data, 'realid')) { if (typeof data.realid !== 'string' || data.realid.length > 200) throw new Error('invalid video'); update.realid = data.realid; }
  if (Object.hasOwn(data, 'title')) { if (typeof data.title !== 'string' || data.title.length > 200) throw new Error('invalid video'); update.title = data.title; }
  if (Object.hasOwn(data, 'pos')) { if (typeof data.pos !== 'number' || !Number.isFinite(data.pos) || data.pos < 0 || data.pos > 604800) throw new Error('invalid video'); update.pos = data.pos; }
  if (Object.hasOwn(data, 'playing')) { if (typeof data.playing !== 'boolean') throw new Error('invalid video'); update.playing = data.playing; }
  if (Object.hasOwn(data, 'rate')) { if (typeof data.rate !== 'number' || !Number.isFinite(data.rate) || data.rate < 0.25 || data.rate > 4) throw new Error('invalid video'); update.rate = data.rate; }
  if (!Object.keys(update).length) throw new Error('invalid video');
  return update;
}
function targetMember(room, body, auth) {
  if (typeof body.target_id !== 'string' || !/^[a-f0-9]{32}$/.test(body.target_id)) return null;
  const member = room.members.find(value => value.memberId === body.target_id);
  if (!member || member.clientId === auth.clientId || !member.active || member.role === 'host') return null;
  return member;
}

export class RoomDO {
  constructor(state) {
    this.state = state;
    this.room = null;
    this.tail = Promise.resolve();
    this.ready = state.blockConcurrencyWhile(async () => { this.room = await state.storage.get('room') || null; });
  }
  fetch(request) {
    const task = this.tail.then(async () => { await this.ready; return this.handle(request); });
    this.tail = task.catch(() => {});
    return task;
  }
  async save() {
    if (this.room) await this.state.storage.put('room', this.room);
    else await this.state.storage.delete('room');
  }
  async handle(request) {
    const url = new URL(request.url);
    const endpoint = url.pathname.replace(/^\/+/, '');
    if (request.method === 'OPTIONS') return new Response(null, { headers: cors });
    try {
      if (endpoint === 'health' && request.method === 'GET') return reply({ ok: true, persistent: true, room_exists: !!this.room });
      if (endpoint === 'room/create' && request.method === 'POST') {
        if (this.room && Date.now() - this.room.activityAt <= ROOM_TTL_MS) return reply({ error: 'code collision' }, 409);
        const body = objectBody(await readJson(request));
        const code = url.searchParams.get('code') || '';
        if (!/^[A-Z0-9]{6}$/.test(code)) return reply({ error: 'invalid code' }, 400);
        const now = Date.now(), clientId = secretId(), memberId = publicMemberId();
        this.room = {
          code, hostId: clientId,
          video: { realid: '', title: '', pos: 0, playing: false, rate: 1, ts: now },
          members: [{ clientId, memberId, name: cleanName(body.name, 'Host'), role: 'host', active: true, muted: false, seenAt: now, chatWindowAt: now, chatCount: 0 }],
          chat: [], activityAt: now,
        };
        appendChat(this.room, 'النظام', 'تم إنشاء الغرفة', 'system');
        await this.save();
        return reply({ code, client_id: clientId, member_id: memberId, role: 'host' });
      }
      if (endpoint === 'room/join' && request.method === 'POST') {
        const body = objectBody(await readJson(request));
        const code = String(body.code || '').toUpperCase();
        if (!this.room || this.room.code !== code || Date.now() - this.room.activityAt > ROOM_TTL_MS) return reply({ error: 'الغرفة غير موجودة' }, 404);
        const now = Date.now();
        this.sweep(now);
        if (this.room.members.filter(member => member.active && now - member.seenAt <= MEMBER_TTL_MS).length >= MAX_MEMBERS) return reply({ error: 'الغرفة ممتلئة' }, 429);
        const clientId = secretId(), memberId = publicMemberId();
        const member = { clientId, memberId, name: cleanName(body.name, 'ضيف'), role: 'guest', active: true, muted: false, seenAt: now, chatWindowAt: now, chatCount: 0 };
        this.room.members.push(member); appendChat(this.room, 'النظام', `${member.name} انضم`, 'system'); this.room.activityAt = now;
        await this.save();
        return reply({ code, client_id: clientId, member_id: memberId, role: 'guest', video: { ...this.room.video } });
      }
      const code = String(url.searchParams.get('code') || '').toUpperCase();
      if (!this.room || this.room.code !== code || Date.now() - this.room.activityAt > ROOM_TTL_MS) {
        if (this.room && Date.now() - this.room.activityAt > ROOM_TTL_MS) { this.room = null; await this.save(); }
        return reply({ error: 'not found' }, 404);
      }
      const now = Date.now();
      this.sweep(now);
      if (!this.room) { await this.save(); return reply({ error: 'not found' }, 404); }
      const auth = touchMember(this.room, request);
      if (!auth) { await this.save(); return reply({ error: 'unauthorized' }, 401); }
      if ((endpoint === 'room/state' || endpoint === 'room/poll') && request.method === 'GET') {
        const data = publicState(this.room); await this.save(); return reply(data);
      }
      if (request.method !== 'POST') return reply({ error: 'method not allowed' }, 405);
      const body = objectBody(await readJson(request));
      if (endpoint === 'room/command') {
        if (auth.member.role !== 'host' || this.room.hostId !== auth.clientId) return reply({ error: 'host only' }, 403);
        if (body.type !== 'video') return reply({ error: 'invalid command' }, 400);
        this.room.video = { ...this.room.video, ...cleanVideoUpdate(body.data), ts: Date.now() };
      } else if (endpoint === 'room/chat') {
        if (typeof body.text !== 'string') return reply({ error: 'invalid message' }, 400);
        const text = body.text.replace(/[\u0000-\u001f\u007f]/g, ' ').replace(/\s+/g, ' ').trim();
        if (!text || text.length > MAX_CHAT) return reply({ error: 'invalid message' }, 400);
        if (auth.member.muted) return reply({ error: 'muted' }, 403);
        const at = Date.now();
        if (at - auth.member.chatWindowAt >= CHAT_WINDOW_MS) { auth.member.chatWindowAt = at; auth.member.chatCount = 0; }
        if (auth.member.chatCount >= MAX_CHAT_PER_WINDOW) return reply({ error: 'rate limited' }, 429);
        auth.member.chatCount++; appendChat(this.room, auth.member.name, text, 'user');
      } else if (endpoint === 'room/leave') {
        auth.member.active = false; auth.member.seenAt = Date.now(); appendChat(this.room, 'النظام', `${auth.member.name} غادر`, 'system');
        if (this.room.hostId === auth.clientId) this.promoteOrDelete();
      } else if (['room/kick', 'room/mute', 'room/transfer', 'room/clear_chat'].includes(endpoint)) {
        if (auth.member.role !== 'host' || this.room.hostId !== auth.clientId) return reply({ error: 'host only' }, 403);
        if (endpoint === 'room/clear_chat') { this.room.chat = []; appendChat(this.room, 'النظام', 'تم مسح الدردشة', 'system'); }
        else {
          const target = targetMember(this.room, body, auth);
          if (!target) return reply({ error: 'invalid target' }, 400);
          if (endpoint === 'room/kick') { target.active = false; target.seenAt = Date.now(); appendChat(this.room, 'النظام', `تم طرد ${target.name}`, 'system'); }
          else if (endpoint === 'room/mute') { if (typeof body.muted !== 'boolean') return reply({ error: 'invalid muted state' }, 400); target.muted = body.muted; appendChat(this.room, 'النظام', `${target.name} ${target.muted ? 'تم كتمه' : 'أُلغي كتمه'}`, 'system'); }
          else { this.promoteHost(target.clientId); appendChat(this.room, 'النظام', `انتقلت الاستضافة إلى ${target.name}`, 'system'); }
        }
      } else return reply({ error: 'not found' }, 404);
      if (this.room) await this.save(); else await this.state.storage.delete('room');
      return reply({ ok: true });
    } catch (error) {
      const message = error instanceof Error ? error.message : 'internal error';
      if (['payload too large', 'invalid json', 'invalid name', 'invalid video', 'invalid request'].includes(message)) return reply({ error: message }, 400);
      return reply({ error: 'internal error' }, 500);
    }
  }
  sweep(now) {
    if (!this.room) return;
    if (now - this.room.activityAt > ROOM_TTL_MS) { this.room = null; return; }
    this.room.members = this.room.members.filter(member => now - member.seenAt <= MEMBER_TTL_MS || member.active === false);
    this.room.chat = this.room.chat.filter(message => now - message.ts < ROOM_TTL_MS).slice(-100);
    const host = this.room.members.find(member => member.clientId === this.room.hostId && member.active);
    if (!host) this.promoteOrDelete();
  }
  promoteHost(nextId) {
    const next = this.room?.members.find(member => member.clientId === nextId && member.active);
    if (!next) return false;
    const old = this.room.members.find(member => member.clientId === this.room.hostId);
    if (old) old.role = 'guest'; next.role = 'host'; this.room.hostId = nextId; return true;
  }
  promoteOrDelete() {
    if (!this.room) return;
    const next = this.room.members.filter(member => member.active).sort((a, b) => a.seenAt - b.seenAt)[0];
    if (next) this.promoteHost(next.clientId); else this.room = null;
  }
}

function validCode(value) { return typeof value === 'string' && /^[A-Z0-9]{6}$/i.test(value); }
export default {
  async fetch(request, env) {
    if (request.method === 'OPTIONS') return new Response(null, { headers: cors });
    const url = new URL(request.url);
    if (url.pathname === '/health' && request.method === 'GET') return reply({ ok: true, service: 'alphaflix-room-relay', persistence: 'durable-objects' });
    const match = url.pathname.match(/^\/room\/(create|join|state|poll|command|chat|leave|kick|mute|transfer|clear_chat)$/);
    if (!match) return reply({ error: 'not found' }, 404);
    const endpoint = match[1];
    const expected = ['state', 'poll'].includes(endpoint) ? 'GET' : 'POST';
    if (request.method !== expected) return reply({ error: 'method not allowed' }, 405);
    try {
      let code = url.searchParams.get('code') || '';
      const body = request.method === 'POST' ? objectBody(await readJson(request.clone())) : null;
      if (endpoint === 'create') { /* code is generated per room below */ }
      if (endpoint === 'join') code = String(body.code || '');
      if (endpoint === 'create') {
        for (let attempt = 0; attempt < 8; attempt++) {
          const candidate = code6();
          const id = env.ROOMS.idFromName(candidate);
          const stub = env.ROOMS.get(id);
          const target = new Request(`https://room.internal/room/create?code=${candidate}`, {
            method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
          });
          const response = await stub.fetch(target);
          if (response.status !== 409) return response;
        }
        return reply({ error: 'could not allocate room code' }, 503);
      }
      if (!validCode(code)) return reply({ error: 'invalid code' }, 400);
      const codeUpper = code.toUpperCase();
      const params = new URLSearchParams(url.searchParams);
      params.delete('client_id');
      params.set('code', codeUpper);
      const target = new URL(`https://room.internal/room/${endpoint}`);
      target.search = params.toString();
      const headers = new Headers(request.headers);
      headers.delete('Cookie');
      return env.ROOMS.get(env.ROOMS.idFromName(codeUpper)).fetch(new Request(target, { method: request.method, headers, body: body ? JSON.stringify(body) : undefined, redirect: 'manual' }));
    } catch (error) {
      const message = error instanceof Error ? error.message : 'internal error';
      if (['payload too large', 'invalid json'].includes(message)) return reply({ error: message }, 400);
      return reply({ error: 'internal error' }, 500);
    }
  },
};
