package io.github.sssharewave;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * One pairing: this phone and one other agreed to stay paired until a set time.
 *
 * What the two share is a long random key (256 bits), never an fsend code. A code is ten letters and made to live
 * for an hour; kept for a week it could be guessed. A key this long cannot. While the pairing lasts, the phones use
 * the key to pass each other the fresh one-time code of every transfer, so nobody has to type it.
 *
 * The key reaches the other phone once, inside an ordinary fsend transfer started with a typed code. That transfer
 * is encrypted end to end by fsend, so nobody on the network sees the key.
 */
final class Pair {

    /** The name of the small file that carries a pairing offer through fsend. The app takes it; it is never saved. */
    static final String FILE = "Ssshare-wave pairing offer.sswpair";

    private static final String FIRST = "Ssshare-wave pairing offer. Only the Ssshare-wave app can use this file.";
    private static final long HOUR = 60 * 60 * 1000L;

    final byte[] key;
    /** 0 if this phone made the offer, 1 if it agreed to one. */
    final int mine;
    final int hours;
    /** When this phone forgets the pairing, in milliseconds since 1970. */
    final long expires;
    /** The other phone's name. Empty on the offering side until the other phone has agreed. */
    String name;
    /** Whether the other phone is known to hold the pairing too. */
    boolean confirmed;

    private byte[] lanKey, tag;

    private Pair(byte[] key, int mine, int hours, long expires, String name, boolean confirmed) {
        this.key = key;
        this.mine = mine;
        this.hours = hours;
        this.expires = expires;
        this.name = name;
        this.confirmed = confirmed;
    }

    static boolean allowed(int hours) {
        return hours == 24 || hours == 48 || hours == 168;
    }

    /** A new pairing to offer to another phone. */
    static Pair create(int hours, long now) {
        if (!allowed(hours)) throw new IllegalArgumentException("hours");
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return new Pair(key, 0, hours, now + hours * HOUR, "", false);
    }

    /** The offer, as the text of the file that goes to the other phone. */
    String offer(String myName) {
        return FIRST + "\nv=1\nname=" + clean(myName) + "\nhours=" + hours + "\nexpires=" + expires
                + "\nkey=" + Base64.getEncoder().encodeToString(key) + "\n";
    }

    /**
     * Reads an offer that arrived from another phone. Null unless every part of it is in order: a known length of
     * time, a key of the right size, and an end no later than that length of time from now.
     */
    static Pair accept(String text, long now) {
        try {
            if (text == null || text.length() > 2000 || !text.startsWith(FIRST + "\n")) return null;
            String name = null, key = null;
            int v = 0, hours = 0;
            long expires = 0;
            for (String line : text.substring(FIRST.length() + 1).split("\n")) {
                int eq = line.indexOf('=');
                if (eq < 1) continue;
                String k = line.substring(0, eq), val = line.substring(eq + 1);
                switch (k) {
                    case "v": v = Integer.parseInt(val); break;
                    case "name": name = val; break;
                    case "hours": hours = Integer.parseInt(val); break;
                    case "expires": expires = Long.parseLong(val); break;
                    case "key": key = val; break;
                    default: break;
                }
            }
            if (v != 1 || !allowed(hours) || key == null) return null;
            byte[] k = Base64.getDecoder().decode(key);
            if (k.length != 32) return null;
            // Go by this phone's own clock, and never past the offered end: two clocks are rarely the same.
            long end = Math.min(expires, now + hours * HOUR);
            if (end <= now) return null;
            String from = clean(name);
            return new Pair(k, 1, hours, end, from.isEmpty() ? "the other phone" : from, false);
        } catch (RuntimeException e) {
            return null;
        }
    }

    boolean over(long now) {
        return now >= expires;
    }

    byte[] lanKey() {
        if (lanKey == null) lanKey = Seal.lanKey(key);
        return lanKey;
    }

    byte[] tag() {
        if (tag == null) tag = Seal.tag(key);
        return tag;
    }

    boolean hasTag(byte[] other) {
        return java.util.Arrays.equals(tag(), other);
    }

    /** One line to keep the pairing in the app's private storage. */
    String save() {
        Base64.Encoder b = Base64.getEncoder();
        return "1|" + mine + "|" + hours + "|" + expires + "|" + (confirmed ? 1 : 0) + "|" + b.encodeToString(key)
                + "|" + b.encodeToString(name.getBytes(StandardCharsets.UTF_8));
    }

    static Pair load(String line) {
        try {
            String[] p = line.split("\\|", -1);
            if (p.length != 7 || !p[0].equals("1")) return null;
            Base64.Decoder b = Base64.getDecoder();
            byte[] key = b.decode(p[5]);
            int mine = Integer.parseInt(p[1]), hours = Integer.parseInt(p[2]);
            if (key.length != 32 || (mine != 0 && mine != 1) || !allowed(hours)) return null;
            return new Pair(key, mine, hours, Long.parseLong(p[3]), clean(new String(b.decode(p[6]), StandardCharsets.UTF_8)),
                    p[4].equals("1"));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** A device name fit to show: one line, no control characters, not too long. */
    static String clean(String s) {
        if (s == null) return "";
        s = s.replaceAll("[\\p{Cntrl}|]", " ").trim();
        return s.length() > 40 ? s.substring(0, 40) : s;
    }

    static String span(int hours) {
        return hours == 168 ? "a week" : hours + " hours";
    }
}
