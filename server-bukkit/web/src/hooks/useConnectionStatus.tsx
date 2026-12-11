import { createContext, useCallback, useContext, useRef, useState } from 'react';
import { createClient, type Client } from '@connectrpc/connect';
import { complete, type Pending } from '@/transport/rtc';
import { createDataChannelTransport } from '@/transport/connect';
import { SessionService, type InfoResponse } from '@/gen/typhon/remote/v1/session_pb';
import { VolcanoService, type Volcano } from '@/gen/typhon/remote/v1/volcano_pb';
import { CommandService } from '@/gen/typhon/remote/v1/command_pb';

export type ConnectionPhase = 'idle' | 'connecting' | 'open' | 'closed' | 'error';

/** The clients of the server's services (proto/typhon/remote/v1). */
export interface Clients {
  session: Client<typeof SessionService>;
  volcanoes: Client<typeof VolcanoService>;
  commands: Client<typeof CommandService>;
}

interface Session {
  clients: Clients;
  info: InfoResponse;
  close: () => void;
}

interface ConnectionState {
  phase: ConnectionPhase;
  online: boolean;
  session: InfoResponse | null;
  clients: Clients | null;
  volcanoes: Volcano[];
  error: string;
  /** Opens the session with the reply the server gave for the pending offer. */
  connect: (pending: Pending, reply: string) => Promise<void>;
  refresh: () => Promise<void>;
  disconnect: () => void;
}

const ConnectionContext = createContext<ConnectionState>({
  phase: 'idle',
  online: false,
  session: null,
  clients: null,
  volcanoes: [],
  error: '',
  connect: async () => {},
  refresh: async () => {},
  disconnect: () => {},
});

export function ConnectionProvider({ children }: { children: React.ReactNode }) {
  const [phase, setPhase] = useState<ConnectionPhase>('idle');
  const [session, setSession] = useState<Session | null>(null);
  const [volcanoes, setVolcanoes] = useState<Volcano[]>([]);
  const [error, setError] = useState('');
  const current = useRef<Session | null>(null);

  const refresh = useCallback(async () => {
    const s = current.current;
    if (!s) return;
    try {
      const list = await s.clients.volcanoes.list({});
      setVolcanoes(list.volcanoes);
      setError('');
    } catch (e) {
      setError((e as Error).message);
    }
  }, []);

  const connect = useCallback(async (pending: Pending, reply: string) => {
    current.current?.close();
    setPhase('connecting');
    setError('');
    try {
      const conn = await complete(pending, reply);
      const transport = createDataChannelTransport(conn.pc, conn.key);
      const clients: Clients = {
        session: createClient(SessionService, transport),
        volcanoes: createClient(VolcanoService, transport),
        commands: createClient(CommandService, transport),
      };
      const info = await clients.session.info({});
      let closed = false;
      const s: Session = {
        clients,
        info,
        close: () => {
          if (closed) return;
          closed = true;
          conn.channel.close();
          conn.pc.close();
          if (current.current === s) {
            current.current = null;
            setSession(null);
            setPhase('closed');
          }
        },
      };
      conn.channel.addEventListener('close', s.close);
      conn.pc.addEventListener('connectionstatechange', () => {
        if (conn.pc.connectionState === 'failed' || conn.pc.connectionState === 'closed') s.close();
      });
      current.current = s;
      setSession(s);
      setPhase('open');
      await refresh();
    } catch (e) {
      pending.pc.close();
      setPhase('error');
      setError((e as Error).message);
      throw e;
    }
  }, [refresh]);

  const disconnect = useCallback(() => {
    current.current?.close();
  }, []);

  return (
    <ConnectionContext.Provider
      value={{
        phase,
        online: phase === 'open',
        session: session?.info ?? null,
        clients: session?.clients ?? null,
        volcanoes,
        error,
        connect,
        refresh,
        disconnect,
      }}
    >
      {children}
    </ConnectionContext.Provider>
  );
}

export function useConnectionStatus() {
  return useContext(ConnectionContext);
}
