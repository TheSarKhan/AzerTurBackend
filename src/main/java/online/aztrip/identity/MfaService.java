package online.aztrip.identity;

import java.nio.ByteBuffer;
import java.security.SecureRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/** RFC 6238 time based one-time passwords (SHA-1, 6 digits, 30 second step). */
@Component
public class MfaService {
  private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

  public String newSecret() {
    byte[] bytes = new byte[20];
    new SecureRandom().nextBytes(bytes);
    return base32(bytes);
  }

  public String otpAuthUri(String account, String secret) {
    return "otpauth://totp/AzTrip:" + java.net.URLEncoder.encode(account, java.nio.charset.StandardCharsets.UTF_8)
        + "?secret=" + secret + "&issuer=AzTrip&digits=6&period=30";
  }

  public boolean verify(String secret, String code) {
    if (secret == null || code == null || !code.matches("\\d{6}")) return false;
    long step = System.currentTimeMillis() / 30_000L;
    for (long s = step - 1; s <= step + 1; s++) {
      if (totp(secret, s).equals(code)) return true;
    }
    return false;
  }

  private String totp(String secret, long counter) {
    try {
      byte[] key = decodeBase32(secret);
      Mac mac = Mac.getInstance("HmacSHA1");
      mac.init(new SecretKeySpec(key, "HmacSHA1"));
      byte[] hash = mac.doFinal(ByteBuffer.allocate(8).putLong(counter).array());
      int offset = hash[hash.length - 1] & 0x0F;
      int binary =
          ((hash[offset] & 0x7F) << 24) | ((hash[offset + 1] & 0xFF) << 16) | ((hash[offset + 2] & 0xFF) << 8) | (hash[offset + 3] & 0xFF);
      return String.format("%06d", binary % 1_000_000);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static String base32(byte[] data) {
    StringBuilder out = new StringBuilder();
    int buffer = 0;
    int bits = 0;
    for (byte b : data) {
      buffer = (buffer << 8) | (b & 0xFF);
      bits += 8;
      while (bits >= 5) {
        out.append(ALPHABET.charAt((buffer >> (bits - 5)) & 31));
        bits -= 5;
      }
    }
    if (bits > 0) out.append(ALPHABET.charAt((buffer << (5 - bits)) & 31));
    return out.toString();
  }

  private static byte[] decodeBase32(String s) {
    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
    int buffer = 0;
    int bits = 0;
    for (char c : s.toUpperCase().toCharArray()) {
      int v = ALPHABET.indexOf(c);
      if (v < 0) continue;
      buffer = (buffer << 5) | v;
      bits += 5;
      if (bits >= 8) {
        out.write((buffer >> (bits - 8)) & 0xFF);
        bits -= 8;
      }
    }
    return out.toByteArray();
  }
}
