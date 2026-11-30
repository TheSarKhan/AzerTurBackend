package online.aztrip;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@org.springframework.boot.context.properties.EnableConfigurationProperties(online.aztrip.common.AppProperties.class)
public class AzTripApplication {
  public static void main(String[] args) {
    SpringApplication.run(AzTripApplication.class, args);
  }
}
