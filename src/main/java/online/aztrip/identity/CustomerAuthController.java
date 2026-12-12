package online.aztrip.identity;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import online.aztrip.common.ApiException;
import online.aztrip.common.ClientInfo;
import online.aztrip.file.FileService;
import online.aztrip.identity.AuthDtos.*;
import online.aztrip.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/auth")
public class CustomerAuthController extends BaseAuthController {
  private static final long MAX_AVATAR_BYTES = 5 * 1024 * 1024;

  private final GoogleTokenVerifier google;
  private final FileService files;

  private final GooglePictureFetcher pictures;

  public CustomerAuthController(AuthService auth, GoogleTokenVerifier google, FileService files, GooglePictureFetcher pictures) {
    super(auth);
    this.google = google;
    this.files = files;
    this.pictures = pictures;
  }

  @PostMapping(value = "/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public MeResponse uploadAvatar(@RequestParam("file") MultipartFile file) {
    if (file.getSize() > MAX_AVATAR_BYTES) throw ApiException.invalid("file", "FILE_TOO_LARGE", "Şəkil 5 MB-dan böyük ola bilməz");
    var user = CurrentUser.userId();
    return auth.setAvatar(user, files.upload(file, "AVATAR", null, user).id());
  }

  @DeleteMapping("/avatar")
  public MeResponse removeAvatar() {
    return auth.setAvatar(CurrentUser.userId(), null);
  }

  @PutMapping("/details")
  public MeResponse details(@Valid @RequestBody CustomerDetailsRequest r) {
    return auth.updateDetails(CurrentUser.userId(), r);
  }

  @Override
  protected UserType type() {
    return UserType.CUSTOMER;
  }

  @PostMapping("/check-email")
  public Map<String, Boolean> checkEmail(@Valid @RequestBody CheckEmailRequest r) {
    return auth.checkEmail(r.email());
  }

  /** The one sign-in window: customers get a session, company users a code for the company panel. */
  @PostMapping("/login/any")
  public SignInResponse loginAny(@Valid @RequestBody LoginRequest r, HttpServletRequest req) {
    return auth.signInAny(r, ClientInfo.from(req));
  }

  @GetMapping("/google")
  public Map<String, String> googleConfig() {
    return Map.of("clientId", google.clientId());
  }

  @PostMapping("/google")
  public AuthResponse google(@Valid @RequestBody GoogleLoginRequest r, HttpServletRequest req) {
    var identity = google.verify(r.credential());
    return withGooglePicture(auth.signInWithGoogle(identity, ClientInfo.from(req)), identity.picture());
  }

  @PostMapping("/google/link")
  public MeResponse connectGoogle(@Valid @RequestBody GoogleLoginRequest r) {
    return auth.connectGoogle(online.aztrip.security.CurrentUser.userId(), google.verify(r.credential()));
  }

  @DeleteMapping("/google/link")
  public MeResponse disconnectGoogle() {
    return auth.disconnectGoogle(online.aztrip.security.CurrentUser.userId());
  }

  /** Takes over the Google photo once: never on top of an own photo, and not again after the customer removed it. */
  private AuthResponse withGooglePicture(AuthResponse signedIn, String url) {
    var user = signedIn.me().user().id();
    if (auth.hasEverHadAvatar(user)) return signedIn;
    var data = pictures.fetch(url);
    if (data.isEmpty()) return signedIn;
    try {
      var me = auth.setAvatar(user, files.save(data.get(), "google.jpg", "AVATAR", null, user).id());
      return new AuthResponse(signedIn.accessToken(), signedIn.accessTokenExpiresAt(), signedIn.refreshToken(), signedIn.refreshTokenExpiresAt(), me);
    } catch (ApiException e) {
      return signedIn; // not a picture format we keep
    }
  }

  @PostMapping("/register")
  @ResponseStatus(HttpStatus.CREATED)
  public AuthResponse register(@Valid @RequestBody RegisterRequest r, HttpServletRequest req) {
    return auth.registerCustomer(r, ClientInfo.from(req));
  }
}
