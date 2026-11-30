// Minimal ADB over WebUSB, just enough to install an app on a Portal from a web page:
// connect, authenticate (RSA key kept in this browser), run shell commands, streamed install.
// Protocol reference: https://android.googlesource.com/platform/packages/modules/adb/+/HEAD/protocol.txt

const A_CNXN = 0x4e584e43, A_AUTH = 0x48545541, A_OPEN = 0x4e45504f,
      A_OKAY = 0x59414b4f, A_CLSE = 0x45534c43, A_WRTE = 0x45545257;
const AUTH_TOKEN = 1, AUTH_SIGNATURE = 2, AUTH_RSAPUBLICKEY = 3;
const VERSION = 0x01000001, MAX_DATA = 256 * 1024;
const enc = new TextEncoder(), dec = new TextDecoder();

export const ADB_FILTER = { classCode: 0xff, subclassCode: 0x42, protocolCode: 0x01 };
export const usbSupported = () => !!(navigator.usb && navigator.usb.requestDevice);

export class AdbError extends Error {
  constructor(code, message) { super(message); this.code = code; }
}

// ---------- RSA key (ADB's custom public key format, raw PKCS#1 v1.5 signature of the token) ----------

const KEY_STORE = 'photoframe-adb-key';
const b64uToBig = s => {
  const bin = atob(s.replace(/-/g, '+').replace(/_/g, '/'));
  let hex = '';
  for (let i = 0; i < bin.length; i++) hex += bin.charCodeAt(i).toString(16).padStart(2, '0');
  return BigInt('0x' + hex);
};
const bigToBytes = (n, len) => {
  const out = new Uint8Array(len);
  for (let i = len - 1; i >= 0; i--) { out[i] = Number(n & 0xffn); n >>= 8n; }
  return out;
};
const bytesToBig = b => {
  let hex = '';
  for (const x of b) hex += x.toString(16).padStart(2, '0');
  return BigInt('0x' + (hex || '0'));
};
const modPow = (b, e, m) => {
  let r = 1n; b %= m;
  while (e > 0n) { if (e & 1n) r = (r * b) % m; b = (b * b) % m; e >>= 1n; }
  return r;
};
const mod = (a, m) => ((a % m) + m) % m;
// DigestInfo prefix for SHA-1: ADB signs the 20-byte token as if it were a SHA-1 digest.
const SHA1_PREFIX = [0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14];

export class AdbKey {
  static async load() {
    let jwk = null;
    try { jwk = JSON.parse(localStorage.getItem(KEY_STORE) || 'null'); } catch (e) { jwk = null; }
    if (!jwk || !jwk.d) {
      const pair = await crypto.subtle.generateKey(
        { name: 'RSASSA-PKCS1-v1_5', modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: 'SHA-1' },
        true, ['sign', 'verify']);
      jwk = await crypto.subtle.exportKey('jwk', pair.privateKey);
      try { localStorage.setItem(KEY_STORE, JSON.stringify(jwk)); } catch (e) { /* new key next time */ }
    }
    return new AdbKey(jwk);
  }

  constructor(jwk) {
    this.n = b64uToBig(jwk.n); this.e = b64uToBig(jwk.e);
    this.p = b64uToBig(jwk.p); this.q = b64uToBig(jwk.q);
    this.dp = b64uToBig(jwk.dp); this.dq = b64uToBig(jwk.dq); this.qi = b64uToBig(jwk.qi);
    this.size = 256;
  }

  sign(token) {
    const k = this.size, t = SHA1_PREFIX.length + token.length;
    const em = new Uint8Array(k);
    em[0] = 0; em[1] = 1;
    em.fill(0xff, 2, k - t - 1);
    em[k - t - 1] = 0;
    em.set(SHA1_PREFIX, k - t);
    em.set(token, k - token.length);
    const m = bytesToBig(em);
    const m1 = modPow(m % this.p, this.dp, this.p);
    const m2 = modPow(m % this.q, this.dq, this.q);
    const h = mod(this.qi * (m1 - m2), this.p);
    return bigToBytes(m2 + h * this.q, k);
  }

  publicKey(name) {
    const words = 64, buf = new ArrayBuffer(4 + 4 + words * 4 * 2 + 4), v = new DataView(buf);
    const M32 = 0xffffffffn, B32 = 1n << 32n;
    const n0 = this.n & M32;
    let inv = n0;                                  // Newton iteration for n0^-1 mod 2^32
    for (let i = 0; i < 5; i++) inv = (inv * (2n - n0 * inv)) & M32;
    const n0inv = mod(B32 - inv, B32);
    const rr = (1n << 4096n) % this.n;
    v.setUint32(0, words, true);
    v.setUint32(4, Number(n0inv), true);
    for (let i = 0; i < words; i++) {
      v.setUint32(8 + i * 4, Number((this.n >> BigInt(32 * i)) & M32), true);
      v.setUint32(8 + words * 4 + i * 4, Number((rr >> BigInt(32 * i)) & M32), true);
    }
    v.setUint32(8 + words * 8, Number(this.e), true);
    let bin = '';
    for (const x of new Uint8Array(buf)) bin += String.fromCharCode(x);
    return enc.encode(btoa(bin) + ' ' + name + '\0');
  }
}

// ---------- transport ----------

export class Adb {
  static async request() {
    return navigator.usb.requestDevice({ filters: [ADB_FILTER] });
  }

  constructor(device) {
    this.device = device;
    this.streams = new Map();
    this.nextId = 1;
    this.maxData = 4096;
    this.banner = '';
    this.props = {};
    this.closed = false;
    this.sendQueue = Promise.resolve();
  }

  async open() {
    const d = this.device;
    await d.open();
    if (!d.configuration) await d.selectConfiguration(1);
    let found = null;
    for (const iface of d.configuration.interfaces) {
      for (const alt of iface.alternates) {
        if (alt.interfaceClass === 0xff && alt.interfaceSubclass === 0x42 && alt.interfaceProtocol === 0x01) {
          found = { iface, alt };
        }
      }
    }
    if (!found) throw new AdbError('no-adb', 'This USB device has no ADB connection.');
    try {
      await d.claimInterface(found.iface.interfaceNumber);
    } catch (e) {
      throw new AdbError('busy', 'Another program on this computer is using the Portal\'s USB connection.');
    }
    if (found.alt.alternateSetting !== 0) {
      await d.selectAlternateInterface(found.iface.interfaceNumber, found.alt.alternateSetting);
    }
    this.ifaceNumber = found.iface.interfaceNumber;
    for (const ep of found.alt.endpoints) {
      if (ep.type !== 'bulk') continue;
      if (ep.direction === 'in') this.epIn = ep.endpointNumber; else this.epOut = ep.endpointNumber;
    }
  }

  /** Messages are a header transfer plus a data transfer, so sends must not interleave. */
  send(cmd, arg0, arg1, data) {
    const run = this.sendQueue.then(() => this.sendNow(cmd, arg0, arg1, data));
    this.sendQueue = run.catch(() => {});
    return run;
  }

  async sendNow(cmd, arg0, arg1, data) {
    data = data || new Uint8Array(0);
    const h = new DataView(new ArrayBuffer(24));
    let sum = 0;
    for (const x of data) sum = (sum + x) >>> 0;
    h.setUint32(0, cmd, true); h.setUint32(4, arg0, true); h.setUint32(8, arg1, true);
    h.setUint32(12, data.length, true); h.setUint32(16, sum, true); h.setUint32(20, (cmd ^ 0xffffffff) >>> 0, true);
    await this.device.transferOut(this.epOut, h.buffer);
    if (data.length) await this.device.transferOut(this.epOut, data);
  }

  async read() {
    let r;
    do { r = await this.device.transferIn(this.epIn, 24); } while (r.data && r.data.byteLength === 0);
    const v = r.data;
    if (!v || v.byteLength < 24) throw new AdbError('protocol', 'Unexpected reply from the Portal.');
    const msg = { cmd: v.getUint32(0, true), arg0: v.getUint32(4, true), arg1: v.getUint32(8, true) };
    const len = v.getUint32(12, true);
    const data = new Uint8Array(len);
    let got = 0;
    while (got < len) {
      const p = await this.device.transferIn(this.epIn, len - got);
      const chunk = new Uint8Array(p.data.buffer, p.data.byteOffset, p.data.byteLength);
      data.set(chunk, got);
      got += chunk.length;
    }
    msg.data = data;
    return msg;
  }

  /** Connects and authenticates. onAllowPrompt() runs when the Portal shows "Allow USB debugging?". */
  async connect(key, onAllowPrompt) {
    await this.send(A_CNXN, VERSION, MAX_DATA, enc.encode('host::\0'));
    let tokens = 0;
    for (;;) {
      const m = await this.read();
      if (m.cmd === A_CNXN) {
        this.maxData = Math.min(m.arg1 || 4096, MAX_DATA);
        this.banner = dec.decode(m.data);
        for (const part of this.banner.replace(/^device::/, '').split(';')) {
          const i = part.indexOf('=');
          if (i > 0) this.props[part.slice(0, i)] = part.slice(i + 1).replace(/\0/g, '');
        }
        break;
      }
      if (m.cmd === A_AUTH && m.arg0 === AUTH_TOKEN) {
        tokens++;
        if (tokens === 2) {
          await this.send(A_AUTH, AUTH_RSAPUBLICKEY, 0, key.publicKey('PhotoFrameInstaller@web'));
          if (onAllowPrompt) onAllowPrompt();
        } else {
          await this.send(A_AUTH, AUTH_SIGNATURE, 0, key.sign(m.data));
        }
      }
    }
    this.pump();
  }

  async pump() {
    try {
      while (!this.closed) {
        const m = await this.read();
        const s = this.streams.get(m.arg1);
        if (!s) continue;
        if (m.cmd === A_OKAY) {
          s.remote = m.arg0;
          const w = s.waiters.shift();
          if (w) w.resolve();
        } else if (m.cmd === A_WRTE) {
          s.chunks.push(m.data);
          await this.send(A_OKAY, s.local, s.remote);
        } else if (m.cmd === A_CLSE) {
          this.finish(s, s.remote ? null : new AdbError('refused', 'The Portal refused the request.'));
          if (s.remote) await this.send(A_CLSE, s.local, s.remote).catch(() => {});
        }
      }
    } catch (e) {
      for (const s of this.streams.values()) this.finish(s, new AdbError('lost', 'The connection to the Portal was lost.'));
    }
  }

  finish(s, err) {
    if (s.done) return;
    s.done = true;
    this.streams.delete(s.local);
    for (const w of s.waiters.splice(0)) err ? w.reject(err) : w.reject(new AdbError('closed', 'Stream closed.'));
    s.resolveClosed();
  }

  waitOkay(s) {
    return new Promise((resolve, reject) => s.waiters.push({ resolve, reject }));
  }

  async openStream(service) {
    const s = { local: this.nextId++, remote: 0, chunks: [], waiters: [], done: false };
    s.closed = new Promise(r => { s.resolveClosed = r; });
    this.streams.set(s.local, s);
    const ready = this.waitOkay(s);
    await this.send(A_OPEN, s.local, 0, enc.encode(service + '\0'));
    await ready;
    return s;
  }

  async write(s, bytes, onProgress) {
    for (let off = 0; off < bytes.length; off += this.maxData) {
      const chunk = bytes.subarray(off, Math.min(off + this.maxData, bytes.length));
      const ok = this.waitOkay(s);
      await this.send(A_WRTE, s.local, s.remote, chunk);
      await ok;
      if (onProgress) onProgress(Math.min(off + chunk.length, bytes.length), bytes.length);
    }
  }

  async output(s) {
    await s.closed;
    let len = 0;
    for (const c of s.chunks) len += c.length;
    const all = new Uint8Array(len);
    let off = 0;
    for (const c of s.chunks) { all.set(c, off); off += c.length; }
    return dec.decode(all);
  }

  async shell(command) {
    return this.output(await this.openStream('shell:' + command));
  }

  /** Streamed install (Android 7+). Returns the package manager's output, "Success" when it worked. */
  async install(apk, options, onProgress) {
    const s = await this.openStream('exec:cmd package install ' + options + ' -S ' + apk.length);
    await this.write(s, apk, onProgress);
    return (await this.output(s)).trim();
  }

  async close() {
    this.closed = true;
    try { await this.device.releaseInterface(this.ifaceNumber); } catch (e) { /* ignore */ }
    try { await this.device.close(); } catch (e) { /* ignore */ }
  }
}
