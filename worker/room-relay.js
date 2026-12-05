/**
 * AlphaFlix Room Relay — Cloudflare Worker.
 * IMPORTANT: this Map lives only in one isolate; it is not distributed or production-safe
 * across Worker isolates/regions. Use Durable Objects for production room consistency.
 */
const rooms = new Map();
const ROOM_TTL_MS = 6 * 60 * 60 * 1000;
const MEMBER_TTL_MS = 15 * 60 * 1000;
const MAX_REQUEST_BYTES = 16 * 1024;
const MAX_MEMBERS = 100;
const MAX_NAME = 40;
const MAX_CHAT = 300;
const MAX_CHAT_PER_WINDOW = 6;
const CHAT_WINDOW_MS = 10_000;
const alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
const encoder = new TextEncoder();
const cors = {
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Methods': 'GET,POST,OPTIONS',
  'Access-Control-Allow-Headers': 'Content-Type',
  'Content-Type': 'application/json; charset=utf-8',
};
const reply = (data, status = 200) => Response.json(data, { status, headers: cors });

function randomBytes(length) {
  const bytes = new Uint8Array(length);
  crypto.getRandomValues(bytes);
  return bytes;
}
function secretId() {
  const bytes = randomBytes(32);
  return btoa(String.fromCharCode(...bytes)).replace(/=/g, '').replace(/\+/g, '-').replace(/\//g, '_');
}
function publicMemberId() {
  const bytes = randomBytes(16);
  return [...bytes].map(byte => byte.toString(16).padStart(2, '0')).join('');
}
function messageId() {
  return publicMemberId();
}
function code6() {
  let code = '';
  for (const byte of randomBytes(6)) code += alphabet[byte % alphabet.length];
  return code;
}
function cleanName(value, fallback) {
  if (value === undefined || value === null) return fallback;
  if (typeof value !== 'string') throw new Error('invalid name');
  const name = value.replace(/[\u0000-\u001f\u007f]/g, ' ').replace(/\s+/g, ' ').trim().slice(0, MAX_NAME);
  return name || fallback;
}
async function readJson(request) {
  const declared = Number(request.headers.get('Content-Length') || 0);
  if (declared > MAX_REQUEST_BYTES) throw new Error('payload too large');
  const raw = await request.text();
  if (encoder.encode(raw).length > MAX_REQUEST_BYTES) throw new Error('payload too large');
  try { return JSON.parse(raw); } catch { throw new Error('invalid json'); }
}
function appendChat(room, name, text, kind = 'user') {
  room.chat.push({ id: messageId(), name, text, kind, ts: Date.now() });
  if (room.chat.length > 100) room.chat = room.chat.slice(-100);
}
function promoteHost(room, nextId) {
  const next = room.members.get(nextId);
  if (!next || !next.active) return false;
  const old = room.members.get(room.hostId);
  if (old) old.role = 'guest';
  next.role = 'host';
  room.hostId = nextId;
  return true;
}
function sweep(now = Date.now()) {
  for (const [code, room] of rooms) {
    if (now - room.activityAt > ROOM_TTL_MS) { rooms.delete(code); continue; }
    for (const [id, member] of room.members) {
      if (now - member.seenAt > MEMBER_TTL_MS) {
        member.active = false;
        room.members.delete(id);
      }
    }
    const host = room.members.get(room.hostId);
    if (!host || !host.active) {
      const next = [...room.members.entries()]
        .filter(([, member]) => member.active)
        .sort((a, b) => a[1].seenAt - b[1].seenAt)[0];
      if (next) promoteHost(room, next[0]);
      else { rooms.delete(code); continue; }
    }
    room.chat = room.chat.filter(message => now - message.ts < ROOM_TTL_MS).slice(-100);
  }
}
function roomFor(rawCode) {
  if (typeof rawCode !== 'string' || !/^[A-Z0-9]{6}$/i.test(rawCode)) return null;
  return rooms.get(rawCode.toUpperCase()) || null;
}
function touchMember(room, url) {
  const clientId = url.searchParams.get('client_id');
  if (!clientId || !/^[A-Za-z0-9_-]{43}$/.test(clientId)) return null;
  const member = room.members.get(clientId);
  if (!member || !member.active || Date.now() - member.seenAt > MEMBER_TTL_MS) {
    if (member) member.active = false;
    return null;
  }
  member.seenAt = Date.now();
  room.activityAt = member.seenAt;
  return { clientId, member };
}
function publicState(room) {
  const now = Date.now();
  return {
    code: room.code,
    video: { ...room.video },
    members: [...room.members.values()]
      .filter(member => member.active && now - member.seenAt <= MEMBER_TTL_MS)
      .map(member => ({ member_id: member.memberId, name: member.name, role: member.role, muted: member.muted })),
    chat: room.chat.slice(-50).map(({ id, name, text, kind, ts }) => ({ id, name, text, kind, ts })),
    now,
  };
}
function cleanVideoUpdate(data) {
  if (!data || typeof data !== 'object' || Array.isArray(data)) throw new Error('invalid video');
  const update = {};
  if (Object.hasOwn(data, 'realid')) {
    if (typeof data.realid !== 'string' || data.realid.length > 200) throw new Error('invalid video');
    update.realid = data.realid;
  }
  if (Object.hasOwn(data, 'title')) {
    if (typeof data.title !== 'string' || data.title.length > 200) throw new Error('invalid video');
    update.title = data.title;
  }
  if (Object.hasOwn(data, 'pos')) {
    if (typeof data.pos !== 'number' || !Number.isFinite(data.pos) || data.pos < 0 || data.pos > 604800) throw new Error('invalid video');
    update.pos = data.pos;
  }
  if (Object.hasOwn(data, 'playing')) {
    if (typeof data.playing !== 'boolean') throw new Error('invalid video');
    update.playing = data.playing;
  }
  if (Object.hasOwn(data, 'rate')) {
    if (typeof data.rate !== 'number' || !Number.isFinite(data.rate) || data.rate < 0.25 || data.rate > 4) throw new Error('invalid video');
    update.rate = data.rate;
  }
  if (!Object.keys(update).length) throw new Error('invalid video');
  return update;
}
function requireObject(body) {
  if (!body || typeof body !== 'object' || Array.isArray(body)) throw new Error('invalid request');
  return body;
}
function requireHost(room, auth) {
  if (auth.member.role !== 'host' || room.hostId !== auth.clientId) return false;
  return true;
}
function targetMember(room, body, auth) {
  const targetId = body.target_id;
  if (typeof targetId !== 'string' || !/^[a-f0-9]{32}$/.test(targetId)) return null;
  const found = [...room.members.entries()].find(([, member]) => member.memberId === targetId);
  if (!found || found[0] === auth.clientId || !found[1].active || found[1].role === 'host') return null;
  return found;
}
function authOrResponse(room, url) {
  const auth = touchMember(room, url);
  return auth || reply({ error: 'unauthorized' }, 401);
}

export default {
  async fetch(request) {
    const url = new URL(request.url);
    const path = url.pathname;
    if (request.method === 'OPTIONS') return new Response(null, { headers: cors });
    try {
      sweep();
      if (path === '/room/create' && request.method === 'POST') {
        const body = requireObject(await readJson(request));
        const name = cleanName(body.name, 'Host');
        let code = code6();
        while (rooms.has(code)) code = code6();
        const clientId = secretId();
        const memberId = publicMemberId();
        const now = Date.now();
        const room = {
          code,
          hostId: clientId,
          video: { realid: '', title: '', pos: 0, playing: false, rate: 1, ts: now },
          members: new Map([[clientId, { memberId, name, role: 'host', active: true, muted: false, seenAt: now, chatWindowAt: now, chatCount: 0 }]]),
          chat: [],
          activityAt: now,
        };
        appendChat(room, 'النظام', 'تم إنشاء الغرفة', 'system');
        rooms.set(code, room);
        // Bearer client_id is returned only here and on join; hostId is never public.
        return reply({ code, client_id: clientId, member_id: memberId, role: 'host' });
      }
      if (path === '/room/join' && request.method === 'POST') {
        const body = requireObject(await readJson(request));
        const room = roomFor(body.code);
        if (!room) return reply({ error: 'الغرفة غير موجودة' }, 404);
        const name = cleanName(body.name, 'ضيف');
        const living = [...room.members.values()].filter(member => member.active && Date.now() - member.seenAt <= MEMBER_TTL_MS).length;
        if (living >= MAX_MEMBERS) return reply({ error: 'الغرفة ممتلئة' }, 429);
        let clientId = secretId();
        while (room.members.has(clientId)) clientId = secretId();
        let memberId = publicMemberId();
        while ([...room.members.values()].some(member => member.memberId === memberId)) memberId = publicMemberId();
        const now = Date.now();
        room.members.set(clientId, { memberId, name, role: 'guest', active: true, muted: false, seenAt: now, chatWindowAt: now, chatCount: 0 });
        appendChat(room, 'النظام', `${name} انضم`, 'system');
        room.activityAt = now;
        return reply({ code: room.code, client_id: clientId, member_id: memberId, role: 'guest', video: { ...room.video } });
      }
      if ((path === '/room/state' || path === '/room/poll') && request.method === 'GET') {
        const room = roomFor(url.searchParams.get('code'));
        if (!room) return reply({ error: 'not found' }, 404);
        if (!touchMember(room, url)) return reply({ error: 'unauthorized' }, 401);
        return reply(publicState(room));
      }
      if (path === '/room/command' && request.method === 'POST') {
        const room = roomFor(url.searchParams.get('code'));
        if (!room) return reply({ error: 'not found' }, 404);
        const auth = touchMember(room, url);
        if (!auth) return reply({ error: 'unauthorized' }, 401);
        if (!requireHost(room, auth)) return reply({ error: 'host only' }, 403);
        const body = requireObject(await readJson(request));
        if (body.type !== 'video') return reply({ error: 'invalid command' }, 400);
        room.video = { ...room.video, ...cleanVideoUpdate(body.data), ts: Date.now() };
        return reply({ ok: true });
      }
      if (path === '/room/chat' && request.method === 'POST') {
        const room = roomFor(url.searchParams.get('code'));
        if (!room) return reply({ error: 'not found' }, 404);
        const auth = touchMember(room, url);
        if (!auth) return reply({ error: 'unauthorized' }, 401);
        const body = requireObject(await readJson(request));
        if (typeof body.text !== 'string') return reply({ error: 'invalid message' }, 400);
        const text = body.text.replace(/[\u0000-\u001f\u007f]/g, ' ').replace(/\s+/g, ' ').trim();
        if (!text || text.length > MAX_CHAT) return reply({ error: 'invalid message' }, 400);
        if (auth.member.muted) return reply({ error: 'muted' }, 403);
        const now = Date.now();
        if (now - auth.member.chatWindowAt >= CHAT_WINDOW_MS) {
          auth.member.chatWindowAt = now;
          auth.member.chatCount = 0;
        }
        if (auth.member.chatCount >= MAX_CHAT_PER_WINDOW) return reply({ error: 'rate limited' }, 429);
        auth.member.chatCount += 1;
        appendChat(room, auth.member.name, text, 'user');
        return reply({ ok: true });
      }
      if (path === '/room/leave' && request.method === 'POST') {
        const room = roomFor(url.searchParams.get('code'));
        if (!room) return reply({ error: 'not found' }, 404);
        const auth = touchMember(room, url);
        if (!auth) return reply({ error: 'unauthorized' }, 401);
        auth.member.active = false;
        auth.member.seenAt = Date.now();
        room.activityAt = auth.member.seenAt;
        appendChat(room, 'النظام', `${auth.member.name} غادر`, 'system');
        if (room.hostId === auth.clientId) {
          const next = [...room.members.entries()]
            .filter(([id, member]) => id !== auth.clientId && member.active)
            .sort((a, b) => a[1].seenAt - b[1].seenAt)[0];
          if (next) {
            promoteHost(room, next[0]);
            appendChat(room, 'النظام', `أصبحت ${next[1].name} المضيف`, 'system');
          } else rooms.delete(room.code);
        }
        return reply({ ok: true });
      }
      if (['/room/kick', '/room/mute', '/room/transfer', '/room/clear_chat'].includes(path) && request.method === 'POST') {
        const room = roomFor(url.searchParams.get('code'));
        if (!room) return reply({ error: 'not found' }, 404);
        const auth = touchMember(room, url);
        if (!auth) return reply({ error: 'unauthorized' }, 401);
        if (!requireHost(room, auth)) return reply({ error: 'host only' }, 403);
        const body = requireObject(await readJson(request));
        if (path === '/room/clear_chat') {
          room.chat = [];
          appendChat(room, 'النظام', 'تم مسح الدردشة', 'system');
          return reply({ ok: true });
        }
        const target = targetMember(room, body, auth);
        if (!target) return reply({ error: 'invalid target' }, 400);
        const [targetClientId, member] = target;
        if (path === '/room/kick') {
          member.active = false;
          member.seenAt = Date.now();
          appendChat(room, 'النظام', `تم طرد ${member.name}`, 'system');
        } else if (path === '/room/mute') {
          if (typeof body.muted !== 'boolean') return reply({ error: 'invalid muted state' }, 400);
          member.muted = body.muted;
          appendChat(room, 'النظام', `${member.name} ${member.muted ? 'تم كتمه' : 'أُلغي كتمه'}`, 'system');
        } else {
          promoteHost(room, targetClientId);
          appendChat(room, 'النظام', `انتقلت الاستضافة إلى ${member.name}`, 'system');
        }
        return reply({ ok: true });
      }
      if ((path === '/' || path === '/health') && request.method === 'GET') {
        return reply({ ok: true, rooms: rooms.size, service: 'alphaflix-room-relay' });
      }
      return reply({ error: 'not found' }, 404);
    } catch (error) {
      const message = error instanceof Error ? error.message : 'internal error';
      if (['payload too large', 'invalid json', 'invalid name', 'invalid video', 'invalid request'].includes(message)) {
        return reply({ error: message }, 400);
      }
      return reply({ error: 'internal error' }, 500);
    }
  },
};
