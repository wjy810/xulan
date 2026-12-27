package cn.xulan.storage;

import java.io.*;
import java.nio.file.Path;

public interface ObjectStore {
    Path staging() throws IOException;
    Path locate(String key);
    void install(Path staged,String key) throws IOException;
    void delete(String key) throws IOException;
    void sweep(java.time.Instant cutoff);
}
