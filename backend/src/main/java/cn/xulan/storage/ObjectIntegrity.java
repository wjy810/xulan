package cn.xulan.storage;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.time.Duration;
import java.util.*;
import java.util.function.LongSupplier;

/** Only the digest of an immutable storage object is reusable. Grants are never cached. */
final class ObjectIntegrity {
    private static final long MAX_AGE=Duration.ofSeconds(15).toNanos();
    private final LongSupplier time;
    private static final boolean WINDOWS=File.separatorChar=='\\';
    private final List<Bucket> buckets=new ArrayList<>();
    private static final class Bucket extends LinkedHashMap<Path,Verified> {
        Bucket(){super(32,0.75f,true);}
        @Override protected boolean removeEldestEntry(Map.Entry<Path,Verified> entry){return size()>32;}
    }
    record Stamp(Object fileKey,long size,FileTime created,FileTime modified) {}
    record UnixObjectId(Object key,Object changed) {}
    record Verified(Path path,Stamp stamp,String digest,long at) {}

    ObjectIntegrity(LongSupplier time) {
        this.time=time;
        for(int i=0;i<32;i++)buckets.add(new Bucket());
    }
    private Stamp stamp(Path path) throws IOException {
        var attrs=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(!attrs.isRegularFile())throw new IOException("Not a regular object");
        Object key=null;
        try {
            if(WINDOWS)key=WindowsObjectId.read(path);
            else if(attrs.fileKey()!=null && path.getFileSystem().supportedFileAttributeViews().contains("unix"))
                key=new UnixObjectId(attrs.fileKey(),Files.getAttribute(path,"unix:ctime",LinkOption.NOFOLLOW_LINKS));
        } catch(LinkageError|UnsupportedOperationException ignored) {
            // Some volumes and restricted runtimes cannot supply a stable identity.
        }
        return new Stamp(key,attrs.size(),attrs.creationTime(),attrs.lastModifiedTime());
    }
    boolean unchanged(Verified object) {
        try {
            if(object==null||!object.stamp().equals(stamp(object.path())))return false;
            return object.stamp().fileKey()!=null || verify(object.path(),object.stamp().size(),object.digest())!=null;
        }
        catch(IOException failure){return false;}
    }
    Verified verify(Path path,long size,String digest) {
        Bucket bucket=buckets.get(Math.floorMod(path.hashCode(),buckets.size()));
        synchronized(bucket) {
            try {
                Stamp before=stamp(path);
                if(before.size()!=size)return null;
                Verified cached=bucket.get(path);
                if(before.fileKey()!=null && cached!=null && cached.stamp().equals(before) && cached.digest().equals(digest)
                        && time.getAsLong()-cached.at()<MAX_AGE)return cached;
                bucket.remove(path);
                var hash=MessageDigest.getInstance("SHA-256");
                try(var input=new DigestInputStream(Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS),hash)) {
                    if(input.transferTo(OutputStream.nullOutputStream())!=size)return null;
                }
                if(!HexFormat.of().formatHex(hash.digest()).equals(digest)||!before.equals(stamp(path)))return null;
                var verified=new Verified(path,before,digest,time.getAsLong());
                if(before.fileKey()!=null)bucket.put(path,verified);
                return verified;
            } catch(IOException failure) {
                bucket.remove(path);
                return null;
            } catch(NoSuchAlgorithmException failure){throw new IllegalStateException(failure);}
        }
    }
}
