package cn.xulan.storage;

import java.io.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.Attributes;
import org.xml.sax.helpers.DefaultHandler;
import static cn.xulan.core.Failure.*;
import static cn.xulan.storage.MediaInspector.MB;

/** Inspect OPC parts in place. Never extract paths, fetch a relationship, or run Office. */
final class OfficePackage {
    private static final int MAX_PARTS=10_000;
    private static final long MAX_PART=128*MB,MAX_TOTAL=512*MB;
    private static final String INVALID="Office 文件结构不完整或与扩展名不符";
    private static final String ACTIVE="请先移除 Office 宏、嵌入对象、外部模板或数据连接";
    private static final String LARGE="Office 文件解压后过大或结构过于复杂，请拆分后再上传";
    private OfficePackage(){}

    static void verify(Path path,String main,String mime,String root)throws Exception {
        var factory=SAXParserFactory.newDefaultInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities",false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities",false);
        factory.setXIncludeAware(false);
        var parser=factory.newSAXParser();
        parser.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD,"");
        parser.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
        var manifest=new Manifest(main,mime,root);
        try(var zip=new ZipFile(path.toFile())) {
            check(zip.size()<=MAX_PARTS,LARGE);
            check(zip.getEntry(main)!=null&&zip.getEntry("[Content_Types].xml")!=null&&zip.getEntry("_rels/.rels")!=null,INVALID);
            Set<String> seen=new HashSet<>();
            var entries=zip.entries();
            long total=0;
            while(entries.hasMoreElements()){
                var part=entries.nextElement();
                String name=part.getName(),lower=name.toLowerCase(Locale.ROOT);
                check(name.length()<=512&&!name.startsWith("/")&&name.indexOf('\\')<0&&name.indexOf(':')<0&&
                    !name.contains("//")&&!lower.contains("%2e")&&!lower.contains("%2f")&&!lower.contains("%5c")
                    &&Arrays.stream(name.split("/")).noneMatch(p->p.equals("..")||p.equals("."))&&seen.add(lower),INVALID);
                if(part.isDirectory()){check(part.getSize()==0,INVALID);continue;}
                long size=part.getSize(),compressed=part.getCompressedSize();
                check(size>=0&&size<=MAX_PART&&(total+=size)<=MAX_TOTAL&&compressed>=0&&
                    (size<=MB||compressed*100>=size),LARGE);
                check(!active(lower)&&!lower.contains("/embeddings/")&&!lower.contains("/externallinks/")
                    &&!lower.endsWith("/connections.xml")&&!lower.endsWith(".exe"),ACTIVE);
                try(var bytes=new PartStream(zip.getInputStream(part),size)){
                    if(lower.endsWith(".xml")||lower.endsWith(".rels")){
                        manifest.part=name;
                        parser.parse(bytes,manifest);
                    }else bytes.transferTo(OutputStream.nullOutputStream());
                    check(bytes.remaining==0&&bytes.crc.getValue()==part.getCrc(),INVALID);
                }
            }
        }
        check(manifest.hasMainType&&manifest.hasRoot&&manifest.hasRelationship,INVALID);
    }

    private static boolean active(String value){
        return value.contains("vbaproject")||value.contains("vbadata")||value.contains("macroenabled")
            ||value.contains("activex")||value.contains("oleobject")||value.contains("macrosheet");
    }

    private static final class Manifest extends DefaultHandler {
        private final String main,mime,root;
        private String part;
        private boolean hasMainType,hasRoot,hasRelationship;
        private int depth;
        private long elements;
        Manifest(String main,String mime,String root){this.main=main;this.mime=mime;this.root=root;}
        @Override public void startElement(String ns,String name,String q,Attributes attrs) {
            check(++depth<=150&&++elements<=5_000_000&&attrs.getLength()<=1024,LARGE);
            if(part.equals(main)&&depth==1)hasRoot=name.equals(root);
            if(part.equals("[Content_Types].xml")&&(name.equals("Default")||name.equals("Override"))){
                String type=Objects.toString(attrs.getValue("ContentType"),"").toLowerCase(Locale.ROOT);
                check(!active(type),ACTIVE);
                if(("/"+main).equals(attrs.getValue("PartName"))){
                    check(!hasMainType&&type.equals(mime+".main+xml"),INVALID);
                    hasMainType=true;
                }
            }
            if(part.toLowerCase(Locale.ROOT).endsWith(".rels")&&name.equals("Relationship")){
                String kind=Objects.toString(attrs.getValue("Type"),"").toLowerCase(Locale.ROOT);
                String target=Objects.toString(attrs.getValue("Target"),"");
                check(!active(kind)&&!kind.endsWith("/package")&&!kind.endsWith("/attachedtemplate")
                    &&!kind.endsWith("/externallink")&&!kind.endsWith("/afchunk"),ACTIVE);
                if("External".equalsIgnoreCase(attrs.getValue("TargetMode"))){
                    check(kind.endsWith("/hyperlink"),ACTIVE);
                    String scheme=Objects.toString(URI.create(target).getScheme(),"").toLowerCase(Locale.ROOT);
                    check(Set.of("https","http","mailto").contains(scheme),ACTIVE);
                }else{
                    check(!target.startsWith("//")&&!target.contains("\\")&&!target.contains(":"),ACTIVE);
                    if(part.equals("_rels/.rels")&&kind.endsWith("/officedocument")){
                        check(!hasRelationship&&(target.equals(main)||target.equals("/"+main)),INVALID);
                        hasRelationship=true;
                    }
                }
            }
        }
        @Override public void endElement(String ns,String name,String q){depth--;}
    }

    /** Count actual inflated bytes as well as declared lengths. */
    private static final class PartStream extends FilterInputStream {
        private final CRC32 crc=new CRC32();
        private long remaining;
        PartStream(InputStream input,long size){super(input);remaining=size;}
        @Override public int read()throws IOException{
            int b=in.read();
            if(b>=0){check(--remaining>=0,LARGE);crc.update(b);}
            return b;
        }
        @Override public int read(byte[] b,int off,int len)throws IOException{
            int n=in.read(b,off,len);
            if(n>0){remaining-=n;check(remaining>=0,LARGE);crc.update(b,off,n);}
            return n;
        }
        @Override public long transferTo(OutputStream sink)throws IOException{
            byte[] buffer=new byte[32768];
            long count=0;
            int n;
            while((n=read(buffer,0,buffer.length))!=-1){sink.write(buffer,0,n);count+=n;}
            return count;
        }
    }
}
