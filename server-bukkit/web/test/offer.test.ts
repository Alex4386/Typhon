// The web app's half of the handshake codec against the fixtures the Java side checks too
// (remote/src/test/resources/handshake/fixtures.json): both must give the same blob and the same SDP.
// Run with `npm test` (Node strips the types).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { COMMAND, MAX_COMMAND, type Half, decode, encode, fit, fromBase64Url, fromSdp, parseAddress, formatAddress, toSdp } from '../src/transport/offer.ts';

interface Fixture {
  name: string;
  kind: 'offer' | 'answer';
  sdp: string;
  key?: string;
  blob: string;
  rebuilt: string;
  command?: number;
}

const fixtures: Fixture[] = JSON.parse(
  readFileSync(new URL('../../../remote/src/test/resources/handshake/fixtures.json', import.meta.url), 'utf-8'),
);

for (const f of fixtures) {
  test(f.name, () => {
    if (f.kind === 'offer') {
      // the page makes the same command as the server expects
      const offer = fit(fromSdp(f.sdp, null));
      assert.equal(encode(offer), f.blob);
      assert.equal(COMMAND.length + f.blob.length, f.command);
      assert.ok(COMMAND.length + f.blob.length <= MAX_COMMAND);
    }
    // what the page reads back: the same half, and the same SDP as the server rebuilds
    const half = decode(f.blob);
    assert.equal(encode(half), f.blob);
    assert.equal(toSdp(half), f.rebuilt);
    assert.equal(half.answer, f.kind === 'answer');
    if (f.key) assert.deepEqual(half.key, fromBase64Url(f.key));
  });
}

test('addresses read and print as Java has them', () => {
  assert.equal(formatAddress(parseAddress('2001:db8:85a3::8a2e:370:7334')!), '2001:db8:85a3:0:0:8a2e:370:7334');
  assert.equal(formatAddress(parseAddress('::ffff:192.0.2.1')!), '192.0.2.1');
  assert.equal(formatAddress(parseAddress('203.0.113.7')!), '203.0.113.7');
  assert.equal(parseAddress('4e0a3f2c-9a7b-4b8e-8d0f-2c1f5f0c6a11.local'), null);
  assert.equal(parseAddress('1:2:3:4:5:6:7:8:9'), null);
  assert.equal(parseAddress('256.1.1.1'), null);
});

test('bad replies are refused with a reason', () => {
  assert.throws(() => decode('not base64 !'), /base64url/);
  assert.throws(() => decode('EQ'), /cut short/);
  assert.throws(() => decode('IA' + 'A'.repeat(100)), /version/);
});

test('cutting keeps an IPv4 candidate behind many IPv6 ones', () => {
  // a dual-stack browser: six IPv6 srflx ranked above its one IPv4 srflx (as Java's OfferTest)
  const candidates = [1, 2, 3, 4, 5, 6].map((i) => ({ address: parseAddress(`2001:db8::${i}`)!, port: 50000 + i, srflx: true }));
  candidates.push({ address: parseAddress('198.51.100.7')!, port: 40000, srflx: true });
  const all: Half = { answer: false, passive: false, ufrag: 'abcd', pwd: 'abcdefghijklmnopqrstuvwx', fingerprint: new Uint8Array(32), key: null, candidates };
  assert.ok(COMMAND.length + encode(all).length > MAX_COMMAND);
  const cut = fit(all);
  assert.ok(COMMAND.length + encode(cut).length <= MAX_COMMAND);
  assert.equal(formatAddress(cut.candidates.at(-1)!.address), '198.51.100.7');
  assert.deepEqual(cut.candidates.slice(0, -1), candidates.slice(0, cut.candidates.length - 1));
});
