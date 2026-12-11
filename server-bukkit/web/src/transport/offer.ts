// One half of the copy-paste handshake: the browser's offer or the server's answer, cut down to what
// the other side cannot rebuild. The same codec as remote/src/main/java/me/alex4386/typhon/remote/Offer.java:
// keep both in step. The shared fixtures are remote/src/test/resources/handshake/fixtures.json.
//
// 1 byte     high nibble: version (1); bit 0: setup passive (else active; answers only);
//            bit 1: ufrag as hex nibbles; bit 2: pwd as hex nibbles; bit 3: an answer
// 1 + n      ufrag: its length in characters, then ASCII, or nibbles with bit 1
// 1 + n      pwd: the same, with bit 2
// 32         the sha-256 DTLS fingerprint
// 16         answers only: the session key
// 7 or 19    to the end, each candidate: 1 byte (bit 0: IPv6; bits 1-2: 0 host, 1 srflx), the
//            address (4 or 16 bytes), the port (2 bytes, big-endian)
//
// Then base64url without padding. No imports: the test runs this file in Node as it is.

export const VERSION = 1;
/** What the page puts before an offer. */
export const COMMAND = '/typhon web ';
/** The longest command the page shows: 16 under the chat's 256 characters. */
export const MAX_COMMAND = 240;
/** Both SDP templates say this. */
export const MAX_MESSAGE_SIZE = 262144;
export const KEY_BYTES = 16;
const MAX_CANDIDATES = 16;
const PASSIVE = 1;
const UFRAG_HEX = 2;
const PWD_HEX = 4;
const ANSWER = 8;

export interface Candidate {
  /** 4 or 16 bytes. */
  address: Uint8Array;
  port: number;
  /** Server reflexive, else host. */
  srflx: boolean;
}

export interface Half {
  answer: boolean;
  /** An answer's a=setup: passive, else active. */
  passive: boolean;
  ufrag: string;
  pwd: string;
  /** 32 bytes of sha-256. */
  fingerprint: Uint8Array;
  /** An answer's session key, else null. */
  key: Uint8Array | null;
  /** The preferred first. */
  candidates: Candidate[];
}

function iceText(s: string, min: number): boolean {
  return s.length >= min && s.length <= 255 && /^[A-Za-z0-9+/]*$/.test(s);
}

function check(h: Half): Half {
  if (!iceText(h.ufrag, 4) || !iceText(h.pwd, 22)) throw new Error('The ICE ufrag or password is not valid.');
  if (h.fingerprint.length !== 32) throw new Error('The fingerprint must be 32 bytes of sha-256.');
  if (h.answer !== (h.key !== null)) throw new Error('An answer, and only an answer, carries the key.');
  if (h.key !== null && h.key.length !== KEY_BYTES) throw new Error(`The key must be ${KEY_BYTES} bytes.`);
  if (!h.answer && h.passive) throw new Error('An offer is actpass.');
  return h;
}

// ---- base64url ----

export function toBase64Url(bytes: Uint8Array): string {
  let s = '';
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

export function fromBase64Url(text: string): Uint8Array {
  if (!/^[A-Za-z0-9_-]*$/.test(text) || text.length % 4 === 1) throw new Error('Not base64url.');
  const b64 = text.replace(/-/g, '+').replace(/_/g, '/') + '='.repeat((4 - (text.length % 4)) % 4);
  return Uint8Array.from(atob(b64), (c) => c.charCodeAt(0));
}

// ---- the compact form ----

const isHex = (s: string) => /^[0-9a-f]*$/.test(s);

function writeText(out: number[], s: string, hex: boolean) {
  out.push(s.length);
  if (!hex) {
    for (let i = 0; i < s.length; i++) out.push(s.charCodeAt(i));
    return;
  }
  for (let i = 0; i < s.length; i += 2) {
    const hi = parseInt(s[i], 16);
    const lo = i + 1 < s.length ? parseInt(s[i + 1], 16) : 0;
    out.push((hi << 4) | lo);
  }
}

export function toBytes(h: Half): Uint8Array {
  const out: number[] = [];
  const uHex = isHex(h.ufrag);
  const pHex = isHex(h.pwd);
  out.push((VERSION << 4) | (h.passive ? PASSIVE : 0) | (uHex ? UFRAG_HEX : 0) | (pHex ? PWD_HEX : 0) | (h.answer ? ANSWER : 0));
  writeText(out, h.ufrag, uHex);
  writeText(out, h.pwd, pHex);
  out.push(...h.fingerprint);
  if (h.key) out.push(...h.key);
  for (const c of h.candidates) {
    out.push((c.address.length === 16 ? 1 : 0) | ((c.srflx ? 1 : 0) << 1));
    out.push(...c.address);
    out.push(c.port >> 8, c.port & 0xff);
  }
  return Uint8Array.from(out);
}

/** The base64url text. */
export function encode(h: Half): string {
  return toBase64Url(toBytes(h));
}

/** Reads the base64url text; throws with what is wrong. */
export function decode(text: string): Half {
  const t = text.trim();
  if (t.length === 0 || t.length > 1024) throw new Error('That is not a reply from /typhon web.');
  let b: Uint8Array;
  try {
    b = fromBase64Url(t);
  } catch {
    throw new Error('That is not a reply from /typhon web (not base64url).');
  }
  let at = 0;
  const u8 = () => {
    if (at >= b.length) throw new Error('The reply is cut short: copy all of it.');
    return b[at++];
  };
  const take = (n: number) => {
    if (at + n > b.length) throw new Error('The reply is cut short: copy all of it.');
    const out = b.slice(at, at + n);
    at += n;
    return out;
  };
  const readText = (hex: boolean) => {
    const n = u8();
    if (!hex) return String.fromCharCode(...take(n));
    const packed = take((n + 1) >> 1);
    let s = '';
    for (let i = 0; i < n; i++) s += ((packed[i >> 1] >> (i % 2 === 0 ? 4 : 0)) & 0xf).toString(16);
    return s;
  };
  const head = u8();
  if (head >> 4 !== VERSION) {
    throw new Error(`The server speaks handshake version ${head >> 4}, this page ${VERSION}: update one of them.`);
  }
  const answer = (head & ANSWER) !== 0;
  const ufrag = readText((head & UFRAG_HEX) !== 0);
  const pwd = readText((head & PWD_HEX) !== 0);
  const fingerprint = take(32);
  const key = answer ? take(KEY_BYTES) : null;
  const candidates: Candidate[] = [];
  while (at < b.length) {
    if (candidates.length >= MAX_CANDIDATES) throw new Error('Too many candidates.');
    const kind = u8();
    if ((kind & ~0b111) !== 0 || kind >> 1 > 1) throw new Error(`Unknown candidate type ${kind}.`);
    const address = take(kind & 1 ? 16 : 4);
    const port = (u8() << 8) | u8();
    if (port < 1) throw new Error('A bad port.');
    candidates.push({ address: mapped(address), port, srflx: kind >> 1 === 1 });
  }
  return check({ answer, passive: (head & PASSIVE) !== 0, ufrag, pwd, fingerprint, key, candidates });
}

// ---- addresses, as Java's InetAddress has them ----

/** An IPv4-mapped IPv6 address as its IPv4 address, as Java reads it. */
function mapped(a: Uint8Array): Uint8Array {
  if (a.length === 16 && a.slice(0, 10).every((x) => x === 0) && a[10] === 0xff && a[11] === 0xff) return a.slice(12);
  return a;
}

/** An IP literal as bytes, or null (an mDNS name, a host name). */
export function parseAddress(text: string): Uint8Array | null {
  const v4 = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(text);
  if (v4) {
    const parts = v4.slice(1).map(Number);
    return parts.every((p) => p <= 255) ? Uint8Array.from(parts) : null;
  }
  if (!text.includes(':') || text.includes('%')) return null;
  let s = text;
  let tail: number[] = [];
  const dotted = /^(.*:)(\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3})$/.exec(s);
  if (dotted) {
    const four = parseAddress(dotted[2]);
    if (!four) return null;
    tail = [(four[0] << 8) | four[1], (four[2] << 8) | four[3]];
    s = dotted[1].endsWith('::') ? dotted[1] : dotted[1].slice(0, -1);
  }
  const halves = s.split('::');
  if (halves.length > 2) return null;
  const group = (g: string) => (g === '' ? [] : g.split(':'));
  const head = group(halves[0]);
  const rest = halves.length === 2 ? group(halves[1]) : [];
  const groups = [...head, ...rest].map((g) => (/^[0-9a-fA-F]{1,4}$/.test(g) ? parseInt(g, 16) : NaN));
  if (groups.some(Number.isNaN)) return null;
  const known = groups.length + tail.length;
  if (halves.length === 1 ? known !== 8 : known > 7) return null;
  const zeros = new Array(8 - known).fill(0);
  const all = [...groups.slice(0, head.length), ...zeros, ...groups.slice(head.length), ...tail];
  const out = new Uint8Array(16);
  all.forEach((g, i) => {
    out[2 * i] = g >> 8;
    out[2 * i + 1] = g & 0xff;
  });
  return mapped(out);
}

/** As Java's getHostAddress: dotted IPv4, or eight hex groups without leading zeros and without "::". */
export function formatAddress(a: Uint8Array): string {
  if (a.length === 4) return Array.from(a).join('.');
  const groups: string[] = [];
  for (let i = 0; i < 16; i += 2) groups.push(((a[i] << 8) | a[i + 1]).toString(16));
  return groups.join(':');
}

// ---- SDP ----

interface Ranked {
  candidate: Candidate;
  priority: number;
}

/** `<foundation> <component> <transport> <priority> <address> <port> typ <type> ...`, or null to drop it. */
function parseCandidate(text: string): Ranked | null {
  const t = text.trim().split(/\s+/);
  if (t.length < 8 || t[1] !== '1' || t[2].toLowerCase() !== 'udp' || t[6] !== 'typ') return null;
  const srflx = t[7] === 'srflx';
  if (!srflx && t[7] !== 'host') return null;
  const address = parseAddress(t[4]);
  if (!address || !/^\d+$/.test(t[5]) || !/^\d+$/.test(t[3])) return null;
  const port = Number(t[5]);
  if (port < 1 || port > 65535) return null;
  return { candidate: { address, port, srflx }, priority: Number(t[3]) };
}

function hexBytes(text: string): Uint8Array {
  const parts = text.split(':');
  if (parts.some((p) => !/^[0-9a-fA-F]{2}$/.test(p))) throw new Error('A bad fingerprint.');
  return Uint8Array.from(parts.map((p) => parseInt(p, 16)));
}

/**
 * Reads a full SDP: this page's offer, or (in tests) libdatachannel's answer. Only UDP host and srflx
 * candidates with an IP address are kept, the highest priority first; mDNS names (`.local`) and TCP and
 * relay candidates are dropped.
 */
export function fromSdp(sdp: string, key: Uint8Array | null): Half {
  const answer = key !== null;
  let ufrag: string | null = null;
  let pwd: string | null = null;
  let fp: string | null = null;
  let setup: string | null = null;
  let mid: string | null = null;
  const ranked: Ranked[] = [];
  const seen = new Set<string>();
  for (const raw of sdp.split(/\r?\n/)) {
    const line = raw.trim();
    if (line.startsWith('a=ice-ufrag:') && ufrag === null) ufrag = line.slice(12);
    else if (line.startsWith('a=ice-pwd:') && pwd === null) pwd = line.slice(10);
    else if (line.startsWith('a=fingerprint:') && fp === null) fp = line.slice(14);
    else if (line.startsWith('a=setup:') && setup === null) setup = line.slice(8);
    else if (line.startsWith('a=mid:') && mid === null) mid = line.slice(6);
    else if (line.startsWith('a=candidate:')) {
      const c = parseCandidate(line.slice(12));
      if (!c) continue;
      const id = `${Array.from(c.candidate.address).join('.')}/${c.candidate.port}/${c.candidate.srflx}`;
      if (seen.has(id)) continue;
      seen.add(id);
      ranked.push(c);
    }
  }
  if (ufrag === null || pwd === null || fp === null) throw new Error('The SDP has no ICE credentials or fingerprint.');
  if (mid !== '0') throw new Error("The SDP's data channel is not mid 0.");
  const f = fp.trim().split(/\s+/);
  if (f.length !== 2 || f[0].toLowerCase() !== 'sha-256') throw new Error(`Only sha-256 fingerprints are understood, not ${f[0]}.`);
  let passive = false;
  if (answer) {
    if (setup === 'passive') passive = true;
    else if (setup !== 'active') throw new Error(`An answer's setup must be active or passive, not ${setup}.`);
  } else if (setup !== 'actpass') throw new Error(`An offer's setup must be actpass, not ${setup}.`);
  // the highest priority first (a stable sort: equal ones keep the order of the SDP)
  ranked.sort((a, b) => b.priority - a.priority);
  return check({ answer, passive, ufrag, pwd, fingerprint: hexBytes(f[1]), key, candidates: ranked.map((r) => r.candidate) });
}

/** One type preference for all, the order as the local preference: the priorities keep the order of the list. */
function priority(index: number): number {
  return 126 * 2 ** 24 + (65535 - index) * 256 + 255;
}

/** The full SDP this half stands for, from the fixed template (the same as Offer.toSdp). */
export function toSdp(h: Half): string {
  const lines = [
    'v=0',
    'o=- 0 0 IN IP4 0.0.0.0',
    's=-',
    't=0 0',
    'a=group:BUNDLE 0',
    'a=msid-semantic: WMS',
    'm=application 9 UDP/DTLS/SCTP webrtc-datachannel',
    'c=IN IP4 0.0.0.0',
    'a=mid:0',
    `a=ice-ufrag:${h.ufrag}`,
    `a=ice-pwd:${h.pwd}`,
    `a=fingerprint:sha-256 ${Array.from(h.fingerprint, (b) => b.toString(16).toUpperCase().padStart(2, '0')).join(':')}`,
    `a=setup:${!h.answer ? 'actpass' : h.passive ? 'passive' : 'active'}`,
    'a=sctp-port:5000',
    `a=max-message-size:${MAX_MESSAGE_SIZE}`,
  ];
  h.candidates.forEach((c, i) => {
    const v6 = c.address.length === 16;
    let line = `a=candidate:${i + 1} 1 udp ${priority(i)} ${formatAddress(c.address)} ${c.port} typ ${c.srflx ? 'srflx' : 'host'}`;
    if (c.srflx) line += v6 ? ' raddr :: rport 0' : ' raddr 0.0.0.0 rport 0';
    lines.push(line);
  });
  lines.push('a=end-of-candidates');
  return lines.join('\r\n') + '\r\n';
}

/**
 * An offer whose command fits in MAX_COMMAND: the least preferred candidates go until it does, but the
 * last one of an address family goes only when the other family is down to one too. Browsers rank IPv6
 * above IPv4, and an IPv4-only server needs the IPv4 one. The same as Offer.fit.
 */
export function fit(h: Half): Half {
  let o = h;
  while (COMMAND.length + encode(o).length > MAX_COMMAND && o.candidates.length > 0) {
    const list = o.candidates;
    const v6 = (c: Candidate) => c.address.length === 16;
    let drop = list.length - 1;
    for (let i = list.length - 1; i >= 0; i--) {
      if (list.filter((c) => v6(c) === v6(list[i])).length > 1) {
        drop = i;
        break;
      }
    }
    o = { ...o, candidates: list.filter((_, i) => i !== drop) };
  }
  return o;
}
