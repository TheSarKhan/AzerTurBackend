package online.aztrip.geo;

import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/public/geo")
public class GeoController {
  private final GeoService geo;

  public GeoController(GeoService geo) {
    this.geo = geo;
  }

  @GetMapping("/countries")
  public List<GeoService.Country> countries() {
    return geo.countries();
  }

  @GetMapping("/cities")
  public List<String> cities(@RequestParam String country) {
    return geo.cities(country);
  }
}
