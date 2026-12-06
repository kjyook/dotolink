package com.pinpop.placeimage.infrastructure.storage;
import com.pinpop.placeimage.application.port.out.SharedImageObjectStore;
import java.nio.file.*;
import java.nio.channels.FileChannel;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
/** Explicit local-only immutable version files. API mounts the root read-only. */
public final class LocalSharedImageObjectStore implements SharedImageObjectStore {
    private final Path root;private final SharedImageWorkloadCredentials.Role role;
    public LocalSharedImageObjectStore(Path root,SharedImageWorkloadCredentials.Role role){this.root=root.toAbsolutePath().normalize();this.role=role;if(!ready())throw failure();}
    public boolean ready(){try{return Files.isDirectory(root,NOFOLLOW_LINKS)&&root.toRealPath().equals(root)&&Files.isReadable(root)&&(role==SharedImageWorkloadCredentials.Role.API_READ||Files.isWritable(root));}catch(Exception e){return false;}}
    private Path directory(UUID id){if(id==null||id.version()!=4||id.variant()!=2||!ready())throw failure();Path path=root.resolve(id.toString());if(Files.exists(path,NOFOLLOW_LINKS)&&(!Files.isDirectory(path,NOFOLLOW_LINKS)||Files.isSymbolicLink(path)))throw failure();return path;}
    private static void budget(Duration d){if(d==null||d.isNegative()||d.isZero())throw failure();}
    private static boolean webp(byte[] b){return b!=null&&b.length>=12&&b.length<=1048576&&b[0]=='R'&&b[1]=='I'&&b[2]=='F'&&b[3]=='F'&&b[8]=='W'&&b[9]=='E'&&b[10]=='B'&&b[11]=='P';}
    private static String version(String v){try {var id=UUID.fromString(v);if(!id.toString().equals(v)||id.version()!=4||id.variant()!=2)throw failure();return v;}catch(RuntimeException e){throw failure();}}
    public byte[] read(UUID id,String version,Duration timeout){budget(timeout);if(role!=SharedImageWorkloadCredentials.Role.API_READ)throw failure();Path path=directory(id).resolve(version(version)+".webp");long end=System.nanoTime()+Math.min(timeout.toNanos(),Duration.ofSeconds(5).toNanos());
        try(var channel=FileChannel.open(path,StandardOpenOption.READ,NOFOLLOW_LINKS)){long size=channel.size();if(size<12||size>1048576)throw failure();var b=ByteBuffer.allocate((int)size);while(b.hasRemaining()){if(System.nanoTime()>=end||channel.read(b)<0)throw failure();}if(!webp(b.array()))throw failure();return b.array();}catch(Exception e){throw failure();}}
    public String put(UUID id,byte[] bytes,Duration timeout){budget(timeout);if(role!=SharedImageWorkloadCredentials.Role.WORKER_WRITE||!webp(bytes))throw failure();Path dir=directory(id),temporary=null;long end=System.nanoTime()+Math.min(timeout.toNanos(),Duration.ofSeconds(30).toNanos());
        try {Files.createDirectories(dir);if(Files.isSymbolicLink(dir)||!dir.toRealPath().getParent().equals(root))throw failure();String version=UUID.randomUUID().toString();temporary=dir.resolve("."+version+".tmp");
            try(var channel=FileChannel.open(temporary,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,NOFOLLOW_LINKS)){var buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining()){if(System.nanoTime()>=end)throw failure();channel.write(buffer);}channel.force(true);}
            if(System.nanoTime()>=end)throw failure();Files.move(temporary,dir.resolve(version+".webp"),StandardCopyOption.ATOMIC_MOVE);return version;
        }catch(Exception e){throw failure();}finally{if(temporary!=null)try{Files.deleteIfExists(temporary);}catch(Exception ignored){}}}
    public boolean deleteAllVersions(UUID id,Duration timeout){budget(timeout);if(role!=SharedImageWorkloadCredentials.Role.WORKER_WRITE)throw failure();Path dir=directory(id);if(!Files.exists(dir,NOFOLLOW_LINKS))return true;long end=System.nanoTime()+Math.min(timeout.toNanos(),Duration.ofSeconds(5).toNanos());
        try(var files=Files.newDirectoryStream(dir)){int count=0;for(var file:files){if(++count>100||System.nanoTime()>=end)return false;String name=file.getFileName().toString();boolean known=name.matches("[0-9a-f-]{36}\\.webp")||name.matches("\\.[0-9a-f-]{36}\\.tmp");if(!known||!Files.isRegularFile(file,NOFOLLOW_LINKS)||Files.isSymbolicLink(file))throw failure();Files.delete(file);}}catch(Exception e){throw failure();}
        try{Files.delete(dir);return true;}catch(DirectoryNotEmptyException pending){return false;}catch(Exception e){throw failure();}}
    private static IllegalStateException failure(){return new IllegalStateException("shared local image storage unavailable");}
}
