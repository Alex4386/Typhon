// JSON-RPC 2.0 over the `rpc` data channel: one message per data channel message (json-rpc-2.0 here,
// LSP4J on the server).
import { JSONRPCClient, type TypedJSONRPCClient } from 'json-rpc-2.0';
import { mac, type Link } from './link';
import type { Connection } from './rtc';
import type { Methods, SessionInfo } from './rpc-types';

export type RpcClient = TypedJSONRPCClient<Methods>;

export interface Session {
  client: RpcClient;
  info: SessionInfo;
  close: () => void;
}

/** Binds a client to the connection and says hello with the link's proof. */
export async function openSession(link: Link, conn: Connection, onClose: () => void): Promise<Session> {
  const { pc, rpc } = conn;
  const client: RpcClient = new JSONRPCClient((request) => {
    if (rpc.readyState !== 'open') throw new Error('The connection is closed.');
    rpc.send(JSON.stringify(request));
  });
  rpc.onmessage = (event) => {
    try {
      client.receive(JSON.parse(event.data as string));
    } catch {
      // not a response: ignored
    }
  };
  let closed = false;
  const close = () => {
    if (closed) return;
    closed = true;
    client.rejectAllPendingRequests('The connection is closed.');
    rpc.close();
    pc.close();
    onClose();
  };
  rpc.onclose = close;
  pc.onconnectionstatechange = () => {
    if (pc.connectionState === 'failed' || pc.connectionState === 'closed') close();
  };

  const info = await client.request('session.hello', { proof: await mac(link, 'hello', '') });
  return { client, info, close };
}
