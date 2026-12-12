package online.aztrip.common;

/** The limits on one request's party, for bookings and travel requests alike. */
public final class Travelers {
  public static final int MAX = 9;

  private Travelers() {}

  public static void check(int adults, int children, int infants) {
    if (adults < 1) throw ApiException.invalid("adults", "ADULT_REQUIRED", "Ən azı 1 böyük olmalıdır");
    if (adults + children + infants > MAX) throw ApiException.invalid("adults", "TOO_MANY_TRAVELERS", "Bir sorğuda ən çox " + MAX + " səyahətçi ola bilər");
    if (infants > adults) throw ApiException.invalid("infants", "TOO_MANY_INFANTS", "Körpə sayı böyüklərin sayından çox ola bilməz");
  }
}
