package cn.xulan.storage;

import java.net.URI;
import java.nio.file.Path;
import java.util.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.*;

import static cn.xulan.core.Failure.check;

/** Walk the reachable object graph, including page annotations, forms, actions, and names. */
final class PdfInspection {
    private static final Set<String> FORBIDDEN_KEYS=Set.of(
        "AA","JS","JavaScript","EmbeddedFiles","EF","XFA","RichMediaContent","RichMediaSettings");
    private static final Set<String> FORBIDDEN_ACTIONS=Set.of("JavaScript","Launch","GoToR","GoToE",
        "SubmitForm","ImportData","Rendition","Movie","Sound","RichMediaExecute","GoTo3DView");
    private static final Set<String> FORBIDDEN_TYPES=Set.of("EmbeddedFile","Filespec","RichMedia","Movie","Sound","FileAttachment","3D");
    private static final String ACTIVE="请移除 PDF 自动动作、脚本和内嵌文件后再上传";
    private static final String COMPLEX="PDF 页数或对象过多，请拆分后再上传";
    private PdfInspection(){}

    static void verify(Path path)throws Exception{
        try(var pdf=Loader.loadPDF(path.toFile())) {
            check(!pdf.isEncrypted()&&pdf.getNumberOfPages()>0,"PDF 已加密或没有可预览页");
            check(pdf.getNumberOfPages()<=10000,COMPLEX);
            var catalog=pdf.getDocumentCatalog();
            check(!(catalog.getOpenAction() instanceof org.apache.pdfbox.pdmodel.interactive.action.PDAction),ACTIVE);
            var visited=Collections.newSetFromMap(new IdentityHashMap<COSBase,Boolean>());
            var queue=new ArrayDeque<COSBase>();
            queue.add(catalog.getCOSObject());
            long links=0;
            while(!queue.isEmpty()){
                var value=queue.remove();
                if(!visited.add(value))continue;
                check(visited.size()<=500000,COMPLEX);
                if(value instanceof COSObject ref){
                    if(ref.getObject()!=null)queue.add(ref.getObject());
                }else if(value instanceof COSDictionary dict){
                    check((links+=dict.size())<=1500000,COMPLEX);
                    for(var entry:dict.entrySet()){
                        check(!FORBIDDEN_KEYS.contains(entry.getKey().getName()),ACTIVE);
                        if(entry.getValue()!=null)queue.add(entry.getValue());
                    }
                    String action=dict.getNameAsString(COSName.S,"");
                    check(!FORBIDDEN_ACTIONS.contains(action)
                        &&!FORBIDDEN_TYPES.contains(dict.getNameAsString(COSName.SUBTYPE,""))
                        &&!FORBIDDEN_TYPES.contains(dict.getNameAsString(COSName.TYPE,"")),ACTIVE);
                    if(action.equals("URI")){
                        String address=dict.getString(COSName.URI,"");
                        String scheme=Objects.toString(URI.create(address.strip()).getScheme(),"");
                        check(Set.of("http","https","mailto").contains(scheme.toLowerCase(Locale.ROOT)),ACTIVE);
                    }
                }else if(value instanceof COSArray array){
                    check((links+=array.size())<=1500000,COMPLEX);
                    for(var child:array)if(child!=null)queue.add(child);
                }
            }
            int count=0;
            for(var page:pdf.getPages()){
                check(++count<=10000,COMPLEX);
                var bounds=page.getMediaBox();
                check(bounds.getWidth()>0&&bounds.getHeight()>0&&Float.isFinite(bounds.getWidth())&&
                    Float.isFinite(bounds.getHeight()),"PDF 页面尺寸无效");
            }
            check(count==pdf.getNumberOfPages(),"PDF 页数与目录不符");
        }
    }
}
