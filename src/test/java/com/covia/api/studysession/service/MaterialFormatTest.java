package com.covia.api.studysession.service;

import com.covia.api.global.error.BizException;
import com.covia.api.studysession.error.SessionErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;

import static org.assertj.core.api.Assertions.*;

class MaterialFormatTest {
    @Test void acceptsStudyTextPdfAndBothImageFormats() throws Exception {
        assertThat(inspect("준비.md", "# 공부\n안녕하세요".getBytes(StandardCharsets.UTF_8)).mime()).isEqualTo("text/markdown");
        assertThat(inspect("발표.pdf","%PDF-1.7\n%%EOF\n".getBytes()).mime()).isEqualTo("application/pdf");
        for (String format : new String[]{"png","jpeg"}) {
            var buf = new ByteArrayOutputStream();
            ImageIO.write(new BufferedImage(2,2,BufferedImage.TYPE_INT_RGB),format,buf);
            assertThat(inspect("그림."+format,buf.toByteArray()).mime()).isEqualTo("image/"+format);
        }
    }

    @Test void validatesOfficePackageAgainstItsActualDocumentType() throws Exception {
        for (boolean word : new boolean[]{true,false}) {
            var bytes = office(word);
            String extension = word ? "docx" : "pptx";
            assertThat(inspect("준비."+extension,bytes).mime()).contains("openxmlformats");
            rejects("문서."+(word ? "pptx" : "docx"),bytes);
        }
    }

    @Test void rejectsOversizedUnsupportedMislabeledAndBinaryText() {
        rejects("notes.txt",new byte[20*1024*1024+1]);
        rejects("notes.txt",new byte[]{65,0,66});
        rejects("slides.pptx","hello".getBytes());
        rejects("picture.png","text".getBytes());
        rejects("file.exe","hello".getBytes());
        rejects("notes.pdf","%PDF-".getBytes());
    }

    private MaterialFormat inspect(String name, byte[] bytes) {
        return MaterialFormat.inspect(new MockMultipartFile("file",name,"application/octet-stream",bytes));
    }
    private void rejects(String name, byte[] bytes) {
        assertThatThrownBy(()->inspect(name,bytes)).isInstanceOfSatisfying(BizException.class,
                ex->assertThat(ex.getErrorCode()).isEqualTo(SessionErrorCode.BAD_FILE));
    }
    private byte[] office(boolean word) throws Exception {
        String main = word ? "word/document.xml" : "ppt/presentation.xml";
        String kind = word ? "wordprocessingml.document" : "presentationml.presentation";
        String manifest = "<Types><Override PartName=\"/"+main+"\" ContentType=\"application/vnd.openxmlformats-officedocument."+kind+".main+xml\"/></Types>";
        var bytes = new ByteArrayOutputStream();
        try(var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("[Content_Types].xml")); zip.write(manifest.getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
            zip.putNextEntry(new ZipEntry(main)); zip.write("<document/>".getBytes()); zip.closeEntry();
        }
        return bytes.toByteArray();
    }
}
