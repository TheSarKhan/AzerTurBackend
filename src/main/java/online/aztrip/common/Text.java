package online.aztrip.common;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

public final class Text {
  private Text() {}

  private static final Pattern DIACRITICS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");
  private static final Pattern NON_SLUG = Pattern.compile("[^a-z0-9]+");

  /** Lower-cases and folds Azerbaijani/Turkish letters so searches work without special keyboards. */
  public static String fold(String value) {
    if (value == null) return "";
    String s = value.trim().toLowerCase(Locale.ROOT);
    StringBuilder b = new StringBuilder(s.length());
    for (char c : s.toCharArray()) {
      switch (c) {
        case 'ə' -> b.append('e');
        case 'ı' -> b.append('i');
        case 'ö' -> b.append('o');
        case 'ü' -> b.append('u');
        case 'ş' -> b.append('s');
        case 'ç' -> b.append('c');
        case 'ğ' -> b.append('g');
        default -> b.append(c);
      }
    }
    String n = Normalizer.normalize(b.toString(), Normalizer.Form.NFD);
    return DIACRITICS.matcher(n).replaceAll("").replace("i̇", "i");
  }

  public static String slugify(String value) {
    String s = NON_SLUG.matcher(fold(value)).replaceAll("-");
    s = s.replaceAll("^-+|-+$", "");
    return s.isEmpty() ? "item" : (s.length() > 90 ? s.substring(0, 90).replaceAll("-+$", "") : s);
  }

  public static String email(String value) {
    return value == null ? null : value.trim().toLowerCase(Locale.ROOT);
  }

  /** Keeps digits and a leading plus, so the same number typed differently matches. */
  public static String phone(String value) {
    if (value == null) return null;
    String v = value.trim();
    boolean plus = v.startsWith("+");
    String digits = v.replaceAll("\\D", "");
    if (digits.isEmpty()) return null;
    if (!plus && digits.startsWith("00")) {
      digits = digits.substring(2);
      plus = true;
    }
    if (!plus && digits.startsWith("0") && digits.length() == 10) {
      digits = "994" + digits.substring(1);
      plus = true;
    }
    if (!plus && digits.length() == 9) {
      digits = "994" + digits;
      plus = true;
    }
    if (!plus && digits.startsWith("994") && digits.length() == 12) plus = true; // "994501234567" typed without the plus
    return (plus ? "+" : "") + digits;
  }

  /** Trims and collapses inner whitespace, so "Əli   Məmmədov " and "Əli Məmmədov" are one name. */
  public static String name(String value) {
    return value == null ? null : value.trim().replaceAll("\\s+", " ");
  }

  /** Normalised phone, or a field error when what was typed cannot be a real number (e.g. "12345"). Empty input stays null. */
  public static String requirePhone(String field, String value) {
    String p = phone(value);
    if (p == null) return null;
    if (!p.matches("\\+\\d{8,15}")) throw ApiException.invalid(field, "INVALID_PHONE", "Telefon nömrəsi düzgün deyil. Nümunə: +994 50 123 45 67");
    return p;
  }

  /** A birth date must lie between 120 years ago and `minAge` years ago; null stays null. */
  public static java.time.LocalDate requireBirthDate(String field, java.time.LocalDate value, int minAge) {
    if (value == null) return null;
    var today = java.time.LocalDate.now();
    if (value.isAfter(today.minusYears(minAge)))
      throw ApiException.invalid(field, "INVALID_BIRTH_DATE", minAge > 0 ? "Müştəri ən azı " + minAge + " yaşında olmalıdır" : "Doğum tarixi gələcəkdə ola bilməz");
    if (value.isBefore(today.minusYears(120))) throw ApiException.invalid(field, "INVALID_BIRTH_DATE", "Doğum tarixi düzgün deyil");
    return value;
  }

  public static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.trim();
  }
}
