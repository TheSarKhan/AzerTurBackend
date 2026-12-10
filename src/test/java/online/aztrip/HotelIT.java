package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import online.aztrip.hotel.PlaceSearchClient;
import online.aztrip.support.MarketIT;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

class HotelIT extends MarketIT {
  @MockitoBean PlaceSearchClient places;

  @Test
  void aHotelIsAddedOnceAndShownOnTheTour() throws Exception {
    Company owner = approvedCompany("Otel Sahibi", "1111111111");
    Company other = approvedCompany("Başqa Şirkət", "2222222222");
    String photo = upload(owner.token(), "TOUR_MEDIA", PNG, "otel.png").get("$.id");

    var body = m("name", "Qəbələ Karvansaray Hotel", "cityId", cityId("qebele"), "stars", 4, "address", "Qəbələ", "latitude", 40.981400, "longitude", 47.845800, "photoFileIds", List.of(photo));
    var created = post("/api/v1/business/hotels", owner.token(), body);
    assertThat(created.status()).isEqualTo(201);
    String hotel = created.get("$.id");

    // the same hotel cannot be entered twice, whatever the spelling of Azerbaijani letters
    assertThat(post("/api/v1/business/hotels", other.token(), m("name", "qebele karvansaray hotel", "cityId", cityId("qebele"), "photoFileIds", List.of())).status()).isEqualTo(409);
    // another company finds it but cannot change it, nor use someone else's photo
    var found = get("/api/v1/business/hotels?q=karvan", other.token());
    assertThat(JsonPath.<List<String>>read(found.body(), "$[*].id")).containsExactly(hotel);
    assertThat(JsonPath.<Boolean>read(found.body(), "$[0].editable")).isFalse();
    assertThat(put("/api/v1/business/hotels/" + hotel, other.token(), body).status()).isEqualTo(403);
    assertThat(post("/api/v1/business/hotels", other.token(), m("name", "Başqa otel", "cityId", cityId("qebele"), "photoFileIds", List.of(photo))).status()).isEqualTo(422);
    // half a location is refused
    assertThat(post("/api/v1/business/hotels", owner.token(), m("name", "Yarımçıq", "cityId", cityId("qebele"), "latitude", 40.9, "photoFileIds", List.of())).status()).isEqualTo(422);

    String tour = publishedTour(owner, "Otelli tur", 10, "qebele");
    var rooms = put("/api/v1/business/tours/" + tour + "/rooms", owner.token(), List.of(m("name", "Qəbələ Karvansaray Hotel", "capacity", 2, "stars", 4, "hotelId", hotel)));
    assertThat(rooms.status()).isEqualTo(200);
    assertThat((String) rooms.get("$.rooms[0].hotelId")).isEqualTo(hotel);

    var editor = get("/api/v1/business/tours/" + tour, owner.token());
    String slug = editor.get("$.slug");
    var page = get("/api/v1/public/tours/" + slug, null);
    assertThat(page.status()).isEqualTo(200);
    assertThat((String) page.get("$.hotels[0].id")).isEqualTo(hotel);
    assertThat((String) page.get("$.hotels[0].photoFileIds[0]")).isEqualTo(photo);
    assertThat(get("/api/v1/public/files/" + photo, null).status()).isEqualTo(200);
  }

  @Test
  void looksUpAPlaceOnTheMap() throws Exception {
    Company c = approvedCompany("Xəritə Şirkəti", "3333333333");
    when(places.search(anyString(), anyString())).thenReturn("[{\"name\":\"Karvansaray\",\"display_name\":\"Karvansaray, Qəbələ\",\"lat\":\"40.9814000\",\"lon\":\"47.8458000\"}]");
    var found = get("/api/v1/business/hotels/places?q=Karvansaray&cityId=" + cityId("qebele"), c.token());
    assertThat(found.status()).isEqualTo(200);
    assertThat((String) found.get("$[0].name")).isEqualTo("Karvansaray");
    assertThat(((Number) found.get("$[0].latitude")).doubleValue()).isEqualTo(40.9814);

    when(places.search(anyString(), anyString())).thenThrow(new IllegalStateException("down"));
    assertThat(get("/api/v1/business/hotels/places?q=Karvansaray&cityId=" + cityId("qebele"), c.token()).status()).isEqualTo(503);
  }
}
