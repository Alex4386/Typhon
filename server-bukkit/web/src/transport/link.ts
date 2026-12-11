// The temporary link of /typhon web and the signalling mailbox it names.
// The server side is remote/src/main/java/me/alex4386/typhon/remote (Remote.java, Mailbox.java, Secrets.java).

/** What a link carries in its hash query: `#/connect?s=<slot>&k=<secret>[&r=<mailbox>]`. */
export interface Link {
  /** The mailbox slot. */
  slot: string;
  /** The secret, base64url: never sent anywhere, only used for MACs. */
  secret: string;
  /** The mailbox, without a trailing slash. */
  signal: string;
}

/** The link in the page's hash query, or null when there is none. */
export function readLink(params: URLSearchParams): Link | null {
  const slot = params.get('s');
  const secret = params.get('k');
  if (!slot || !secret) return null;
  const signal = (params.get('r') || `${window.location.origin}/signal`).replace(/\/+$/, '');
  return { slot, secret, signal };
}

function fromBase64Url(text: string): Uint8Array {
  const b64 = text.replace(/-/g, '+').replace(/_/g, '/') + '='.repeat((4 - (text.length % 4)) % 4);
  return Uint8Array.from(atob(b64), (c) => c.charCodeAt(0));
}

function toBase64Url(bytes: ArrayBuffer): string {
  let s = '';
  for (const b of new Uint8Array(bytes)) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

/** `base64url(HMAC-SHA256(secret, kind + "\n" + slot + "\n" + body))`, as Secrets.mac on the server. */
export async function mac(link: Link, kind: 'offer' | 'answer' | 'hello', body: string): Promise<string> {
  const key = await crypto.subtle.importKey('raw', fromBase64Url(link.secret), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  const data = new TextEncoder().encode(`${kind}\n${link.slot}\n${body}`);
  return toBase64Url(await crypto.subtle.sign('HMAC', key, data));
}

interface Message {
  sdp: string;
  mac: string;
}

/**
 * Leaves the offer in the link's slot. A taken slot may hold a stranger's offer with a wrong MAC,
 * which the server drops within seconds, so a 409 is tried again a few times.
 */
export async function putOffer(link: Link, sdp: string): Promise<void> {
  const body: Message = { sdp, mac: await mac(link, 'offer', sdp) };
  for (let attempt = 0; ; attempt++) {
    const res = await fetch(`${link.signal}/${encodeURIComponent(link.slot)}/offer`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    });
    if (res.ok) return;
    if (res.status === 404) throw new Error('There is no signalling mailbox at the address of this link.');
    if (res.status !== 409) throw new Error(`The mailbox answered ${res.status}.`);
    if (attempt >= 5) throw new Error('This link has been used already.');
    await new Promise((resolve) => setTimeout(resolve, 2000));
  }
}

/** Waits for the server's answer and checks its MAC; gives up after `timeoutMs`. */
export async function awaitAnswer(link: Link, timeoutMs: number): Promise<string> {
  const until = Date.now() + timeoutMs;
  while (Date.now() < until) {
    const res = await fetch(`${link.signal}/${encodeURIComponent(link.slot)}/answer?wait=25`);
    if (res.status === 200) {
      const m = (await res.json()) as Message;
      if (m.mac !== (await mac(link, 'answer', m.sdp))) {
        throw new Error('The answer is not from the server that made this link.');
      }
      return m.sdp;
    }
    if (res.status !== 204) throw new Error(`The mailbox answered ${res.status}.`);
  }
  throw new Error('The server did not answer: the link may have expired.');
}
