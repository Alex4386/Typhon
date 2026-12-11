// The browser's end of the WebRTC connection: it makes the offer, the server answers through the mailbox.
import { awaitAnswer, putOffer, type Link } from './link';

const ICE_SERVERS: RTCIceServer[] = [
  { urls: 'stun:stun.l.google.com:19302' },
  { urls: 'stun:stun.cloudflare.com:3478' },
];

/** The label of the JSON-RPC data channel (RemoteSession.RPC_CHANNEL on the server). */
export const RPC_CHANNEL = 'rpc';

export interface Connection {
  pc: RTCPeerConnection;
  rpc: RTCDataChannel;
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

function opened(channel: RTCDataChannel, timeoutMs: number): Promise<void> {
  if (channel.readyState === 'open') return Promise.resolve();
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('The connection did not open. Both networks may block it.')), timeoutMs);
    channel.addEventListener('open', () => {
      clearTimeout(timer);
      resolve();
    });
    channel.addEventListener('close', () => {
      clearTimeout(timer);
      reject(new Error('The server closed the connection.'));
    });
  });
}

/** Opens the connection the link stands for: offer, answer, and the open `rpc` channel. */
export async function connect(link: Link, log: (line: string) => void): Promise<Connection> {
  const pc = new RTCPeerConnection({ iceServers: ICE_SERVERS });
  try {
    const rpc = pc.createDataChannel(RPC_CHANNEL);
    await pc.setLocalDescription(await pc.createOffer());
    log('Gathering network candidates...');
    await gathered(pc, 5000);

    log('Sending the offer to the server...');
    await putOffer(link, pc.localDescription!.sdp);
    log('Waiting for the server to answer...');
    const answer = await awaitAnswer(link, 60_000);
    await pc.setRemoteDescription({ type: 'answer', sdp: answer });

    log('Opening the connection...');
    await opened(rpc, 20_000);
    return { pc, rpc };
  } catch (e) {
    pc.close();
    throw e;
  }
}
