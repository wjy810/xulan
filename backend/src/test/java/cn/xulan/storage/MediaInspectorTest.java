package cn.xulan.storage;

import cn.xulan.core.Failure;
import java.io.*;
import java.nio.file.*;
import java.util.zip.*;
import org.apache.pdfbox.cos.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;

class MediaInspectorTest {
    @TempDir Path folder;
    private Path office(String extra,byte[] payload) throws Exception {
        Path file=folder.resolve("report.docx");
        try(var zip=new ZipOutputStream(Files.newOutputStream(file))) {
            entry(zip,"[Content_Types].xml",("""
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                </Types>""").getBytes());
            entry(zip,"word/document.xml","<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body/></w:document>".getBytes());
            entry(zip,"_rels/.rels",("""
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
                </Relationships>""").getBytes());
            if(extra!=null)entry(zip,extra,payload);
        }
        return file;
    }
    private void entry(ZipOutputStream out,String name,byte[] content)throws Exception {
        out.putNextEntry(new ZipEntry(name));out.write(content);out.closeEntry();
    }
    private void rejected(Path file,String type){
        assertThatThrownBy(()->MediaInspector.inspect(file,type)).isInstanceOf(Failure.class)
            .satisfies(e->assertThat(((Failure)e).status).isEqualTo(400));
    }
    @Test void AT10_validOfficeDocumentsAreSourceOnly()throws Exception {
        var doc=office(null,null);
        assertThat(MediaInspector.inspect(doc,"docx").previewable()).isFalse();
        rejected(doc,"xlsx");
        var workbook=folder.resolve("book.xlsx");
        try(var book=new XSSFWorkbook();var output=Files.newOutputStream(workbook)){
            book.createSheet("工作表").createRow(0).createCell(0).setCellValue("核对");
            book.write(output);
        }
        assertThat(MediaInspector.inspect(workbook,"xlsx").previewable()).isFalse();
    }
    @Test void AT10_rejectsOfficeWithOpaqueEmbeddedObject()throws Exception{
        rejected(office("word/embeddings/attachment.bin",new byte[2]),"docx");
    }
    @Test void AT10_rejectsExcessiveExpansionWithoutExtracting()throws Exception{
        rejected(office("word/media/extra.bin",new byte[2*1024*1024]),"docx");
    }
    @Test void AT10_rejectsUnexpectedPartPathAndDamagedControlFile()throws Exception{
        rejected(office("word/../extra.xml","<data/>".getBytes()),"docx");
        rejected(office("word/_rels/document.xml.rels","<broken>".getBytes()),"docx");
    }
    @Test void AT10_rejectsLinkedTemplatesKeepsOrdinaryHyperlinks()throws Exception {
        String link="""
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
          <Relationship Id="rId9" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/%s"
            Target="https://example.org/reference" TargetMode="External"/></Relationships>""";
        var path="word/_rels/document.xml.rels";
        assertThat(MediaInspector.inspect(office(path,link.formatted("hyperlink").getBytes()),"docx").previewable()).isFalse();
        rejected(office(path,link.formatted("attachedTemplate").getBytes()),"docx");
    }
    @Test void AT10_checksAllPagesAndNestedActionsWithoutRejectingPassiveContent()throws Exception{
        Path file=folder.resolve("reading.pdf");
        try(var pdf=new PDDocument()){
            pdf.addPage(new PDPage());
            var second=new PDPage();
            pdf.addPage(second);
            pdf.save(file.toFile());
            assertThat(MediaInspector.inspect(file,"pdf").previewable()).isTrue();
            // An inert marker is sufficient to assert the restriction. No executable payload.
            var actions=new COSDictionary();
            actions.setItem(COSName.getPDFName("O"),new COSDictionary());
            second.getCOSObject().setItem(COSName.AA,actions);
            file=folder.resolve("with-actions.pdf");
            pdf.save(file.toFile());
            rejected(file,"pdf");
        }
    }
    @Test void AT10_rejectsEmbeddedFilesTree()throws Exception{
        Path file=folder.resolve("embedded.pdf");
        try(var pdf=new PDDocument()){
            pdf.addPage(new PDPage());
            var names=new COSDictionary();
            names.setItem(COSName.getPDFName("EmbeddedFiles"),new COSDictionary());
            pdf.getDocumentCatalog().getCOSObject().setItem(COSName.NAMES,names);
            pdf.save(file.toFile());
        }
        rejected(file,"pdf");
    }
}
