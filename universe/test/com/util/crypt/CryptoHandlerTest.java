package com.util.crypt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.junit.jupiter.api.Test;

/** The 2020 coursework ciphers. Not for real secrets; these tests pin down what they do. */
@org.junit.jupiter.api.extension.ExtendWith(com.testkit.JBendExtension.class)
class CryptoHandlerTest {

    private final CryptoHandler c = new CryptoHandler();
    private static final byte[] KEY = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] IV = "fedcba9876543210".getBytes(StandardCharsets.US_ASCII);

    @Test
    void xorIsItsOwnInverseAndRepeatsTheKey() {
        byte[] p = "attack at dawn".getBytes();
        byte[] k = {1, 2, 3};
        byte[] enc = c.xor(p, k);
        assertFalse(Arrays.equals(p, enc));
        assertArrayEquals(p, c.xor(enc, k));
        assertEquals((byte) ('a' ^ 1), enc[0]);
        assertEquals((byte) ('a' ^ 1), enc[3], "the key wraps around");
    }

    @Test
    void xorWithAnEmptyKeyUsesTheBuiltInOne() {
        assertEquals(3, c.xor("xyz".getBytes(), new byte[0]).length);
    }

    @Test
    void blockCipherRoundTrips() {
        byte[] m = "sixteen bytes!!!".getBytes();
        byte[] enc = c.cipherBlockEnc(m, KEY);
        assertFalse(Arrays.equals(m, enc));
        assertArrayEquals(m, c.cipherBlockDec(enc, KEY));
        byte[] tooLong = new byte[20];
        assertArrayEquals(tooLong, c.cipherBlockEnc(tooLong, KEY), "a block longer than the key passes through");
        assertArrayEquals(tooLong, c.cipherBlockDec(tooLong, KEY));
    }

    @Test
    void cbcRoundTripsMessagesOfAnyLength() {
        for (String s : new String[]{"", "a", "exactly 16 bytes", "a longer message that spans several blocks of sixteen"}) {
            byte[] m = s.getBytes(StandardCharsets.US_ASCII);
            byte[] enc = c.cbcEncrypt(m, KEY, IV);
            assertEquals(0, enc.length % 16);
            assertArrayEquals(m, c.cbcDecrypt(enc, KEY, IV), s);
        }
    }

    @Test
    void cbcChainsBlocks() {
        byte[] m = "same block here!same block here!".getBytes();
        byte[] enc = c.cbcEncrypt(m, KEY, IV);
        assertFalse(Arrays.equals(Arrays.copyOfRange(enc, 16, 32), Arrays.copyOfRange(enc, 32, 48)), "equal plaintext blocks encrypt differently");
    }

    @Test
    void rsaWithSmallPrimes() {
        int p = 199, q = 193;
        int e = c.find_e_value(p, q);
        assertEquals(5, e);
        assertEquals((p - 1) * (q - 1), c.find_theta_value(p, q));
        int d = c.privateKey(e, p, q);
        assertEquals(1, (e * d) % c.find_theta_value(p, q));
        byte[] m = "Hello, RSA".getBytes(StandardCharsets.US_ASCII);
        byte[] enc = c.rsaEncrypt(e, (long) p * q, m);
        assertEquals(m.length * 4, enc.length);
        assertArrayEquals(m, c.rsaDecrypt(p, q, enc));
    }

    @Test
    void noPrivateKeyWithoutAnInverse() {
        assertEquals(0, c.privateKey(2, 5, 7), "2 shares a factor with (5-1)(7-1)");
        assertEquals(0, c.find_e_value(2, 2));
    }

    @Test
    void gcdAndLcm() {
        assertEquals(6, CryptoHandler.gcd(54, 24));
        assertEquals(6, CryptoHandler.gcd(-54, 24));
        assertEquals(7, CryptoHandler.gcd(0, 7));
        assertEquals(1, CryptoHandler.gcd(17, 4));
        assertEquals(36, CryptoHandler.lcm(12, 18));
        assertEquals(36, CryptoHandler.lcm(-12, 18));
        assertEquals(0, CryptoHandler.lcm(0, 5));
    }

    @Test
    void hexConversions() {
        byte[] b = {0, 15, (byte) 255, 16};
        assertEquals("00 0F FF 10", c.bytesToHex(b));
        assertArrayEquals(b, c.hexToBytes("00 0F FF 10"));
        assertArrayEquals(b, c.hexToBytes(c.bytesToHex(b)));
    }

    @Test
    void elGamalProducesTwoBytesPerByte() {
        // marked unfinished in the source; only its shape is checked
        assertEquals(6, c.elGamalEncrypt(2, new byte[]{1, 2, 3}).length);
        assertEquals(2, c.elGamalDecrypt(new byte[]{9, 1, 9, 2}).length);
    }
}
