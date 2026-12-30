package dev.localvault.core;

import com.github.luben.zstd.Zstd;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.generators.HKDFBytesGenerator;
import org.bouncycastle.crypto.params.HKDFParameters;

final class Crypto {
  static final int KDF = 600000, MANIFEST_MAX = 64 << 20;
  static final SecureRandom RNG = new SecureRandom();

  static byte[] random(int n) {
    byte[] b = new byte[n];
    RNG.nextBytes(b);
    return b;
  }

  static byte[] utf(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  static byte[] derive(byte[] key, byte[] salt, byte[] info, int n) {
    var hkdf = new HKDFBytesGenerator(new SHA256Digest());
    hkdf.init(new HKDFParameters(key, salt, info));
    byte[] out = new byte[n];
    hkdf.generateBytes(out, 0, n);
    return out;
  }

  static byte[] password(char[] password, byte[] salt) throws IOException {
    var spec = new PBEKeySpec(password, salt, KDF, 256);
    try {
      return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
    } catch (GeneralSecurityException e) {
      throw new IOException("Key derivation failed", e);
    } finally {
      spec.clearPassword();
    }
  }

  static byte[] aes(int mode, byte[] key, byte[] nonce, byte[] aad, byte[] in) throws IOException {
    try {
      Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
      c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
      c.updateAAD(aad);
      return c.doFinal(in);
    } catch (GeneralSecurityException e) {
      throw new IOException("Authentication failed", e);
    } finally {
      Arrays.fill(key, (byte) 0);
    }
  }

  static MessageDigest sha() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static String hex(byte[] b) {
    return HexFormat.of().formatHex(b);
  }

  static String id(byte[] key, byte[] b) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key, "HmacSHA256"));
      return hex(mac.doFinal(b));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  // Header fields are big-endian. Object ID is ASCII, length fixed by type.
  static byte[] seal(byte[] master, UUID vault, String id, boolean blob, byte[] plain)
      throws IOException {
    byte[] data = plain;
    if (blob) {
      byte[] compressed = Zstd.compress(plain, 3);
      if (compressed.length <= plain.length - 32) data = compressed;
    }
    byte[] salt = random(32), nonce = random(12);
    byte[] header =
        ByteBuffer.allocate(4 + 3 + id.length() + 8 + 44)
            .putInt(0x4c564531)
            .put((byte) 1)
            .put((byte) (blob ? 1 : 2))
            .put(utf(id))
            .put((byte) (data == plain ? 0 : 1))
            .putInt(plain.length)
            .putInt(data.length + 16)
            .put(salt)
            .put(nonce)
            .array();
    byte[] cipher =
        aes(Cipher.ENCRYPT_MODE, objectKey(master, salt, vault, id, blob), nonce, header, data);
    return ByteBuffer.allocate(header.length + cipher.length).put(header).put(cipher).array();
  }

  static byte[] objectKey(byte[] key, byte[] salt, UUID vault, String id, boolean blob) {
    return derive(key, salt, utf((blob ? "blob/" : "manifest/") + vault + "/" + id), 32);
  }

  static byte[] open(byte[] master, UUID vault, String id, boolean blob, byte[] enc)
      throws IOException {
    int hlen = 59 + id.length();
    if (enc.length < hlen + 16) throw new IOException("Truncated envelope");
    ByteBuffer b = ByteBuffer.wrap(enc);
    if (b.getInt() != 0x4c564531 || b.get() != 1 || b.get() != (blob ? 1 : 2))
      throw new IOException("Invalid envelope");
    byte[] oid = new byte[id.length()];
    b.get(oid);
    if (!Arrays.equals(utf(id), oid)) throw new IOException("Object ID mismatch");
    int codec = b.get(), n = b.getInt(), clen = b.getInt(), max = blob ? Chunker.MAX : MANIFEST_MAX;
    if (n < 0
        || n > max
        || clen != enc.length - hlen
        || clen > max + 16
        || (codec != 0 && !(blob && codec == 1))
        || (codec == 0 && clen != n + 16))
      throw new IOException("Invalid envelope lengths or codec");
    byte[] salt = new byte[32], nonce = new byte[12];
    b.get(salt).get(nonce);
    byte[] payload =
        aes(
            Cipher.DECRYPT_MODE,
            objectKey(master, salt, vault, id, blob),
            nonce,
            Arrays.copyOf(enc, hlen),
            Arrays.copyOfRange(enc, hlen, enc.length));
    if (codec == 0) return payload;
    byte[] out = new byte[n];
    try {
      if (Zstd.decompressByteArray(out, 0, n, payload, 0, payload.length) != n)
        throw new IOException("Invalid decompressed length");
    } catch (RuntimeException e) {
      throw new IOException("Invalid compressed block", e);
    }
    return out;
  }
}
