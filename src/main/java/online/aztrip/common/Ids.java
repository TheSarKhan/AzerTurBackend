package online.aztrip.common;

import java.security.SecureRandom;
import java.util.UUID;

public final class Ids {
  private Ids() {}

  private static final SecureRandom RANDOM = new SecureRandom();

  /** UUID version 7: millisecond timestamp prefix keeps B-tree inserts append-mostly. */
  public static UUID next() {
    long ts = System.currentTimeMillis();
    byte[] rnd = new byte[10];
    RANDOM.nextBytes(rnd);
    long msb = (ts << 16) | 0x7000L | ((rnd[0] & 0x0FL) << 8) | (rnd[1] & 0xFFL);
    long lsb = 0x8000000000000000L | ((rnd[2] & 0x3FL) << 56);
    for (int i = 3; i < 10; i++) lsb |= (rnd[i] & 0xFFL) << (8 * (9 - i));
    return new UUID(msb, lsb);
  }
}
