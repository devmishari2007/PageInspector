package com.defha.pageinspector;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.Charset;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Cipher;

/**
 * ADB wire protocol + RSA host key over a plain TCP Socket. Pure Java,
 * JVM-testable. The RSA key is this app's own, generated once and kept
 * in private storage; the device owner's RSA prompt acceptance is the
 * consent. No Wireless Debugging pairing (SPAKE2/TLS) in v1.2.
 */
public final class AdbWire {
    private AdbWire() {}

public static final class Proto {

    public static final Charset UTF8 = Charset.forName("UTF-8");

    public static final int A_CNXN = 0x4e584e43; // "CNXN"
    public static final int A_AUTH = 0x48545541; // "AUTH"
    public static final int A_OPEN = 0x4e45504f; // "OPEN"
    public static final int A_OKAY = 0x59414b4f; // "OKAY"
    public static final int A_CLSE = 0x45534c43; // "CLSE"
    public static final int A_WRTE = 0x45545257; // "WRTE"

    public static final int AUTH_TOKEN = 1;
    public static final int AUTH_SIGNATURE = 2;
    public static final int AUTH_RSAPUBLICKEY = 3;

    public static final int ADB_VERSION = 0x01000000;
    public static final int MAX_DATA = 262144;
    /** Sanity cap for a single incoming payload. */
    public static final int MAX_PAYLOAD = 1024 * 1024;

    public static final int TCP_PORT = 5555;

    private Proto() {
    }

    public static final class Packet {
        public final int command;
        public final int arg0;
        public final int arg1;
        public final byte[] payload;

        public Packet(int command, int arg0, int arg1, byte[] payload) {
            this.command = command;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.payload = payload == null ? new byte[0] : payload;
        }

        public String payloadText() {
            return new String(payload, UTF8);
        }

        @Override
        public String toString() {
            return commandName(command) + " arg0=" + arg0 + " arg1=" + arg1
                    + " len=" + payload.length;
        }
    }

    public static final class Header {
        public final int command;
        public final int arg0;
        public final int arg1;
        public final int dataLen;
        public final int dataCheck;
        public final int magic;

        Header(int command, int arg0, int arg1, int dataLen, int dataCheck, int magic) {
            this.command = command;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.dataLen = dataLen;
            this.dataCheck = dataCheck;
            this.magic = magic;
        }

        public boolean magicOk() {
            return magic == (command ^ 0xffffffff);
        }
    }

    public static int checksum(byte[] data) {
        return checksum(data, 0, data == null ? 0 : data.length);
    }

    public static int checksum(byte[] data, int off, int len) {
        int sum = 0;
        for (int i = off; i < off + len; i++) {
            sum += data[i] & 0xff;
        }
        return sum;
    }

    private static void putLe32(byte[] out, int off, int v) {
        out[off] = (byte) v;
        out[off + 1] = (byte) (v >>> 8);
        out[off + 2] = (byte) (v >>> 16);
        out[off + 3] = (byte) (v >>> 24);
    }

    private static int getLe32(byte[] in, int off) {
        return (in[off] & 0xff)
                | ((in[off + 1] & 0xff) << 8)
                | ((in[off + 2] & 0xff) << 16)
                | ((in[off + 3] & 0xff) << 24);
    }

    /** The 24-byte header alone (sent as its own bulk write, like AOSP adb). */
    public static byte[] encodeHeader(Packet p) {
        byte[] out = new byte[24];
        putLe32(out, 0, p.command);
        putLe32(out, 4, p.arg0);
        putLe32(out, 8, p.arg1);
        putLe32(out, 12, p.payload.length);
        putLe32(out, 16, checksum(p.payload));
        putLe32(out, 20, p.command ^ 0xffffffff);
        return out;
    }

    public static byte[] encode(Packet p) {
        byte[] out = new byte[24 + p.payload.length];
        System.arraycopy(encodeHeader(p), 0, out, 0, 24);
        System.arraycopy(p.payload, 0, out, 24, p.payload.length);
        return out;
    }

    /** @param buf at least 24 bytes. */
    public static Header decodeHeader(byte[] buf) {
        if (buf == null || buf.length < 24) {
            throw new IllegalArgumentException("header too short");
        }
        return new Header(getLe32(buf, 0), getLe32(buf, 4), getLe32(buf, 8),
                getLe32(buf, 12), getLe32(buf, 16), getLe32(buf, 20));
    }

    public static String commandName(int command) {
        switch (command) {
            case A_CNXN: return "CNXN";
            case A_AUTH: return "AUTH";
            case A_OPEN: return "OPEN";
            case A_OKAY: return "OKAY";
            case A_CLSE: return "CLSE";
            case A_WRTE: return "WRTE";
            default:
                StringBuilder sb = new StringBuilder(4);
                for (int i = 0; i < 4; i++) {
                    int c = (command >>> (8 * i)) & 0xff;
                    sb.append(c >= 32 && c < 127 ? (char) c : '?');
                }
                return sb.toString();
        }
    }

    /** Host banner payload: deliberately claims no features we do not implement. */
    public static byte[] hostBanner() {
        return "host::\0".getBytes(UTF8);
    }

    /**
     * Parses a device CNXN banner such as
     * "device::ro.product.name=x;ro.product.model=y;ro.product.device=z;features=..."
     * into key/value pairs. The leading "device::" (or "host::") is dropped.
     */
    public static Map<String, String> parseBanner(String banner) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (banner == null) {
            return out;
        }
        String s = banner.replace("\0", "").trim();
        int sep = s.indexOf("::");
        if (sep >= 0) {
            out.put("_type", s.substring(0, sep));
            s = s.substring(sep + 2);
        }
        for (String part : s.split(";")) {
            int eq = part.indexOf('=');
            if (eq > 0) {
                out.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
            } else if (!part.trim().isEmpty()) {
                out.put(part.trim(), "");
            }
        }
        return out;
    }

        /** NUL-terminated destination payload for OPEN. */
        public static byte[] openPayload(String destination) {
            return (destination + "\0").getBytes(UTF8);
        }
    }

public static final class Keys {

    /** SHA-1 DigestInfo prefix: SEQUENCE{ SEQUENCE{ OID sha1, NULL }, OCTET STRING } */
    static final byte[] SHA1_DIGEST_INFO_PREFIX = {
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02,
            0x1a, 0x05, 0x00, 0x04, 0x14
    };

    private Keys() {
    }

    public static KeyPair generate() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        return gen.generateKeyPair();
    }

    public static void save(KeyPair pair, File privateFile, File publicFile) throws IOException {
        writeAll(privateFile, pair.getPrivate().getEncoded()); // PKCS#8
        writeAll(publicFile, pair.getPublic().getEncoded());   // X.509
    }

    public static KeyPair load(File privateFile, File publicFile) throws Exception {
        KeyFactory kf = KeyFactory.getInstance("RSA");
        PrivateKey priv = kf.generatePrivate(
                new PKCS8EncodedKeySpec(readAll(privateFile)));
        PublicKey pub = kf.generatePublic(
                new X509EncodedKeySpec(readAll(publicFile)));
        return new KeyPair(pub, priv);
    }

    /** Loads the stored pair, generating and storing one on first use. */
    public static KeyPair loadOrCreate(File dir) throws Exception {
        File priv = new File(dir, "adbkey.pkcs8");
        File pub = new File(dir, "adbkey.pub");
        if (priv.isFile() && pub.isFile()) {
            try {
                return load(priv, pub);
            } catch (Exception e) {
                // Corrupt/partial key files: fall through and regenerate.
                // The second device will simply ask to authorize again.
            }
        }
        KeyPair pair = generate();
        save(pair, priv, pub);
        return pair;
    }

    /**
     * Signs an AUTH token the way adbd expects: RSA PKCS#1 v1.5 over
     * DigestInfo(SHA-1) || token, where the token itself is the 20-byte
     * SHA-1 digest adbd generated (it is not hashed again).
     */
    public static byte[] signToken(PrivateKey privateKey, byte[] token) throws Exception {
        int keyBytes = ((RSAPrivateKey) privateKey).getModulus().bitLength() / 8;
        int digestInfoLen = SHA1_DIGEST_INFO_PREFIX.length + token.length;
        byte[] block = new byte[keyBytes];
        block[0] = 0x00;
        block[1] = 0x01;
        int psLen = keyBytes - digestInfoLen - 3;
        for (int i = 0; i < psLen; i++) {
            block[2 + i] = (byte) 0xff;
        }
        block[2 + psLen] = 0x00;
        System.arraycopy(SHA1_DIGEST_INFO_PREFIX, 0, block, 3 + psLen,
                SHA1_DIGEST_INFO_PREFIX.length);
        System.arraycopy(token, 0, block, 3 + psLen + SHA1_DIGEST_INFO_PREFIX.length,
                token.length);

        Cipher cipher = Cipher.getInstance("RSA/ECB/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, privateKey);
        return cipher.doFinal(block);
    }

    /**
     * Android's RSAPublicKey struct (524 bytes for RSA-2048):
     *   uint32 len (modulus size in 32-bit words = 64)
     *   uint32 n0inv = -n[0]^-1 mod 2^32
     *   uint32 n[64]  modulus, little-endian words
     *   uint32 rr[64] (2^4096 mod n), little-endian words
     *   int32  exponent
     */
    public static byte[] androidPublicKeyStruct(PublicKey publicKey) {
        RSAPublicKey rsa = (RSAPublicKey) publicKey;
        BigInteger n = rsa.getModulus();
        int exponent = rsa.getPublicExponent().intValue();
        int words = 64;

        byte[] out = new byte[4 + 4 + words * 4 + words * 4 + 4];
        putLe32(out, 0, words);

        long n0 = n.longValue() & 0xffffffffL;
        long inv = modInverse32(n0);
        long n0inv = (-inv) & 0xffffffffL;
        putLe32(out, 4, (int) n0inv);

        writeLittleEndian(out, 8, n, words * 4);
        BigInteger rr = BigInteger.ONE.shiftLeft(4096).mod(n);
        writeLittleEndian(out, 8 + words * 4, rr, words * 4);
        putLe32(out, 8 + words * 8, exponent);
        return out;
    }

    /** AUTH arg0=3 payload: Base64(struct) + " pageinspector@android\0". */
    public static byte[] androidPublicKeyPayload(PublicKey publicKey) {
        String b64 = Base64.getEncoder().encodeToString(androidPublicKeyStruct(publicKey));
        return (b64 + " pageinspector@android\0").getBytes(Proto.UTF8);
    }

    /** Inverse of an odd number modulo 2^32, via Newton iteration. */
    static long modInverse32(long a) {
        long inv = 1;
        for (int i = 0; i < 5; i++) {
            inv = (inv * (2 - a * inv)) & 0xffffffffL;
        }
        return inv;
    }

    private static void putLe32(byte[] out, int off, int v) {
        out[off] = (byte) v;
        out[off + 1] = (byte) (v >>> 8);
        out[off + 2] = (byte) (v >>> 16);
        out[off + 3] = (byte) (v >>> 24);
    }

    private static void writeLittleEndian(byte[] out, int off, BigInteger value, int len) {
        byte[] be = value.toByteArray(); // big-endian, may have a leading zero
        for (int i = 0; i < len; i++) {
            int idx = be.length - 1 - i;
            out[off + i] = idx >= 0 ? be[idx] : 0;
        }
    }

    private static void writeAll(File f, byte[] data) throws IOException {
        FileOutputStream fos = new FileOutputStream(f);
        try {
            fos.write(data);
            fos.flush();
        } finally {
            fos.close();
        }
    }

    private static byte[] readAll(File f) throws IOException {
        FileInputStream fis = new FileInputStream(f);
        try {
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            while (off < buf.length) {
                int r = fis.read(buf, off, buf.length - off);
                if (r < 0) {
                    break;
                }
                off += r;
            }
            if (off != buf.length) {
                throw new IOException("short read on " + f.getName());
            }
            return buf;
        } finally {
            fis.close();
        }
    }

}
}
