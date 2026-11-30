package online.aztrip.company;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CompanyRepository extends JpaRepository<Company, UUID> {
  boolean existsBySlug(String slug);

  Optional<Company> findBySlugAndStatus(String slug, String status);
}
