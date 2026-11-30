package online.aztrip.file;

import java.io.IOException;
import java.io.InputStream;

/** Binary storage abstraction; the local implementation can be swapped for an S3-compatible one. */
public interface StorageService {
  void put(String key, InputStream data) throws IOException;

  InputStream open(String key) throws IOException;

  void delete(String key) throws IOException;
}
