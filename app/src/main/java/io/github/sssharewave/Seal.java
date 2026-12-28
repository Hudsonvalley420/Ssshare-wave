package io.github.sssharewave;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The sealed messages two paired phones send each other on the local network.
 *
 * Nothing here is invented. A message is sealed with AES-256-GCM, the same standard encryption P-Wave uses, under a
 * key taken from the pairing key with HKDF-SHA256 (RFC 5869). Anyone on the network can see that a message went by.
 * Only a phone holding the pairing key can read it, and a message that was altered or made up is thrown away.
 *
 * A message on the wire:  "SWv1" (4 bytes) | tag (8) | nonce (12) | sealed body
 * The tag only says which pairing the message belongs to. It is taken from the key one-way, so it gives nothing away.
 */
final class Seal {

    /** Message kinds. */
    static final byte CODE = 1;      // "I am sending. Here is the one-time code."
    static final byte ACCEPT = 2;    // "I agreed to your pairing offer."
    static final byte CONFIRM = 3;   // "I heard that you agreed."
    static final byte GONE = 4;      // "I ended this pairing."

    private static final byte[] MAGIC = {'S', 'W', 'v', '1'};
    private static final int TAG = 8, NONCE = 12, HEAD = MAGIC.length + TAG;
    private static final SecureRandom RANDOM = new SecureRandom();

    static final class Msg {
        byte type;
        /** Which of the two phones wrote it: 0 is the one that offered the pairing, 1 the one that agreed. */
        byte side;
        /** When it was written, in milliseconds since 1970. */
        long time;
        /** The fsend code, for CODE. */
        String code = "";
        /** The writer's device name. */
        String name = "";
        /** What is being sent, in a few words, for CODE. */
        String what = "";
    }

    /** HKDF-SHA256 with an empty salt: turns the pairing key into separate keys for separate jobs. */
    static byte[] hkdf(byte[] key, String info, int length) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
            byte[] prk = mac.doFinal(key);
            mac.init(new SecretKeySpec(prk, "HmacSHA256"));
            byte[] out = new byte[length], block = new byte[0], about = info.getBytes("UTF-8");
            for (int done = 0, n = 1; done < length; n++) {
                mac.update(block);
                mac.update(about);
                mac.update((byte) n);
                block = mac.doFinal();
                int take = Math.min(block.length, length - done);
                System.arraycopy(block, 0, out, done, take);
                done += take;
            }
            return out;
        } catch (Exception e) {
            throw new IllegalStateException(e);   // every Android phone has HMAC-SHA256
        }
    }

    /** The key messages are sealed with. */
    static byte[] lanKey(byte[] pairingKey) {
        return hkdf(pairingKey, "ssshare-wave v1 lan", 32);
    }

    /** The public label of a pairing, written at the front of its messages. */
    static byte[] tag(byte[] pairingKey) {
        return hkdf(pairingKey, "ssshare-wave v1 tag", TAG);
    }

    static byte[] seal(byte[] lanKey, byte[] tag, Msg m) {
        try {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(body);
            d.writeByte(m.type);
            d.writeByte(m.side);
            d.writeLong(m.time);
            d.writeUTF(cut(m.code, 24));
            d.writeUTF(cut(m.name, 60));
            d.writeUTF(cut(m.what, 120));
            byte[] nonce = new byte[NONCE];
            RANDOM.nextBytes(nonce);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(lanKey, "AES"), new GCMParameterSpec(128, nonce));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(MAGIC);
            out.write(tag);
            c.updateAAD(out.toByteArray());   // the front of the message cannot be swapped either
            out.write(nonce);
            out.write(c.doFinal(body.toByteArray()));
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The tag at the front of a message, or null if these bytes are not one of ours. */
    static byte[] tagOf(byte[] packet, int length) {
        if (packet == null || length < HEAD + NONCE + 16 || length > 1200) return null;
        for (int i = 0; i < MAGIC.length; i++) if (packet[i] != MAGIC[i]) return null;
        return Arrays.copyOfRange(packet, MAGIC.length, HEAD);
    }

    /** Opens a message. Null if it was sealed with another key, altered on the way, or malformed. */
    static Msg open(byte[] lanKey, byte[] packet, int length) {
        if (tagOf(packet, length) == null) return null;
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(lanKey, "AES"), new GCMParameterSpec(128, packet, HEAD, NONCE));
            c.updateAAD(packet, 0, HEAD);
            byte[] body = c.doFinal(packet, HEAD + NONCE, length - HEAD - NONCE);
            DataInputStream d = new DataInputStream(new ByteArrayInputStream(body));
            Msg m = new Msg();
            m.type = d.readByte();
            m.side = d.readByte();
            m.time = d.readLong();
            m.code = d.readUTF();
            m.name = d.readUTF();
            m.what = d.readUTF();
            if (m.type < CODE || m.type > GONE || (m.side != 0 && m.side != 1)) return null;
            return m;
        } catch (Exception e) {
            return null;
        }
    }

    private static String cut(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    private Seal() {
    }
}
