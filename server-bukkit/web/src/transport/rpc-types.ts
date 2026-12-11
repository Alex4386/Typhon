// The JSON-RPC methods of a session. The server side is remote/.../RpcMethods.java: keep both in step.

export interface SessionInfo {
  session: string;
  invoker: string;
  console: boolean;
  /** "paper", "fabric" or "standalone". */
  host: string;
  version: string;
  /** When the session ends at the latest (epoch ms). */
  expiresAt: number;
}

/** A volcano as the core reports it (Reports.volcanoJson); only the fields the app reads are typed. */
export interface VolcanoSummary {
  name: string;
  world: string;
  mode: string;
  paused: boolean;
  alert: string;
  erupting: boolean;
  location: { x: number; y: number; z: number };
  mainVent: string;
  vents: string[];
  [key: string]: unknown;
}

/** The core's Reply. */
export interface CommandResult {
  ok: boolean;
  lines: string[];
  data: Record<string, unknown>;
}

export type Methods = {
  'session.hello': (params: { proof: string }) => SessionInfo;
  'session.info': () => SessionInfo;
  'volcano.list': () => { volcanoes: VolcanoSummary[] };
  'command.run': (params: { line: string }) => CommandResult;
};

/** Error codes of our own (RpcMethods.java). */
export const RpcError = {
  NOT_HELLO: -32001,
  FORBIDDEN: -32003,
  TIMEOUT: -32004,
} as const;
