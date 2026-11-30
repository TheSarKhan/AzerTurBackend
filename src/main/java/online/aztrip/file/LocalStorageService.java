package online.aztrip.file;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import online.aztrip.common.AppProperties;
import org.springframework.stereotype.Service;

@Service
public class LocalStorageService implements StorageService {
  private final Path root;

  public LocalStorageService(AppProperties props) {
    this.root = Path.of(props.getStorage().getLocalPath()).toAbsolutePath().normalize();
  }

  private Path resolve(String key) {
    Path p = root.resolve(key).normalize();
    if (!p.startsWith(root)) throw new IllegalArgumentException("Invalid storage key");
    return p;
  }

  @Override
  public void put(String key, InputStream data) throws IOException {
    Path target = resolve(key);
    Files.createDirectories(target.getParent());
    Files.copy(data, target, StandardCopyOption.REPLACE_EXISTING);
  }

  @Override
  public InputStream open(String key) throws IOException {
    return Files.newInputStream(resolve(key));
  }

  @Override
  public void delete(String key) throws IOException {
    Files.deleteIfExists(resolve(key));
  }
}
