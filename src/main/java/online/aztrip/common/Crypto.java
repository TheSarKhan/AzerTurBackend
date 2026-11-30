package online.aztrip.common;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/** Token generation, hashing and AES-GCM encryption for sensitive fields. */
@Component
public class Crypto {
  private static final SecureRandom RANDOM = new SecureRandom();
  private final SecretKeySpec fieldKey;

  public Crypto(AppProperties props) {
    String configured = props.getSecurity().getFieldKey();
    byte[] key;
    if (configured == null || configured.isBlank()) {
      // Deterministic fallback only for local development and tests; production must set the key.
      key = sha256Bytes("aztrip-dev-field-key");
    } else {
      key = Base64.getDecoder().decode(configured);
      if (key.length != 32) throw new IllegalStateException("FIELD_ENCRYPTION_KEY must be 32 bytes, base64 encoded");
    }
    this.fieldKey = new SecretKeySpec(key, "AES");
  }

  public static String randomToken(int bytes) {
    byte[] b = new byte[bytes];
    RANDOM.nextBytes(b);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
  }

  public static String sha256(String value) {
    return HexFormat.of().formatHex(sha256Bytes(value));
  }

  private static byte[] sha256Bytes(String value) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  public static boolean constantTimeEquals(String a, String b) {
    return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
  }

  public String encrypt(String plain) {
    if (plain == null) return null;
    try {
      byte[] iv = new byte[12];
      RANDOM.nextBytes(iv);
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, fieldKey, new GCMParameterSpec(128, iv));
      byte[] enc = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
      return Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + enc.length).put(iv).put(enc).array());
    } catch (Exception e) {
      throw new IllegalStateException("Encryption failed", e);
    }
  }

  public String decrypt(String encrypted) {
    if (encrypted == null) return null;
    try {
      byte[] all = Base64.getDecoder().decode(encrypted);
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, fieldKey, new GCMParameterSpec(128, all, 0, 12));
      return new String(cipher.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
    } catch (Exception e) {
      throw new IllegalStateException("Decryption failed", e);
    }
  }
}
