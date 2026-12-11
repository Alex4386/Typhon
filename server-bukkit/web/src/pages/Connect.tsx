import { useCallback, useEffect, useRef, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { Loader2 } from 'lucide-react';
import { readLink } from '@/transport/link';
import { useConnectionStatus } from '@/hooks/useConnectionStatus';
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card';
import { VolcanoIcon } from '@/components/icons/VolcanoIcon';

/**
 * Opens the session of a link from /typhon web. There is nothing to type: the link is the only way in,
 * and it works once.
 */
export default function Connect() {
  const [searchParams] = useSearchParams();
  const navigate = useNavigate();
  const { phase, error, connect } = useConnectionStatus();
  const [logs, setLogs] = useState<string[]>([]);
  const logRef = useRef<HTMLDivElement>(null);
  const attempted = useRef(false);
  const link = readLink(searchParams);

  const log = useCallback((msg: string) => {
    const ts = new Date().toLocaleTimeString();
    setLogs((prev) => [...prev, `[${ts}] ${msg}`]);
  }, []);

  useEffect(() => {
    if (logRef.current) logRef.current.scrollTop = logRef.current.scrollHeight;
  }, [logs]);

  useEffect(() => {
    if (!link || attempted.current) return;
    attempted.current = true;
    // the link is spent once used: keep its secret out of the history
    window.history.replaceState(null, '', `${window.location.pathname}#/connect`);
    connect(link, log)
      .then(() => navigate('/', { replace: true }))
      .catch((e) => log(`Failed: ${(e as Error).message}`));
  }, [link, connect, log, navigate]);

  const connecting = phase === 'connecting' || (link !== null && phase === 'idle');

  return (
    <div className="flex min-h-screen flex-col items-center justify-center gap-6 bg-muted p-6 md:p-10">
      <div className="flex w-full max-w-sm flex-col gap-6">
        <div className="flex items-center gap-2 self-center">
          <div className="flex size-8 items-center justify-center rounded-md bg-primary text-primary-foreground">
            <VolcanoIcon className="size-5" />
          </div>
          <span className="text-xl font-bold tracking-wide">Typhon</span>
        </div>

        <Card>
          <CardHeader className="text-center">
            <CardTitle className="text-xl">Connect to a server</CardTitle>
            <CardDescription>
              Run <code className="rounded bg-muted px-1 text-xs">/typhon web</code> in the game or the server
              console and open the link it gives. Each link works once.
            </CardDescription>
          </CardHeader>
          <CardContent>
            {connecting ? (
              <div className="flex flex-col items-center gap-3 py-6">
                <Loader2 className="size-6 animate-spin text-muted-foreground" />
                <p className="text-sm text-muted-foreground">Connecting...</p>
              </div>
            ) : phase === 'error' ? (
              <div className="rounded-lg border border-destructive bg-destructive/10 p-3 text-sm text-destructive">
                {error} Run /typhon web again for a new link.
              </div>
            ) : phase === 'closed' ? (
              <p className="text-center text-sm text-muted-foreground">
                The session has ended. Run /typhon web again for a new link.
              </p>
            ) : (
              <p className="text-center text-sm text-muted-foreground">No link opened yet.</p>
            )}
          </CardContent>
        </Card>

        {logs.length > 0 && (
          <div
            ref={logRef}
            className="max-h-32 overflow-y-auto break-all rounded-md border border-border bg-card p-3 font-mono text-xs text-muted-foreground"
          >
            {logs.map((line, i) => (
              <div key={i}>{line}</div>
            ))}
          </div>
        )}
      </div>
    </div>
  );
}
