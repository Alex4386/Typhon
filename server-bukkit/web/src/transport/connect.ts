// Connect over the WebRTC connection: one data channel per call, carrying the messages of Connect over
// WebSocket (a marker byte, then M metadata, B protobuf, C client end, S end-stream). The server side is
// remote/src/main/java/me/alex4386/typhon/remote/connect/Call.java.
//
// Follows connect-web's src/connect-websocket.ts:
// Copyright 2021-2026 The Connect Authors. Licensed under the Apache License, Version 2.0.
// The helpers from @connectrpc/connect/protocol-connect-websocket are marked private, which is why
// package.json pins @connectrpc/connect to one exact version.
import type { DescMessage, DescMethod, MessageShape } from '@bufbuild/protobuf';
import { Code, ConnectError, createContextValues, type Interceptor, type StreamResponse, type Transport, type UnaryResponse } from '@connectrpc/connect';
import { getAbortSignalReason, runStreamingCall, runUnaryCall } from '@connectrpc/connect/protocol';
import {
  deserializeMessage,
  protocolError,
  queryParamTimeoutMs,
  serializeMessage,
  subprotocolProto,
  validateMetadata,
} from '@connectrpc/connect/protocol-connect-websocket';

/** The metadata key that carries the session key on every call (Services.KEY on the server). */
export const KEY_HEADER = 'typhon-key';

/** A queue of received data channel messages for one reader. */
function queue() {
  const items: (string | Uint8Array)[] = [];
  let ended = false;
  let wake: ((v: IteratorResult<string | Uint8Array>) => void) | undefined;
  return {
    push(item: string | Uint8Array) {
      if (ended) return;
      if (wake) {
        wake({ done: false, value: item });
        wake = undefined;
      } else items.push(item);
    },
    end() {
      ended = true;
      wake?.({ done: true, value: undefined });
    },
    next(): Promise<IteratorResult<string | Uint8Array>> {
      if (items.length > 0) return Promise.resolve({ done: false, value: items.shift()! });
      if (ended) return Promise.resolve({ done: true, value: undefined });
      return new Promise((resolve) => (wake = resolve));
    },
  };
}

/** One call on a new data channel; returns once the server's leading metadata is read. */
async function openCall<I extends DescMessage, O extends DescMessage>(
  pc: RTCPeerConnection,
  method: DescMethod,
  signal: AbortSignal,
  timeoutMs: number | undefined,
  header: Headers,
  input: AsyncIterable<MessageShape<I>>,
): Promise<{ header: Headers; trailer: Headers; message: AsyncIterable<MessageShape<O>> }> {
  validateMetadata(header);
  const options = { useBinaryFormat: true };
  let label = `/${method.parent.typeName}/${method.name}`;
  if (timeoutMs !== undefined) label += `?${queryParamTimeoutMs}=${timeoutMs}`;
  signal.throwIfAborted();
  if (pc.connectionState === 'closed' || pc.connectionState === 'failed') {
    throw new ConnectError('The connection to the server is closed.', Code.Unavailable);
  }
  const channel = pc.createDataChannel(label, { protocol: subprotocolProto });
  channel.binaryType = 'arraybuffer';
  const inbox = queue();
  const close = () => {
    inbox.end();
    if (channel.readyState === 'open' || channel.readyState === 'connecting') channel.close();
  };
  signal.addEventListener('abort', close, { once: true });
  // after S nothing more may be sent
  let serverEnded = false;
  channel.addEventListener('message', (event: MessageEvent) => {
    serverEnded ||= typeof event.data === 'string' && event.data[0] === 'S';
    inbox.push(typeof event.data === 'string' ? event.data : new Uint8Array(event.data as ArrayBuffer));
  });
  const closed = new Promise<void>((resolve) => channel.addEventListener('close', () => {
    inbox.end();
    resolve();
  }));
  await new Promise<void>((resolve, reject) => {
    channel.addEventListener('open', () => resolve(), { once: true });
    signal.addEventListener('abort', () => reject(getAbortSignalReason(signal)), { once: true });
    void closed.then(() => reject(new ConnectError('The data channel closed before it opened.', Code.Unavailable)));
  });

  let sendError: ConnectError | undefined;
  const send = (m: Parameters<typeof serializeMessage>[0], desc: DescMessage) => {
    if (signal.aborted || serverEnded || channel.readyState !== 'open') return;
    const data = serializeMessage(m, desc, options);
    if (typeof data === 'string') channel.send(data);
    else channel.send(data);
  };
  void (async () => {
    try {
      send({ type: 'metadata', value: header }, method.input);
      for await (const m of input) send({ type: 'body', value: m }, method.input);
      send({ type: 'end', value: undefined }, method.input);
    } catch (e) {
      if (serverEnded) return;
      sendError = ConnectError.from(e);
      close();
    }
  })();

  const read = async () => {
    try {
      const r = await inbox.next();
      if (r.done !== true) return deserializeMessage(r.value, method.output, options);
    } catch (e) {
      close();
      throw ConnectError.from(e);
    }
    if (signal.aborted) throw ConnectError.from(getAbortSignalReason(signal), Code.Canceled);
    // a data channel has no close code: closing before S is always an error
    throw sendError ?? new ConnectError('The data channel closed before the end of the call.', Code.Unavailable);
  };

  const first = await read();
  if (first.type !== 'metadata') {
    close();
    throw protocolError('first message is not metadata');
  }
  const trailer = new Headers();
  async function* bodies(): AsyncGenerator<MessageShape<O>> {
    let m = await read();
    while (m.type === 'body') {
      yield m.value as MessageShape<O>;
      m = await read();
    }
    if (m.type !== 'end' || m.value === undefined) {
      close();
      throw protocolError(`unexpected ${m.type === 'metadata' ? 'M' : 'C'} message`);
    }
    close();
    const { error, metadata } = m.value;
    if (error !== undefined) throw error;
    metadata.forEach((value, key) => trailer.append(key, value));
  }
  return { header: first.value, trailer, message: bodies() };
}

async function* once<T>(value: T): AsyncIterable<T> {
  yield value;
}

/**
 * A Connect transport over an open peer connection. Every call carries the session key the server's
 * answer holds.
 */
export function createDataChannelTransport(pc: RTCPeerConnection, key: string, interceptors: Interceptor[] = []): Transport {
  const withKey = (h: HeadersInit | undefined) => {
    const header = new Headers(h);
    header.set(KEY_HEADER, key);
    return header;
  };
  return {
    async unary(method, signal, timeoutMs, header, input, contextValues) {
      return await runUnaryCall({
        interceptors,
        timeoutMs,
        signal,
        req: {
          stream: false,
          service: method.parent,
          method,
          requestMethod: 'DATACHANNEL',
          url: `/${method.parent.typeName}/${method.name}`,
          header: withKey(header),
          contextValues: contextValues ?? createContextValues(),
          message: input,
        },
        next: async (req): Promise<UnaryResponse<typeof method.input, typeof method.output>> => {
          const res = await openCall(pc, method, req.signal, timeoutMs, req.header, once(req.message));
          let message: MessageShape<typeof method.output> | undefined;
          for await (const m of res.message) {
            if (message !== undefined) throw protocolError('more than one message for a unary call', undefined, Code.Unimplemented);
            message = m as MessageShape<typeof method.output>;
          }
          if (message === undefined) throw protocolError('no message for a unary call', undefined, Code.Unimplemented);
          return { stream: false, service: method.parent, method, header: res.header, trailer: res.trailer, message };
        },
      });
    },
    async stream(method, signal, timeoutMs, header, input, contextValues) {
      return await runStreamingCall({
        interceptors,
        timeoutMs,
        signal,
        req: {
          stream: true,
          service: method.parent,
          method,
          requestMethod: 'DATACHANNEL',
          url: `/${method.parent.typeName}/${method.name}`,
          header: withKey(header),
          contextValues: contextValues ?? createContextValues(),
          message: input,
        },
        next: async (req): Promise<StreamResponse<typeof method.input, typeof method.output>> => {
          const res = await openCall(pc, method, req.signal, timeoutMs, req.header, req.message);
          return { stream: true, service: method.parent, method, header: res.header, trailer: res.trailer, message: res.message as AsyncIterable<MessageShape<typeof method.output>> };
        },
      });
    },
  };
}

