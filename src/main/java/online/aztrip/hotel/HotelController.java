package online.aztrip.hotel;

import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.hotel.HotelService.HotelRequest;
import online.aztrip.hotel.HotelService.HotelView;
import online.aztrip.hotel.HotelService.Place;
import online.aztrip.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/business/hotels")
@RequiredArgsConstructor
public class HotelController {
  private final HotelService hotels;

  @GetMapping
  @PreAuthorize("hasAuthority('services.view')")
  public List<HotelView> search(@RequestParam(required = false) String q) {
    return hotels.search(CurrentUser.companyId(), q);
  }

  @GetMapping("/places")
  @PreAuthorize("hasAuthority('services.update')")
  public List<Place> places(@RequestParam String q, @RequestParam UUID cityId) {
    return hotels.findPlaces(q, cityId);
  }

  @GetMapping("/{id}")
  @PreAuthorize("hasAuthority('services.view')")
  public HotelView get(@PathVariable UUID id) {
    return hotels.get(CurrentUser.companyId(), id);
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @PreAuthorize("hasAuthority('services.create')")
  public HotelView create(@Valid @RequestBody HotelRequest r) {
    return hotels.create(CurrentUser.companyId(), r);
  }

  @PutMapping("/{id}")
  @PreAuthorize("hasAuthority('services.update')")
  public HotelView update(@PathVariable UUID id, @Valid @RequestBody HotelRequest r) {
    return hotels.update(CurrentUser.companyId(), id, r);
  }
}
