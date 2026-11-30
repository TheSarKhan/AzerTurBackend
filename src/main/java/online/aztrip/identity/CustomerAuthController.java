package online.aztrip.identity;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import online.aztrip.common.ClientInfo;
import online.aztrip.identity.AuthDtos.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
public class CustomerAuthController extends BaseAuthController {
  public CustomerAuthController(AuthService auth) {
    super(auth);
  }

  @Override
  protected UserType type() {
    return UserType.CUSTOMER;
  }

  @PostMapping("/register")
  @ResponseStatus(HttpStatus.CREATED)
  public AuthResponse register(@Valid @RequestBody RegisterRequest r, HttpServletRequest req) {
    return auth.registerCustomer(r, ClientInfo.from(req));
  }
}
