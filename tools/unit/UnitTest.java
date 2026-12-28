package io.github.sssharewave;

import java.util.Arrays;
import java.util.Base64;

/**
 * Checks of the pairing core that need no phone: the key derivation against the published test vector, sealing and
 * opening messages, and reading pairing offers. Run by tools/unit-test.sh on every build.
 */
public class UnitTest {
    static int passed, failed;

    static void check(String what, boolean ok) {
        if (ok) passed++;
        else {
            failed++;
            System.out.println("FAIL: " + what);
        }
    }

    static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    public static void main(String[] args) {
        // HKDF-SHA256, RFC 5869 test case 3 (no salt, no info)
        byte[] ikm = new byte[22];
        Arrays.fill(ikm, (byte) 0x0b);
        check("HKDF matches RFC 5869 test case 3", Arrays.equals(Seal.hkdf(ikm, "", 42),
                hex("8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8")));

        long now = 1_800_000_000_000L;
        Pair a = Pair.create(48, now);
        check("a new pairing has a 32-byte key", a.key.length == 32);
        check("two new pairings have different keys", !Arrays.equals(a.key, Pair.create(48, now).key));
        check("the message key and the tag differ from the pairing key",
                !Arrays.equals(a.lanKey(), a.key) && a.tag().length == 8 && a.lanKey().length == 32);

        // an offer goes to the other phone and back out as the same pairing
        String offer = a.offer("Pixel 10 Pro XL");
        Pair b = Pair.accept(offer, now + 5000);
        check("an offer is read back", b != null);
        check("both sides hold the same key", b != null && Arrays.equals(a.key, b.key));
        check("the agreeing side is side 1 and knows the offerer's name", b != null && b.mine == 1 && b.name.equals("Pixel 10 Pro XL"));
        check("both sides end at the same time", b != null && b.expires == a.expires && b.hours == 48);
        check("both sides use the same tag", b != null && b.hasTag(a.tag()));

        // the receiving phone never keeps a pairing longer than the agreed span on its own clock
        Pair late = Pair.accept(offer.replace("expires=" + a.expires, "expires=" + (a.expires + 999_999_999_999L)), now);
        check("an offer cannot stretch past its span", late != null && late.expires == now + 48 * 3600_000L);
        check("an offer already over is refused", Pair.accept(offer, a.expires + 1) == null);
        check("an unknown span is refused", Pair.accept(offer.replace("hours=48", "hours=9999"), now) == null);
        check("a short key is refused", Pair.accept(offer.replaceAll("key=.*", "key=" + Base64.getEncoder().encodeToString(new byte[16])), now) == null);
        check("a file that is not an offer is refused", Pair.accept("hello\nv=1\nhours=48\n", now) == null);
        check("an oversized file is refused", Pair.accept(offer + "x".repeat(3000), now) == null);
        check("a missing key is refused", Pair.accept(offer.replaceAll("key=.*\n", ""), now) == null);
        check("nothing is refused quietly, not with a crash", Pair.accept(null, now) == null && Pair.accept("", now) == null);
        Pair odd = Pair.accept(a.offer("evil\nkey=AAAA\u0007 name|x"), now);
        check("a name cannot smuggle in extra lines", odd != null && Arrays.equals(odd.key, a.key) && !odd.name.contains("\n") && !odd.name.contains("|"));

        // keeping a pairing in storage
        b.confirmed = true;
        Pair c = Pair.load(b.save());
        check("a stored pairing comes back the same", c != null && Arrays.equals(c.key, b.key) && c.mine == 1 && c.hours == 48
                && c.expires == b.expires && c.name.equals(b.name) && c.confirmed);
        check("a damaged stored pairing is dropped", Pair.load("1|1|48|x") == null && Pair.load("") == null && Pair.load(b.save().replace("1|1|48", "1|7|48")) == null);
        check("a pairing is over at its end", !a.over(a.expires - 1) && a.over(a.expires));

        // sealed messages
        Seal.Msg m = new Seal.Msg();
        m.type = Seal.CODE;
        m.side = 0;
        m.time = now;
        m.code = "abc-defg-hjk";
        m.name = "Pixel 10 Pro XL";
        m.what = "photo.jpg, 9.4 MB";
        byte[] p = Seal.seal(a.lanKey(), a.tag(), m);
        Seal.Msg r = Seal.open(b.lanKey(), p, p.length);
        check("the other phone opens a sealed message", r != null && r.type == Seal.CODE && r.side == 0 && r.time == now
                && r.code.equals(m.code) && r.name.equals(m.name) && r.what.equals(m.what));
        check("the tag on a message names its pairing", a.hasTag(Seal.tagOf(p, p.length)));
        check("the code is not readable in the sealed bytes", !new String(p, java.nio.charset.StandardCharsets.ISO_8859_1).contains("abc-defg"));
        byte[] p2 = Seal.seal(a.lanKey(), a.tag(), m);
        check("the same message seals differently every time", !Arrays.equals(p, p2));
        Pair stranger = Pair.create(48, now);
        check("another pairing's key opens nothing", Seal.open(stranger.lanKey(), p, p.length) == null);
        check("the pairing key itself is not the message key", Seal.open(a.key, p, p.length) == null);
        int opened = 0;
        for (int i = 0; i < p.length; i++) {
            byte[] t = p.clone();
            t[i] ^= 1;
            if (Seal.open(a.lanKey(), t, t.length) != null) opened++;
        }
        check("a message altered anywhere is thrown away (" + p.length + " places tried)", opened == 0);
        check("a cut-off message is thrown away", Seal.open(a.lanKey(), p, p.length - 1) == null && Seal.open(a.lanKey(), p, 10) == null);
        check("bytes that are not ours are ignored", Seal.tagOf("hello there, this is something else entirely".getBytes(), 44) == null
                && Seal.tagOf(new byte[2000], 2000) == null);
        m.what = "x".repeat(5000);
        byte[] big = Seal.seal(a.lanKey(), a.tag(), m);
        check("a message stays small whatever goes in", big.length < 400 && Seal.open(a.lanKey(), big, big.length) != null);
        m.type = 9;
        byte[] bad = Seal.seal(a.lanKey(), a.tag(), m);
        check("an unknown kind of message is refused", Seal.open(a.lanKey(), bad, bad.length) == null);

        System.out.println(passed + " checks passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
