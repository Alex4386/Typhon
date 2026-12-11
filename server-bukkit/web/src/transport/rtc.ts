// The browser's end of the WebRTC connection. The page makes the offer and shows it as a command; the
// user runs it in the game or the console and pastes the server's reply back here. There is no
// relay: if the two cannot reach each other directly, there is no connection.
import { COMMAND, decode, encode, fit, fromSdp, toBase64Url, toSdp, KEY_BYTES, type Half } from './offer';

const ICE_SERVERS: RTCIceServer[] = [
  { urls: 'stun:stun.l.google.com:19302' },
  { urls: 'stun:stun.cloudflare.com:3478' },
];

/** The page's own channel: it opens with the connection and keeps it, the calls have channels of their own. */
export const PAGE_CHANNEL = 'typhon';
/** How long the page gathers candidates at most. */
const GATHER_MS = 5000;

/** An offer shown as a command, waiting for its reply. */
export interface Pending {
  pc: RTCPeerConnection;
  channel: RTCDataChannel;
  /** `/typhon web <offer>`, at most MAX_COMMAND characters. */
  command: string;
  /** Set when the offer holds no address: it can then only reach a server on the same network. */
  warning: string;
}

export interface Connection {
  pc: RTCPeerConnection;
  channel: RTCDataChannel;
  /** The session key, as every call sends it. */
  key: string;
}

/** Resolves when ICE gathering is complete, or after `timeoutMs` with what has been gathered. */
function gathered(pc: RTCPeerConnection, timeoutMs: number): Promise<void> {
  if (pc.iceGatheringState === 'complete') return Promise.resolve();
  return new Promise((resolve) => {
    const done = () => {
      pc.removeEventListener('icegatheringstatechange', check);
      resolve();
    };
    const check = () => {
      if (pc.iceGatheringState === 'complete') done();
    };
    pc.addEventListener('icegatheringstatechange', check);
    setTimeout(done, timeoutMs);
  });
}

/** Makes an offer with every candidate gathered, as the command to run. */
export async function prepare(): Promise<Pending> {
  const pc = new RTCPeerConnection({ iceServers: ICE_SERVERS });
  try {
    const channel = pc.createDataChannel(PAGE_CHANNEL);
    await pc.setLocalDescription(await pc.createOffer());
    await gathered(pc, GATHER_MS);
    const offer = fit(fromSdp(pc.localDescription!.sdp, null));
    // browsers hide their LAN addresses (mDNS names), so without STUN the offer holds none; a server on
    // the same network still answers with its own, and learns the browser's from its checks
    const warning =
      offer.candidates.length === 0
        ? 'This browser found no public address (no STUN server answered). It can only reach a server on the same network.'
        : '';
    return { pc, channel, command: COMMAND + encode(offer), warning };
  } catch (e) {
    pc.close();
    throw e;
  }
}

function opened(channel: RTCDataChannel, pc: RTCPeerConnection, timeoutMs: number): Promise<void> {
  if (channel.readyState === 'open') return Promise.resolve();
  return new Promise((resolve, reject) => {
    const fail = (why: string) => {
      clearTimeout(timer);
      reject(new Error(why));
    };
    const timer = setTimeout(() => fail('The connection did not open: the networks of this browser and the server may block it.'), timeoutMs);
    channel.addEventListener('open', () => {
      clearTimeout(timer);
      resolve();
    });
    channel.addEventListener('close', () => fail('The server closed the connection.'));
    pc.addEventListener('connectionstatechange', () => {
      if (pc.connectionState === 'failed') fail('The connection failed: the networks of this browser and the server may block it.');
    });
  });
}

/** Takes the pasted reply and opens the connection. */
export async function complete(p: Pending, reply: string): Promise<Connection> {
  const answer = decode(reply.trim().replace(/^\/typhon web\s+/, ''));
  if (!answer.answer) throw new Error('That is the command for the server, not its reply.');
  await p.pc.setRemoteDescription({ type: 'answer', sdp: toSdp(answer) });
  await opened(p.channel, p.pc, 20_000);
  return { pc: p.pc, channel: p.channel, key: toBase64Url(answer.key!) };
}

/**
 * Checks once that this browser makes the offer the template expects and takes a rebuilt answer, so
 * that a browser that changed its SDP fails here, not after the user ran the command.
 */
export async function selfCheck(): Promise<void> {
  const pc = new RTCPeerConnection();
  try {
    pc.createDataChannel(PAGE_CHANNEL);
    await pc.setLocalDescription(await pc.createOffer());
    // no candidates yet: this reads only the fixed fields, and fails if mid is not 0
    fromSdp(pc.localDescription!.sdp, null);
    const random = (n: number) => crypto.getRandomValues(new Uint8Array(n));
    const test: Half = {
      answer: true,
      passive: false,
      ufrag: 'abcd',
      pwd: 'abcdefghijklmnopqrstuv',
      fingerprint: random(32),
      key: random(KEY_BYTES),
      candidates: [{ address: Uint8Array.from([192, 0, 2, 1]), port: 9, srflx: false }],
    };
    await pc.setRemoteDescription({ type: 'answer', sdp: toSdp(test) });
  } finally {
    pc.close();
  }
}
