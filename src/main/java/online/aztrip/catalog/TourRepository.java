package online.aztrip.catalog;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TourRepository extends JpaRepository<Tour, UUID> {
  Optional<Tour> findByIdAndCompanyId(UUID id, UUID companyId);

  boolean existsBySlug(String slug);
}
