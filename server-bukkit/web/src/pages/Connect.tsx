import { useCallback, useEffect, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { Check, Copy, Loader2 } from 'lucide-react';
import { prepare, selfCheck, type Pending } from '@/transport/rtc';
import { useConnectionStatus } from '@/hooks/useConnectionStatus';
import { Button } from '@/components/ui/button';
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card';
import { Textarea } from '@/components/ui/textarea';
import { VolcanoIcon } from '@/components/icons/VolcanoIcon';

/**
 * A NAT may drop an idle mapping in a few minutes: a new offer, with fresh candidates, this often, until
 * the user takes the command. After that it stays: the server's reply fits only that offer, and the
 * server waits 3 minutes for it.
 */
const RENEW_MS = 2 * 60_000;
const DOCS = 'https://github.com/Alex4386/Typhon/blob/main/.github/docs/web.md';

/**
 * The handshake by hand: the page shows a command with its offer, the user runs it in the game or the
 * console, and pastes the server's reply here.
 */
export default function Connect() {
  const navigate = useNavigate();
  const { phase, error, connect } = useConnectionStatus();
  const [pending, setPending] = useState<Pending | null>(null);
  const [problem, setProblem] = useState('');
  const [reply, setReply] = useState('');
  const [copied, setCopied] = useState(false);
  const current = useRef<Pending | null>(null);
  const using = useRef(false);
  /** The user copied the command or started pasting a reply: the offer is theirs, no renewing. */
  const held = useRef(false);

  const renew = useCallback(async (asked = false) => {
    if (using.current || (held.current && !asked)) return;
    try {
      const p = await prepare();
      if (using.current || (held.current && !asked)) {
        p.pc.close();
        return;
      }
      current.current?.pc.close();
      current.current = p;
      held.current = false;
      setPending(p);
      setCopied(false);
      setReply('');
      setProblem('');
    } catch (e) {
      setProblem((e as Error).message);
    }
  }, []);

  useEffect(() => {
    let stop = false;
    selfCheck()
      .then(() => {
        if (!stop) void renew();
      })
      .catch((e) => setProblem(`This browser's WebRTC does not fit the handshake: ${(e as Error).message}`));
    const timer = setInterval(() => void renew(), RENEW_MS);
    return () => {
      stop = true;
      clearInterval(timer);
      if (!using.current) current.current?.pc.close();
    };
  }, [renew]);

  const copy = async () => {
    if (!pending) return;
    held.current = true;
    await navigator.clipboard.writeText(pending.command);
    setCopied(true);
  };

  const typed = (value: string) => {
    if (value.trim()) held.current = true;
    setReply(value);
  };

  const submit = async () => {
    const p = current.current;
    if (!p || !reply.trim()) return;
    using.current = true;
    try {
      await connect(p, reply);
      navigate('/', { replace: true });
    } catch {
      // the offer is spent: a new one for the next try
      using.current = false;
      current.current = null;
      setPending(null);
      setReply('');
      void renew(true);
    }
  };

  const connecting = phase === 'connecting';

  return (
    <div className="flex min-h-screen flex-col items-center justify-center gap-6 bg-muted p-6 md:p-10">
      <div className="flex w-full max-w-lg flex-col gap-6">
        <div className="flex items-center gap-2 self-center">
          <div className="flex size-8 items-center justify-center rounded-md bg-primary text-primary-foreground">
            <VolcanoIcon className="size-5" />
          </div>
          <span className="text-xl font-bold tracking-wide">Typhon</span>
        </div>

        <Card>
          <CardHeader>
            <CardTitle className="text-xl">Connect to a server</CardTitle>
            <CardDescription>
              1. Run this command in the game chat or the server console. You need <code>typhon.web</code>.
            </CardDescription>
          </CardHeader>
          <CardContent className="flex flex-col gap-4">
            {problem ? (
              <div className="rounded-lg border border-destructive bg-destructive/10 p-3 text-sm text-destructive">{problem}</div>
            ) : pending ? (
              <div className="flex flex-col gap-2">
                <div className="flex items-start gap-2">
                  {/* a copy by hand holds the command too */}
                  <code className="flex-1 break-all rounded bg-muted p-2 text-xs" onCopy={() => (held.current = true)}>
                    {pending.command}
                  </code>
                  <Button variant="outline" size="sm" onClick={copy} aria-label="Copy the command">
                    {copied ? <Check /> : <Copy />}
                  </Button>
                </div>
                {pending.warning && <p className="text-xs text-muted-foreground">{pending.warning}</p>}
                <Button variant="link" size="sm" className="self-start px-0" onClick={() => void renew(true)} disabled={connecting}>
                  Show a new command
                </Button>
              </div>
            ) : (
              <div className="flex items-center gap-2 text-sm text-muted-foreground">
                <Loader2 className="size-4 animate-spin" /> Finding this browser's addresses...
              </div>
            )}

            <p className="text-sm text-muted-foreground">
              2. The server replies with a line of text: click it to copy it, and paste it here within 3 minutes. A reply
              only fits the command it answers; the command stays the same once you copy it.
            </p>
            <Textarea
              value={reply}
              onChange={(e) => typed(e.target.value)}
              placeholder="The server's reply"
              className="font-mono text-xs"
              rows={3}
              disabled={connecting || !pending}
            />
            <Button onClick={submit} disabled={connecting || !pending || !reply.trim()}>
              {connecting && <Loader2 className="animate-spin" />} Connect
            </Button>

            {phase === 'error' && (
              <div className="rounded-lg border border-destructive bg-destructive/10 p-3 text-sm text-destructive">
                {error} There is no relay: if the browser and the server cannot reach each other directly, the web app does
                not work from here. See <a className="underline" href={DOCS}>the docs</a>.
              </div>
            )}
            {phase === 'closed' && <p className="text-sm text-muted-foreground">The session has ended. Run the new command to connect again.</p>}
          </CardContent>
        </Card>
      </div>
    </div>
  );
}
