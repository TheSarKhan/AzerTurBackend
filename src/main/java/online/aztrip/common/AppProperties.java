package online.aztrip.common;

import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "app")
public class AppProperties {
  private Urls urls = new Urls();
  private List<String> corsOrigins = new ArrayList<>();
  private Security security = new Security();
  private BootstrapAdmin bootstrapAdmin = new BootstrapAdmin();
  private Dev dev = new Dev();
  private Storage storage = new Storage();
  private Mail mail = new Mail();
  private RateLimit rateLimit = new RateLimit();
  private Google google = new Google();

  @Getter @Setter
  public static class Urls {
    private String marketplace = "https://aztrip.online";
    private String business = "https://business.aztrip.online";
    private String admin = "https://admin.aztrip.online";
    private String api = "https://api.aztrip.online";
  }

  @Getter @Setter
  public static class Security {
    private String jwtSecret = "";
    private String fieldKey = "";
    private int accessTokenMinutes = 15;
    private int refreshTokenDays = 30;
    private int maxFailedLogins = 5;
    private int lockoutMinutes = 15;
    private boolean adminMfaRequired = false;
  }

  @Getter @Setter
  public static class BootstrapAdmin {
    private String email = "";
    private String password = "";
    private String name = "Platform Admin";
  }

  @Getter @Setter
  public static class Dev {
    private boolean autoApprove = false;
    private boolean seedSampleData = false;
    /** The old self-service company sign-up (the panel is opened at once). The site sends applications instead. */
    private boolean partnerSignup = false;
  }

  @Getter @Setter
  public static class Storage {
    private String type = "local";
    private String localPath = "./data/files";
    private String publicBaseUrl = "https://cdn.aztrip.online";
  }

  @Getter @Setter
  public static class Mail {
    private boolean enabled = false;
    private String from = "no-reply@aztrip.online";
  }

  @Getter @Setter
  public static class Google {
    private String clientId = "";
  }

  @Getter @Setter
  public static class RateLimit {
    private boolean enabled = true;
  }
}
