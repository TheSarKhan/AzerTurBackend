package online.aztrip.common;

import java.math.BigInteger;

public final class Iban {
  private Iban() {}

  public static String normalize(String iban) {
    return iban == null ? null : iban.replaceAll("\\s+", "").toUpperCase();
  }

  /** ISO 13616 mod-97 check; Azerbaijani IBANs additionally have exactly 28 characters. */
  public static boolean valid(String raw) {
    String iban = normalize(raw);
    if (iban == null || !iban.matches("[A-Z]{2}\\d{2}[A-Z0-9]{11,30}")) return false;
    if (iban.startsWith("AZ") && iban.length() != 28) return false;
    String rearranged = iban.substring(4) + iban.substring(0, 4);
    StringBuilder digits = new StringBuilder();
    for (char c : rearranged.toCharArray()) digits.append(Character.isDigit(c) ? String.valueOf(c) : String.valueOf(c - 'A' + 10));
    return new BigInteger(digits.toString()).mod(BigInteger.valueOf(97)).intValue() == 1;
  }
}
