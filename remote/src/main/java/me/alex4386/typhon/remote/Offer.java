package me.alex4386.typhon.remote;

import java.io.ByteArrayOutputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * One half of the copy-paste handshake: the browser's offer or the server's answer, cut down to what
 * the other side cannot rebuild (ICE ufrag and password, the DTLS fingerprint, the candidates and,
 * in an answer, the setup role and the session key). Both sides fill the rest from one fixed SDP
 * template. The web app has the same codec (src/transport/offer.ts); keep both in step.
 *
 * <pre>
 * 1 byte      high nibble: version (1); bit 0: setup passive (else active; answers only);
 *             bit 1: ufrag as hex nibbles; bit 2: pwd as hex nibbles; bit 3: an answer
 * 1 + n       ufrag: its length in characters, then ASCII, or nibbles with bit 1
 * 1 + n       pwd: the same, with bit 2
 * 32          the sha-256 DTLS fingerprint
 * 16          answers only: the session key
 * 7 or 19     to the end, each candidate: 1 byte (bit 0: IPv6; bits 1-2: 0 host, 1 srflx), the
 *             address (4 or 16 bytes), the port (2 bytes, big-endian)
 * </pre>
 *
 * Then base64url without padding.
 *
 * @param answer      whether this is the server's answer
 * @param passive     an answer's {@code a=setup}: passive, else active (an offer is always actpass)
 * @param ufrag       {@code a=ice-ufrag}
 * @param pwd         {@code a=ice-pwd}
 * @param fingerprint the 32 bytes of {@code a=fingerprint:sha-256}
 * @param key         an answer's session key (16 bytes), else null
 * @param candidates  UDP host and srflx candidates, the preferred first
 */
public record Offer(boolean answer, boolean passive, String ufrag, String pwd, byte[] fingerprint, byte[] key, List<Candidate> candidates) {
    public static final int VERSION = 1;
    /** What the page puts before an offer. */
    public static final String COMMAND = "/typhon web ";
    /** The longest command the page shows: 16 under the chat's 256 characters. */
    public static final int MAX_COMMAND = 240;
    /** The most candidates the server lists in an answer. */
    public static final int MAX_ANSWER_CANDIDATES = 8;
    /** The most candidates a decoded blob may hold. */
    static final int MAX_CANDIDATES = 16;
    /** Both templates say this; the server's peer is set to it. */
    public static final int MAX_MESSAGE_SIZE = 262144;
    public static final int KEY_BYTES = 16;

    private static final int PASSIVE = 1, UFRAG_HEX = 2, PWD_HEX = 4, ANSWER = 8;
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    /**
     * One UDP candidate.
     *
     * @param srflx server reflexive (the address a STUN server saw), else host
     */
    public record Candidate(InetAddress address, int port, boolean srflx) {
        public Candidate {
            Objects.requireNonNull(address);
            if (port < 1 || port > 65535) throw new IllegalArgumentException("port " + port);
        }
    }

    public Offer {
        if (!iceText(ufrag, 4) || !iceText(pwd, 22)) throw new IllegalArgumentException("the ICE ufrag or password is not valid");
        if (fingerprint == null || fingerprint.length != 32) throw new IllegalArgumentException("the fingerprint must be 32 bytes of sha-256");
        if (answer != (key != null)) throw new IllegalArgumentException("an answer, and only an answer, carries the key");
        if (key != null && key.length != KEY_BYTES) throw new IllegalArgumentException("the key must be " + KEY_BYTES + " bytes");
        if (!answer && passive) throw new IllegalArgumentException("an offer is actpass");
        fingerprint = fingerprint.clone();
        key = key == null ? null : key.clone();
        candidates = List.copyOf(candidates);
    }

    /** RFC 8839: ice-char is ALPHA / DIGIT / "+" / "/"; the ufrag is 4 to 256 of them, the pwd 22 to 256. */
    private static boolean iceText(String s, int min) {
        if (s == null || s.length() < min || s.length() > 255) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '+' || c == '/')) return false;
        }
        return true;
    }

    @Override
    public byte[] fingerprint() {
        return fingerprint.clone();
    }

    @Override
    public byte[] key() {
        return key == null ? null : key.clone();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Offer x && answer == x.answer && passive == x.passive && ufrag.equals(x.ufrag) && pwd.equals(x.pwd)
                && Arrays.equals(fingerprint, x.fingerprint) && Arrays.equals(key, x.key) && candidates.equals(x.candidates);
    }

    @Override
    public int hashCode() {
        return Objects.hash(answer, passive, ufrag, pwd, Arrays.hashCode(fingerprint), Arrays.hashCode(key), candidates);
    }

    @Override
    public String toString() {
        return (answer ? "answer" : "offer") + " " + ufrag + " " + candidates;
    }

    // ---- the compact form ----

    /** The base64url text. */
    public String encode() {
        return B64.encodeToString(bytes());
    }

    byte[] bytes() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        boolean uHex = hex(ufrag), pHex = hex(pwd);
        out.write(VERSION << 4 | (passive ? PASSIVE : 0) | (uHex ? UFRAG_HEX : 0) | (pHex ? PWD_HEX : 0) | (answer ? ANSWER : 0));
        text(out, ufrag, uHex);
        text(out, pwd, pHex);
        out.writeBytes(fingerprint);
        if (answer) out.writeBytes(key);
        for (Candidate c : candidates) {
            byte[] a = c.address.getAddress();
            out.write((a.length == 16 ? 1 : 0) | (c.srflx ? 1 : 0) << 1);
            out.writeBytes(a);
            out.write(c.port >> 8);
            out.write(c.port & 0xff);
        }
        return out.toByteArray();
    }

    /** Lower-case hex only: Firefox's ufrag and pwd, which then take half the bytes. */
    private static boolean hex(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f')) return false;
        }
        return true;
    }

    private static void text(ByteArrayOutputStream out, String s, boolean hex) {
        out.write(s.length());
        if (!hex) {
            out.writeBytes(s.getBytes(StandardCharsets.US_ASCII));
            return;
        }
        for (int i = 0; i < s.length(); i += 2) {
            int hi = Character.digit(s.charAt(i), 16), lo = i + 1 < s.length() ? Character.digit(s.charAt(i + 1), 16) : 0;
            out.write(hi << 4 | lo);
        }
    }

    /**
     * Reads the base64url text.
     *
     * @throws IllegalArgumentException with what is wrong, for the reply
     */
    public static Offer decode(String text) {
        if (text == null || text.isEmpty() || text.length() > 1024) throw new IllegalArgumentException("that is not an offer from the web app");
        byte[] b;
        try {
            b = Base64.getUrlDecoder().decode(text.strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("that is not an offer from the web app (not base64url)");
        }
        Reader r = new Reader(b);
        int head = r.u8();
        if (head >> 4 != VERSION) throw new IllegalArgumentException("the web app speaks handshake version " + (head >> 4) + ", this server " + VERSION + ": update one of them");
        boolean answer = (head & ANSWER) != 0;
        String ufrag = r.text((head & UFRAG_HEX) != 0);
        String pwd = r.text((head & PWD_HEX) != 0);
        byte[] fp = r.take(32);
        byte[] key = answer ? r.take(KEY_BYTES) : null;
        List<Candidate> cands = new ArrayList<>();
        while (r.more()) {
            if (cands.size() >= MAX_CANDIDATES) throw new IllegalArgumentException("too many candidates");
            int kind = r.u8();
            if ((kind & ~0b111) != 0 || (kind >> 1) > 1) throw new IllegalArgumentException("unknown candidate type " + kind);
            byte[] addr = r.take((kind & 1) != 0 ? 16 : 4);
            int port = r.u8() << 8 | r.u8();
            try {
                cands.add(new Candidate(InetAddress.getByAddress(addr), port, (kind >> 1) == 1));
            } catch (java.net.UnknownHostException e) {
                throw new IllegalArgumentException("a bad address");
            }
        }
        return new Offer(answer, (head & PASSIVE) != 0, ufrag, pwd, fp, key, cands);
    }

    private static final class Reader {
        private final byte[] b;
        private int at;

        Reader(byte[] b) {
            this.b = b;
        }

        boolean more() {
            return at < b.length;
        }

        int u8() {
            if (at >= b.length) throw new IllegalArgumentException("the offer is cut short");
            return b[at++] & 0xff;
        }

        byte[] take(int n) {
            if (at + n > b.length) throw new IllegalArgumentException("the offer is cut short");
            byte[] out = Arrays.copyOfRange(b, at, at + n);
            at += n;
            return out;
        }

        String text(boolean hex) {
            int n = u8();
            if (!hex) return new String(take(n), StandardCharsets.US_ASCII);
            byte[] packed = take((n + 1) / 2);
            StringBuilder s = new StringBuilder(n);
            for (int i = 0; i < n; i++) s.append(Character.forDigit((packed[i / 2] >> (i % 2 == 0 ? 4 : 0)) & 0xf, 16));
            return s.toString();
        }
    }

    // ---- SDP ----

    /**
     * Reads a full SDP: the browser's offer (in tests, a libdatachannel offer) or libdatachannel's
     * answer. Only UDP host and srflx candidates with an IP address are kept, the highest priority first;
     * mDNS names ({@code .local}) and TCP and relay candidates are dropped.
     *
     * @param key the session key for an answer, null for an offer
     * @throws IllegalArgumentException when the SDP lacks a field or its fingerprint is not sha-256
     */
    public static Offer fromSdp(String sdp, byte[] key) {
        boolean answer = key != null;
        String ufrag = null, pwd = null, fp = null, setup = null, mid = null;
        List<Ranked> cands = new ArrayList<>();
        Set<Candidate> seen = new LinkedHashSet<>();
        for (String raw : sdp.split("\r?\n")) {
            String line = raw.strip();
            if (line.startsWith("a=ice-ufrag:") && ufrag == null) ufrag = line.substring(12);
            else if (line.startsWith("a=ice-pwd:") && pwd == null) pwd = line.substring(10);
            else if (line.startsWith("a=fingerprint:") && fp == null) fp = line.substring(14);
            else if (line.startsWith("a=setup:") && setup == null) setup = line.substring(8);
            else if (line.startsWith("a=mid:") && mid == null) mid = line.substring(6);
            else if (line.startsWith("a=candidate:")) {
                Ranked c = candidate(line.substring(12));
                if (c != null && seen.add(c.candidate)) cands.add(c);
            }
        }
        if (ufrag == null || pwd == null || fp == null) throw new IllegalArgumentException("the SDP has no ICE credentials or fingerprint");
        if (!"0".equals(mid)) throw new IllegalArgumentException("the SDP's data channel is not mid 0");
        String[] f = fp.trim().split("\\s+");
        if (f.length != 2 || !f[0].equalsIgnoreCase("sha-256")) throw new IllegalArgumentException("only sha-256 fingerprints are understood, not " + f[0]);
        byte[] print = HexFormat.ofDelimiter(":").parseHex(f[1].toLowerCase(Locale.ROOT));
        boolean passive = false;
        if (answer) {
            if ("passive".equals(setup)) passive = true;
            else if (!"active".equals(setup)) throw new IllegalArgumentException("an answer's setup must be active or passive, not " + setup);
        } else if (!"actpass".equals(setup)) throw new IllegalArgumentException("an offer's setup must be actpass, not " + setup);
        // the highest priority first (a stable sort: equal ones keep the order of the SDP)
        cands.sort(Comparator.comparingLong((Ranked r) -> r.priority).reversed());
        return new Offer(answer, passive, ufrag, pwd, print, key, cands.stream().map(Ranked::candidate).toList());
    }

    /** A candidate with the priority its SDP gave it. */
    record Ranked(Candidate candidate, long priority) {}

    /** {@code <foundation> <component> <transport> <priority> <address> <port> typ <type> ...}, or null to drop it. */
    static Ranked candidate(String text) {
        String[] t = text.trim().split("\\s+");
        if (t.length < 8 || !t[1].equals("1") || !t[2].equalsIgnoreCase("udp") || !t[6].equals("typ")) return null;
        boolean srflx = t[7].equals("srflx");
        if (!srflx && !t[7].equals("host")) return null;
        InetAddress address;
        try {
            // a literal only: never a DNS lookup (mDNS names end in .local)
            address = InetAddress.ofLiteral(t[4]);
            int port = Integer.parseInt(t[5]);
            long priority = Long.parseLong(t[3]);
            return new Ranked(new Candidate(address, port, srflx), priority);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The full SDP this half stands for, from the fixed template. */
    public String toSdp() {
        StringBuilder s = new StringBuilder();
        s.append("v=0\r\n");
        s.append("o=- 0 0 IN IP4 0.0.0.0\r\n");
        s.append("s=-\r\n");
        s.append("t=0 0\r\n");
        s.append("a=group:BUNDLE 0\r\n");
        s.append("a=msid-semantic: WMS\r\n");
        s.append("m=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\n");
        s.append("c=IN IP4 0.0.0.0\r\n");
        s.append("a=mid:0\r\n");
        s.append("a=ice-ufrag:").append(ufrag).append("\r\n");
        s.append("a=ice-pwd:").append(pwd).append("\r\n");
        s.append("a=fingerprint:sha-256 ").append(HexFormat.ofDelimiter(":").withUpperCase().formatHex(fingerprint)).append("\r\n");
        s.append("a=setup:").append(!answer ? "actpass" : passive ? "passive" : "active").append("\r\n");
        s.append("a=sctp-port:5000\r\n");
        s.append("a=max-message-size:").append(MAX_MESSAGE_SIZE).append("\r\n");
        for (int i = 0; i < candidates.size(); i++) {
            Candidate c = candidates.get(i);
            boolean v6 = c.address instanceof Inet6Address;
            s.append("a=candidate:").append(i + 1).append(" 1 udp ").append(priority(i)).append(' ')
                    .append(c.address.getHostAddress()).append(' ').append(c.port).append(" typ ").append(c.srflx ? "srflx" : "host");
            if (c.srflx) s.append(v6 ? " raddr :: rport 0" : " raddr 0.0.0.0 rport 0");
            s.append("\r\n");
        }
        s.append("a=end-of-candidates\r\n");
        return s.toString();
    }

    /**
     * The RFC 8445 formula with one type preference (126) for all, the order as the local preference,
     * and component 1: the priorities keep the order of the list. A remote candidate's priority only
     * orders the pairs to check, so the made-up values are fine.
     */
    static long priority(int index) {
        return (126L << 24) | ((long) (65535 - index) << 8) | 255;
    }

    // ---- choosing candidates ----

    /** The same half with other candidates. */
    public Offer with(List<Candidate> list) {
        return new Offer(answer, passive, ufrag, pwd, fingerprint, key, list);
    }

    /**
     * An offer whose command fits in {@link #MAX_COMMAND}: the least preferred candidates go until it
     * does, but the last one of an address family (IPv4, IPv6) goes only when the other family is down
     * to one too. Browsers rank IPv6 above IPv4, and an IPv4-only server needs the IPv4 one. The page
     * does the same before it shows the command.
     */
    public Offer fit() {
        List<Candidate> list = new ArrayList<>(candidates);
        Offer o = this;
        while (COMMAND.length() + o.encode().length() > MAX_COMMAND && !list.isEmpty()) {
            list.remove(dropped(list));
            o = with(list);
        }
        return o;
    }

    /** The index {@link #fit} drops next: the last candidate whose family has another one, else the last. */
    private static int dropped(List<Candidate> list) {
        for (int i = list.size() - 1; i >= 0; i--) {
            boolean v6 = list.get(i).address instanceof Inet6Address;
            long same = list.stream().filter(c -> (c.address instanceof Inet6Address) == v6).count();
            if (same > 1) return i;
        }
        return list.size() - 1;
    }

    /**
     * The same half with only the candidates the server may send checks to: no loopback, link-local
     * (also 169.254.169.254, the cloud metadata service), unspecified, multicast or broadcast address.
     * A browser has none of these; private LAN addresses stay, for a browser on the same network.
     */
    public Offer reachable() {
        return with(candidates.stream().filter(c -> reachable(c.address)).toList());
    }

    static boolean reachable(InetAddress a) {
        if (a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isAnyLocalAddress() || a.isMulticastAddress()) return false;
        if (a instanceof Inet4Address) {
            byte[] b = a.getAddress();
            // 0/8 is "this network"; 255.255.255.255 the broadcast address
            if (b[0] == 0) return false;
            if ((b[0] & b[1] & b[2] & b[3]) == (byte) 0xff) return false;
        }
        return true;
    }

    /**
     * The candidates of the server's answer: only {@link #reachable} addresses, srflx first, then
     * public host addresses, then private ones; at most {@link #MAX_ANSWER_CANDIDATES}.
     */
    public Offer forAnswer() {
        List<Candidate> list = new ArrayList<>();
        for (Candidate c : candidates) if (reachable(c.address)) list.add(c);
        list.sort(Comparator.comparingInt(Offer::rank));
        if (list.size() > MAX_ANSWER_CANDIDATES) list = list.subList(0, MAX_ANSWER_CANDIDATES);
        return with(list);
    }

    private static int rank(Candidate c) {
        if (c.srflx) return 0;
        return isPrivate(c.address) ? 2 : 1;
    }

    static boolean isPrivate(InetAddress a) {
        if (a instanceof Inet4Address) {
            byte[] b = a.getAddress();
            // 10/8, 172.16/12, 192.168/16, and 100.64/10 (carrier-grade NAT)
            return a.isSiteLocalAddress() || ((b[0] & 0xff) == 100 && (b[1] & 0xc0) == 64);
        }
        // fc00::/7, unique local
        return (a.getAddress()[0] & 0xfe) == 0xfc;
    }
}
