package cn.xulan.storage;

import cn.xulan.core.Failure;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Semaphore;
import javax.imageio.ImageIO;
import static cn.xulan.core.Failure.*;

public final class MediaInspector {
    public record Type(String mime,boolean previewable) {}
    private static final Semaphore INSPECTIONS=new Semaphore(2,true);
    private MediaInspector() {}
    /** Subsample before decoding. No derivatives or original metadata are stored or served. */
    static byte[] thumbnail(Path path) throws IOException {
        try(var input=ImageIO.createImageInputStream(path.toFile());var bytes=new ByteArrayOutputStream()) {
            if(input==null)throw new IOException();
            var readers=ImageIO.getImageReaders(input);
            if(!readers.hasNext())throw new IOException();
            var reader=readers.next();
            try {
                reader.setInput(input,true,true);
                int step=Math.max(1,(Math.max(reader.getWidth(0),reader.getHeight(0))+479)/480);
                var params=reader.getDefaultReadParam();
                params.setSourceSubsampling(step,step,0,0);
                var image=reader.read(0,params);
                if(image==null || !ImageIO.write(image,"png",bytes))throw new IOException();
                return bytes.toByteArray();
            } finally {reader.dispose();}
        }
    }
    public static final long MB=1024L*1024;
    public static String extension(String name) {
        return name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
    }
    public static Type inspect(Path path,String ext) {
        boolean acquired=false;
        try {
            acquired=INSPECTIONS.tryAcquire(3,TimeUnit.SECONDS);
            if(!acquired)throw new Failure(503,"INSPECTION_BUSY","文件检测繁忙，请稍后重试");
            return switch(ext){
                case "pdf" -> {
                    PdfInspection.verify(path);
                    yield new Type("application/pdf",true);
                }
                case "png","jpg","jpeg" -> {
                    String format=ext.equals("png")?"png":"jpeg";
                    try(var stream=ImageIO.createImageInputStream(path.toFile())) {
                        var readers=ImageIO.getImageReaders(stream);
                        check(readers.hasNext(),"无法识别图片格式");
                        var reader=readers.next();
                        try {
                            reader.setInput(stream,true,true);
                            check(reader.getFormatName().equalsIgnoreCase(format),"图片实际格式与文件名不符");
                            check((long)reader.getWidth(0)*reader.getHeight(0)<=50_000_000L,"图片分辨率过高");
                            var params=reader.getDefaultReadParam();
                            params.setSourceSubsampling(4,4,0,0);
                            check(reader.read(0,params)!=null,"图片数据损坏");
                        } finally { reader.dispose(); }
                    }
                    yield new Type("image/"+format,true);
                }
                case "docx","xlsx","pptx" -> {
                    String part=switch(ext){case "docx"->"word/document.xml";case "xlsx"->"xl/workbook.xml";default->"ppt/presentation.xml";};
                    String type=switch(ext){case "docx"->"wordprocessingml.document";case "xlsx"->"spreadsheetml.sheet";default->"presentationml.presentation";};
                    String mime="application/vnd.openxmlformats-officedocument."+type;
                    String root=switch(ext){case "docx"->"document";case "xlsx"->"workbook";default->"presentation";};
                    OfficePackage.verify(path,part,mime,root);
                    yield new Type(mime,false);
                }
                case "mp4" -> {
                    // Local, file-only probing avoids following embedded network references.
                    try(InputStream in=Files.newInputStream(path)) {
                        byte[] header=in.readNBytes(12);
                        check(header.length==12 && new String(header,4,4,java.nio.charset.StandardCharsets.US_ASCII).equals("ftyp"),"视频格式不是 MP4");
                    }
                    var probe=new ProcessBuilder("ffprobe","-v","error","-protocol_whitelist","file",
                        "-max_alloc","67108864","-probesize","8388608","-analyzeduration","5000000","-threads","1",
                        "-f","mov","-select_streams","v:0","-show_entries","stream=codec_name,width,height",
                        "-of","csv=p=0",path.toAbsolutePath().toString()).redirectError(ProcessBuilder.Redirect.DISCARD);
                    probe.environment().keySet().removeIf(k->!Set.of("PATH","WINDIR","SYSTEMROOT","TMP","TEMP","LANG")
                        .contains(k.toUpperCase(Locale.ROOT)));
                    Process p=probe.start();
                    try {
                        check(p.waitFor(15,TimeUnit.SECONDS) && p.exitValue()==0,"无法读取此视频");
                        String meta=new String(p.getInputStream().readNBytes(200),java.nio.charset.StandardCharsets.UTF_8);
                        check(meta.strip().matches("(h264|av1|vp9),[1-9][0-9]*,[1-9][0-9]*"),"请选择浏览器可播放的 MP4（H.264、AV1 或 VP9）");
                        String[] info=meta.strip().split(",");
                        int width=Integer.parseInt(info[1]),height=Integer.parseInt(info[2]);
                        check(width<=8192&&height<=8192&&(long)width*height<=35_389_440,"视频分辨率过高");
                    } finally {
                        if(p.isAlive())p.destroyForcibly();
                        p.getInputStream().close();
                        p.getOutputStream().close();
                    }
                    yield new Type("video/mp4",true);
                }
                default -> throw bad("支持 PDF、PNG、JPEG、MP4、DOCX、XLSX、PPTX");
            };
        } catch(Failure e) { throw e; }
        catch(InterruptedException e) { Thread.currentThread().interrupt(); throw bad("处理已取消"); }
        catch(Exception e) { throw bad(ext.equals("mp4")?"视频检测失败，请确认 FFprobe 可用":"文件格式不符或内容损坏"); }
        finally { if(acquired)INSPECTIONS.release(); }
    }
}
