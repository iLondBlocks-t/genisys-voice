'use strict';
// Voice relay over WebSocket (TCP). Rooms are keyed by the game server address. No dependencies.
const http = require('http');
const crypto = require('crypto');
const PORT = parseInt(process.env.PORT || '8080', 10);
const MAX_ROOM = 24, MAX_CLIENTS = 200, MAX_ROOMS = 100, FRAME = 163, MAX_PPS = 80;
const GUID = '258EAFA5-E914-47DA-95CA-C5AB0DC85B11';
const rooms = new Map();           // room -> Map(id -> client)
let nextId = 1, total = 0;
const started = Date.now();
const stats = { joins: 0, audio: 0, bad: 0 };

function cleanName(n) { return String(n || '').replace(/[^A-Za-z0-9_ .\-]/g, '').trim().slice(0, 16); }
function cleanRoom(r) { r = String(r || '').trim().toLowerCase(); return /^[a-z0-9.\-:\[\]]{3,64}$/.test(r) ? r : null; }

function frame(op, payload) {
  const len = payload.length; let h;
  if (len < 126) { h = Buffer.alloc(2); h[1] = len; }
  else if (len < 65536) { h = Buffer.alloc(4); h[1] = 126; h.writeUInt16BE(len, 2); }
  else { h = Buffer.alloc(10); h[1] = 127; h.writeBigUInt64BE(BigInt(len), 2); }
  h[0] = 0x80 | op;
  return Buffer.concat([h, payload]);
}
function sendText(c, obj) { if (!c.dead) c.sock.write(frame(1, Buffer.from(JSON.stringify(obj)))); }
function sendBin(c, buf) { if (!c.dead && c.sock.writableLength < 262144) c.sock.write(frame(2, buf)); }

function roster(room) { if (process.env.DBG) console.log('roster', room, rooms.get(room)&&rooms.get(room).size);
  const m = rooms.get(room); if (!m) return;
  const list = [...m.values()].map(c => ({ id: c.id, name: c.name }));
  for (const c of m.values()) sendText(c, { t: 'roster', list });
}
function drop(c, why) {
  if (c.dead) return; c.dead = true; total--;
  try { c.sock.destroy(); } catch (e) {}
  if (c.room) { const m = rooms.get(c.room); if (m) { m.delete(c.id); if (m.size === 0) rooms.delete(c.room); else roster(c.room); } }
}

function onMessage(c, op, data) {
  if (op === 1) {                                   // text: join
    if (c.room) return;
    let j; try { j = JSON.parse(data.toString('utf8')); } catch (e) { stats.bad++; return drop(c); }
    if (!j || j.t !== 'join') { stats.bad++; return drop(c); }
    const room = cleanRoom(j.room); const name = cleanName(j.name);
    if (!room || !name) { sendText(c, { t: 'err', msg: 'bad room or name' }); return drop(c); }
    let m = rooms.get(room);
    if (!m) { if (rooms.size >= MAX_ROOMS) { sendText(c, { t: 'err', msg: 'relay busy' }); return drop(c); } m = new Map(); rooms.set(room, m); }
    if (m.size >= MAX_ROOM) { sendText(c, { t: 'err', msg: 'room full' }); return drop(c); }
    // same name already in the room: the old connection is a stale one, replace it
    for (const o of m.values()) if (o.name.toLowerCase() === name.toLowerCase()) { sendText(o, { t: 'err', msg: 'joined elsewhere' }); drop(o); }
    m = rooms.get(room) || (rooms.set(room, new Map()), rooms.get(room));
    c.room = room; c.name = name; c.id = nextId++; if (nextId > 65000) nextId = 1;
    m.set(c.id, c); stats.joins++;
    sendText(c, { t: 'ack', id: c.id });
    roster(room);
  } else if (op === 2) {                            // binary: audio [02][seq u16][frame]
    if (!c.room || data.length !== 3 + FRAME || data[0] !== 2) { stats.bad++; return; }
    const now = Date.now();
    if (now - c.win > 1000) { c.win = now; c.cnt = 0; }
    if (++c.cnt > MAX_PPS) return;
    stats.audio++;
    const out = Buffer.alloc(5 + FRAME);
    out[0] = 0x82; out.writeUInt16BE(c.id, 1); data.copy(out, 3, 1);   // seq + frame
    for (const o of rooms.get(c.room).values()) if (o !== c) sendBin(o, out);
  }
}

function parse(c) {
  for (;;) {
    const b = c.buf; if (b.length < 2) return;
    const fin = (b[0] & 0x80) !== 0, op = b[0] & 15, masked = (b[1] & 0x80) !== 0; let len = b[1] & 127, off = 2;
    if (len === 126) { if (b.length < 4) return; len = b.readUInt16BE(2); off = 4; }
    else if (len === 127) { if (b.length < 10) return; len = Number(b.readBigUInt64BE(2)); off = 10; }
    if (!masked || len > 4096) { stats.bad++; return drop(c); }
    if (b.length < off + 4 + len) return;
    const mask = b.subarray(off, off + 4); const p = Buffer.from(b.subarray(off + 4, off + 4 + len));
    for (let i = 0; i < p.length; i++) p[i] ^= mask[i & 3];
    c.buf = b.subarray(off + 4 + len); c.last = Date.now();
    if (!fin || op === 0) { stats.bad++; return drop(c); }
    if (op === 8) { try { c.sock.write(frame(8, Buffer.alloc(0))); } catch (e) {} return drop(c); }
    if (op === 9) { if (!c.dead) c.sock.write(frame(10, p)); }
    else if (op === 1 || op === 2) onMessage(c, op, p);
    if (c.dead) return;
  }
}

const server = http.createServer((req, res) => {
  if (req.url === '/health' || req.url === '/') {
    res.writeHead(200, { 'content-type': 'application/json', 'cache-control': 'no-store' });
    res.end(JSON.stringify({ ok: true, name: 'voice-relay', uptime: Math.round((Date.now() - started) / 1000), clients: total, rooms: rooms.size }));
  } else { res.writeHead(404); res.end(); }
});
server.on('upgrade', (req, sock) => {
  const key = req.headers['sec-websocket-key'];
  if (req.url.split('?')[0] !== '/ws' || !key || total >= MAX_CLIENTS) { sock.end('HTTP/1.1 400 Bad Request\r\n\r\n'); return; }
  const acc = crypto.createHash('sha1').update(key + GUID).digest('base64');
  sock.write('HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ' + acc + '\r\n\r\n');
  sock.setNoDelay(true);
  const c = { sock, buf: Buffer.alloc(0), room: null, name: '', id: 0, dead: false, last: Date.now(), win: 0, cnt: 0, joined: Date.now() };
  total++;
  sock.on('data', d => { if (c.dead) return; c.buf = Buffer.concat([c.buf, d]); if (c.buf.length > 16384) return drop(c); parse(c); });
  sock.on('close', () => { if (process.env.DBG) console.log('close', c.name); drop(c); }); sock.on('error', () => drop(c)); sock.on('end', () => drop(c));
  setTimeout(() => { if (!c.room) drop(c); }, 10000);      // must join within 10 s
});
setInterval(() => {                                         // keepalive + dead peers
  const now = Date.now();
  for (const m of rooms.values()) for (const c of [...m.values()]) {
    if (now - c.last > 60000) drop(c); else if (!c.dead) c.sock.write(frame(9, Buffer.alloc(0)));
  }
}, 20000);
server.listen(PORT, '0.0.0.0', () => console.log('voice relay on :' + PORT));
if (process.env.RELAY_STATS) setInterval(() => console.log(JSON.stringify(Object.assign({ clients: total, rooms: rooms.size }, stats))), 60000);
module.exports = { server };
