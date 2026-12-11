import { createContext, useCallback, useContext, useRef, useState } from 'react';
import type { Link } from '@/transport/link';
import { connect as connectRtc } from '@/transport/rtc';
import { openSession, type RpcClient, type Session } from '@/transport/rpc';
import type { SessionInfo, VolcanoSummary } from '@/transport/rpc-types';

export type ConnectionPhase = 'idle' | 'connecting' | 'open' | 'closed' | 'error';

interface ConnectionState {
  phase: ConnectionPhase;
  online: boolean;
  session: SessionInfo | null;
  client: RpcClient | null;
  volcanoes: VolcanoSummary[];
  error: string;
  /** Opens the session a link stands for; each link works once. */
  connect: (link: Link, log: (line: string) => void) => Promise<void>;
  refresh: () => Promise<void>;
  disconnect: () => void;
}

const ConnectionContext = createContext<ConnectionState>({
  phase: 'idle',
  online: false,
  session: null,
  client: null,
  volcanoes: [],
  error: '',
  connect: async () => {},
  refresh: async () => {},
  disconnect: () => {},
});

export function ConnectionProvider({ children }: { children: React.ReactNode }) {
  const [phase, setPhase] = useState<ConnectionPhase>('idle');
  const [session, setSession] = useState<Session | null>(null);
  const [volcanoes, setVolcanoes] = useState<VolcanoSummary[]>([]);
  const [error, setError] = useState('');
  const current = useRef<Session | null>(null);

  const refresh = useCallback(async () => {
    const s = current.current;
    if (!s) return;
    try {
      const list = await s.client.request('volcano.list');
      setVolcanoes(list.volcanoes);
      setError('');
    } catch (e) {
      setError((e as Error).message);
    }
  }, []);

  const connect = useCallback(async (link: Link, log: (line: string) => void) => {
    current.current?.close();
    setPhase('connecting');
    setError('');
    try {
      const conn = await connectRtc(link, log);
      log('Saying hello...');
      let opened: Session | null = null;
      const s = await openSession(link, conn, () => {
        if (opened !== null && current.current === opened) {
          current.current = null;
          setSession(null);
          setPhase('closed');
        }
      });
      opened = s;
      current.current = s;
      setSession(s);
      setPhase('open');
      log(`Connected to Typhon ${s.info.version} on ${s.info.host} as ${s.info.invoker}.`);
      await refresh();
    } catch (e) {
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
        client: session?.client ?? null,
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
