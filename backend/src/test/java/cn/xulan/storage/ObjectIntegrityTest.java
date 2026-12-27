package cn.xulan.storage;

import cn.xulan.core.Db;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.assertThat;

class ObjectIntegrityTest {
    @TempDir Path root;
    @Test void Q05_concurrentReadersShareWorkButNeverAnAuthorization() throws Exception {
        var time=new AtomicLong();
        var checks=new ObjectIntegrity(time::get);
        Path file=Files.writeString(root.resolve("original"),"same");
        String hash=Db.digest("same");
        var tasks=new java.util.ArrayList<Callable<ObjectIntegrity.Verified>>();
        for(int i=0;i<20;i++)tasks.add(()->checks.verify(file,4,hash));
        try(var executor=Executors.newFixedThreadPool(8)) {
            var values=executor.invokeAll(tasks);
            var first=values.getFirst().get();
            assertThat(first).isNotNull();
            for(var future:values)assertThat(future.get()).isSameAs(first);
            assertThat(checks.verify(file,4,Db.digest("else"))).isNull();
            assertThat(checks.verify(file,4,hash)).isNotNull();
            time.addAndGet(Duration.ofMinutes(1).toNanos());
            assertThat(checks.verify(file,4,hash)).isNotSameAs(first).isNotNull();
            var replacement=Files.writeString(root.resolve("replacement"),"else");
            Files.setLastModifiedTime(replacement,Files.getLastModifiedTime(file));
            Files.move(replacement,file,StandardCopyOption.REPLACE_EXISTING);
            assertThat(checks.unchanged(first)).isFalse();
            assertThat(checks.verify(file,4,hash)).isNull();
            Files.delete(file);
            assertThat(checks.verify(file,4,hash)).isNull();
        }
    }
    @Test void Q05_detectsSameLengthInPlaceWritesAndExpiresOldChecks() throws IOException {
        var time=new AtomicLong();
        var checks=new ObjectIntegrity(time::get);
        Path file=Files.writeString(root.resolve("original"),"good");
        FileTime modified=Files.getLastModifiedTime(file);
        var first=checks.verify(file,4,Db.digest("good"));
        assertThat(first).isNotNull();
        Files.writeString(file,"evil");
        Files.setLastModifiedTime(file,FileTime.fromMillis(modified.toMillis()+5000));
        assertThat(checks.unchanged(first)).isFalse();
        assertThat(checks.verify(file,4,Db.digest("good"))).isNull();
        Files.writeString(file,"good");
        assertThat(checks.verify(file,4,Db.digest("good"))).isNotNull();
    }
}
