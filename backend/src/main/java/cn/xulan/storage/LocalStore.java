package cn.xulan.storage;

import java.io.IOException;
import java.nio.file.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class LocalStore implements ObjectStore {
    private final Path root;
    public LocalStore(@Value("${app.store}") String path) throws IOException {
        root=Paths.get(path).toAbsolutePath().normalize();
        Files.createDirectories(root.resolve("stage"));
        Files.createDirectories(root.resolve("objects"));
    }
    public Path staging() throws IOException { return Files.createTempFile(root.resolve("stage"),"up-",".part"); }
    public Path locate(String key) {
        if(key==null || !key.matches("[0-9a-f-]{36}")) throw new IllegalArgumentException("Invalid object locator");
        return root.resolve("objects").resolve(key.substring(0,2)).resolve(key);
    }
    public void install(Path staged,String key) throws IOException {
        Path dst=locate(key);
        Files.createDirectories(dst.getParent());
        try {
            Files.move(staged,dst,StandardCopyOption.ATOMIC_MOVE);
        } catch(AtomicMoveNotSupportedException crossVolume) {
            // Copy to a private name on the destination volume. Publish only a complete file.
            Path part=Files.createTempFile(dst.getParent(),"install-",".part");
            try {
                Files.copy(staged,part,StandardCopyOption.REPLACE_EXISTING);
                if(Files.mismatch(staged,part)!=-1)throw new IOException("Incomplete object copy");
                Files.move(part,dst,StandardCopyOption.ATOMIC_MOVE);
            } finally {Files.deleteIfExists(part);}
        }
    }
    @Override public void sweep(java.time.Instant cutoff) {
        try(var parts=Files.newDirectoryStream(root.resolve("stage"),"up-*.part")) {
            for(Path part:parts) {
                if(Files.isRegularFile(part,LinkOption.NOFOLLOW_LINKS) &&
                    Files.getLastModifiedTime(part,LinkOption.NOFOLLOW_LINKS).toInstant().isBefore(cutoff)) {
                    Files.deleteIfExists(part);
                }
            }
        } catch(IOException ex) {
            org.slf4j.LoggerFactory.getLogger(LocalStore.class).warn("Temporary file cleanup incomplete. Will retry.");
        }
    }
    public void delete(String key) throws IOException { Files.deleteIfExists(locate(key)); }
}
