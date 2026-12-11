package me.alex4386.typhon.remote;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The compact offer and answer. The fixtures (src/test/resources/handshake/fixtures.json) are also
 * read by the web app's test (server-bukkit/web/test/offer.test.ts): both codecs must give the same
 * blob and the same rebuilt SDP for each.
 */
class OfferTest {
    static JsonArray fixtures() throws Exception {
        try (var in = OfferTest.class.getResourceAsStream("/handshake/fixtures.json")) {
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonArray();
        }
    }

    /** What the server makes of a fixture: an offer cut to fit the command, or its answer. */
    static Offer half(JsonObject f) {
        boolean answer = f.get("kind").getAsString().equals("answer");
        String sdp = f.get("sdp").getAsString();
        return answer ? Offer.fromSdp(sdp, Base64.getUrlDecoder().decode(f.get("key").getAsString())).forAnswer()
                : Offer.fromSdp(sdp, null).fit();
    }

    @Test
    void theFixturesGiveTheirBlobsAndRoundTrip() throws Exception {
        JsonArray all = fixtures();
        List<String> wrong = new ArrayList<>();
        for (JsonElement e : all) {
            JsonObject f = e.getAsJsonObject();
            Offer o = half(f);
            String blob = o.encode();
            // round trip: decode gives the same half, which encodes to the same text
            assertEquals(o, Offer.decode(blob), f.get("name").getAsString());
            assertEquals(blob, Offer.decode(blob).encode());
            String rebuilt = Offer.decode(blob).toSdp();
            assertEquals(o, Offer.fromSdp(rebuilt, o.key()), "the rebuilt SDP reads back the same: " + f.get("name"));
            if (!f.has("blob") || !f.get("blob").getAsString().equals(blob) || !f.get("rebuilt").getAsString().equals(rebuilt)) {
                wrong.add(f.get("name").getAsString());
                f.addProperty("blob", blob);
                f.addProperty("rebuilt", rebuilt);
            }
            if (!o.answer()) {
                int command = Offer.COMMAND.length() + blob.length();
                assertTrue(command <= Offer.MAX_COMMAND, f.get("name") + ": " + command + " characters");
                f.addProperty("command", command);
            }
        }
        if (!wrong.isEmpty()) {
            Path out = Path.of("build", "handshake-fixtures.json");
            Files.writeString(out, new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(all) + "\n");
            fail("the fixtures " + wrong + " do not hold what the codec gives; the file as it should be is " + out.toAbsolutePath());
        }
    }

    @Test
    void typicalOffersAreShortCommands() throws Exception {
        for (JsonElement e : fixtures()) {
            JsonObject f = e.getAsJsonObject();
            String name = f.get("name").getAsString();
            if (name.startsWith("chrome, ipv4 and ipv6")) assertEquals(131, f.get("command").getAsInt(), name);
            if (name.startsWith("firefox, ipv4 and ipv6")) assertEquals(120, f.get("command").getAsInt(), name);
        }
    }

    @Test
    void offersKeepOnlyUdpAddressCandidatesBestFirst() throws Exception {
        for (JsonElement e : fixtures()) {
            JsonObject f = e.getAsJsonObject();
            if (!f.get("name").getAsString().equals("chrome, two ipv4 and two ipv6 srflx")) continue;
            Offer o = Offer.fromSdp(f.get("sdp").getAsString(), null);
            assertEquals(4, o.candidates().size(), "the mDNS host and the TCP candidate are dropped");
            assertEquals(InetAddress.ofLiteral("2001:db8:85a3::8a2e:370:7334"), o.candidates().getFirst().address(), "the highest priority first");
            assertEquals("Xk3p", o.ufrag());
        }
    }

    @Test
    void aLongOfferIsCutToFitTheChat() throws Exception {
        for (JsonElement e : fixtures()) {
            JsonObject f = e.getAsJsonObject();
            if (!f.get("name").getAsString().startsWith("made up")) continue;
            Offer all = Offer.fromSdp(f.get("sdp").getAsString(), null), fit = all.fit();
            assertEquals(10, all.candidates().size());
            assertTrue(Offer.COMMAND.length() + all.encode().length() > Offer.MAX_COMMAND);
            assertTrue(fit.candidates().size() < 10 && !fit.candidates().isEmpty());
            assertEquals(all.candidates().subList(0, fit.candidates().size()), fit.candidates(), "the least preferred go");
            assertTrue(Offer.COMMAND.length() + fit.encode().length() <= Offer.MAX_COMMAND);
        }
    }

    @Test
    void cuttingKeepsAnIpv4CandidateBehindManyIpv6Ones() {
        // a dual-stack browser: six IPv6 srflx ranked above its one IPv4 srflx; 258 characters uncut
        List<Offer.Candidate> list = new java.util.ArrayList<>();
        for (int i = 1; i <= 6; i++) list.add(new Offer.Candidate(InetAddress.ofLiteral("2001:db8::" + i), 50000 + i, true));
        list.add(new Offer.Candidate(InetAddress.ofLiteral("198.51.100.7"), 40000, true));
        Offer all = new Offer(false, false, "abcd", "abcdefghijklmnopqrstuvwx", new byte[32], null, list);
        assertTrue(Offer.COMMAND.length() + all.encode().length() > Offer.MAX_COMMAND);
        Offer fit = all.fit();
        assertTrue(Offer.COMMAND.length() + fit.encode().length() <= Offer.MAX_COMMAND);
        assertEquals(list.getLast(), fit.candidates().getLast(), "the IPv4 one stays");
        assertEquals(list.subList(0, fit.candidates().size() - 1), fit.candidates().subList(0, fit.candidates().size() - 1),
                "the least preferred IPv6 ones went");
    }

    @Test
    void theAnswerListsReachableAddressesSrflxFirst() throws Exception {
        for (JsonElement e : fixtures()) {
            JsonObject f = e.getAsJsonObject();
            if (!f.get("kind").getAsString().equals("answer")) continue;
            Offer a = half(f);
            assertTrue(a.answer());
            assertFalse(a.passive(), "libdatachannel answers active");
            var c = a.candidates();
            assertTrue(c.getFirst().srflx());
            assertEquals(java.util.Set.of(InetAddress.ofLiteral("2001:db8:2::20"), InetAddress.ofLiteral("203.0.113.80")),
                    java.util.Set.of(c.get(1).address(), c.get(2).address()), "then the public host addresses");
            assertFalse(Offer.isPrivate(c.get(1).address()) || Offer.isPrivate(c.get(2).address()));
            assertTrue(c.stream().noneMatch(x -> x.address().isLinkLocalAddress()), "no link-local address");
            assertEquals(6, c.size());
            assertArrayEquals(Base64.getUrlDecoder().decode(f.get("key").getAsString()), a.key());
        }
    }

    @Test
    void badTextIsRefusedWithAReason() {
        assertThrows(IllegalArgumentException.class, () -> Offer.decode("not base64 !"));
        assertThrows(IllegalArgumentException.class, () -> Offer.decode(""));
        assertThrows(IllegalArgumentException.class, () -> Offer.decode("EQ"), "cut short");
        byte[] v2 = new byte[80];
        v2[0] = 0x20;
        var e = assertThrows(IllegalArgumentException.class, () -> Offer.decode(Base64.getUrlEncoder().withoutPadding().encodeToString(v2)));
        assertTrue(e.getMessage().contains("version"), e.getMessage());
        String sdp = "a=ice-ufrag:Xk3p\r\na=ice-pwd:uB0d8Vf6Jt1mQe2rWz9yHn4L\r\na=fingerprint:sha-1 AA:BB\r\na=setup:actpass\r\na=mid:0\r\n";
        assertTrue(assertThrows(IllegalArgumentException.class, () -> Offer.fromSdp(sdp, null)).getMessage().contains("sha-256"));
        assertThrows(IllegalArgumentException.class, () -> Offer.fromSdp(sdp.replace("a=mid:0", "a=mid:data"), null), "mid must be 0");
    }

    @Test
    void anOfferAndAnAnswerAreToldApart() throws Exception {
        Offer offer = half(fixtures().get(0).getAsJsonObject());
        Offer back = Offer.decode(offer.encode());
        assertFalse(back.answer());
        assertNull(back.key());
        assertTrue(back.toSdp().contains("a=setup:actpass"));
    }
}
