package com.covia.api.studysession.service;

import com.covia.api.studysession.error.SessionErrorCode;
import org.springframework.web.multipart.MultipartFile;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipInputStream;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;

record MaterialFormat(String name, String mime) {
    private static final long LIMIT = 20L * 1024 * 1024;
    private static final Map<String,String> TYPES = Map.of(
            "pdf", "application/pdf", "png", "image/png", "jpg", "image/jpeg", "jpeg", "image/jpeg",
            "txt", "text/plain", "md", "text/markdown",
            "pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");

    static MaterialFormat inspect(MultipartFile file) {
        String name = file.getOriginalFilename();
        if (file.isEmpty() || file.getSize() > LIMIT || name == null || name.isBlank() || name.length() > 255 ||
                name.contains("/") || name.contains("\\") || name.chars().anyMatch(Character::isISOControl)) throw SessionErrorCode.BAD_FILE.failure();
        int dot = name.lastIndexOf('.');
        String extension = dot > 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        String mime = TYPES.get(extension);
        if (mime == null) {
            throw SessionErrorCode.BAD_FILE.failure();
        }
        try (var in = new BufferedInputStream(file.getInputStream())) {
            boolean valid = switch (extension) {
                case "txt", "md" -> isText(in);
                case "pdf" -> isPdf(in, file.getSize());
                case "docx", "pptx" -> isOffice(in, extension, mime);
                default -> isImage(in, mime);
            };
            if (!valid) {
                throw SessionErrorCode.BAD_FILE.failure();
            }
        } catch (IOException | XMLStreamException e) { throw SessionErrorCode.BAD_FILE.failure(); }
        return new MaterialFormat(name, mime);
    }

    private static boolean isText(InputStream in) throws IOException {
        var reader = new InputStreamReader(in, StandardCharsets.UTF_8.newDecoder());
        char[] chars = new char[4096];
        int n;
        while ((n = reader.read(chars)) > 0) {
            for (int i = 0; i < n; i++) {
                char c = chars[i];
                if (Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t') {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean isPdf(InputStream in, long size) throws IOException {
        if (!Arrays.equals(in.readNBytes(5), "%PDF-".getBytes(StandardCharsets.US_ASCII))) {
            return false;
        }
        in.skipNBytes(Math.max(0, size - 5 - 1024));
        return new String(in.readNBytes(1024), StandardCharsets.ISO_8859_1).contains("%%EOF");
    }

    private static boolean isImage(InputStream in, String mime) throws IOException {
        try (var image = new MemoryCacheImageInputStream(in)) {
            var readers = ImageIO.getImageReaders(image);
            if (!readers.hasNext()) {
                return false;
            }
            var reader = readers.next();
            try {
                reader.setInput(image);
                return ("image/" + reader.getFormatName()).equalsIgnoreCase(mime)
                        && reader.getWidth(0) > 0 && reader.getHeight(0) > 0;
            } finally { reader.dispose(); }
        }
    }

    private static boolean isOffice(InputStream in, String extension, String mime) throws IOException, XMLStreamException {
        String main = extension.equals("docx") ? "word/document.xml" : "ppt/presentation.xml";
        boolean hasMain = false;
        boolean hasType = false;
        long total = 0;
        var names = new HashSet<String>();
        try (var zip = new ZipInputStream(in)) {
            var buffer = new byte[8192];
            java.util.zip.ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (!names.add(name) || names.size() > 3000 || name.toLowerCase(Locale.ROOT).endsWith("vbaproject.bin")) {
                    return false;
                }
                var manifest = name.equals("[Content_Types].xml") ? new ByteArrayOutputStream() : null;
                int n;
                while ((n = zip.read(buffer)) != -1) {
                    total += n;
                    if (total > 100L * 1024 * 1024) {
                        return false;
                    }
                    if (manifest != null) {
                        if (manifest.size() + n > 1024 * 1024) {
                            return false;
                        }
                        manifest.write(buffer, 0, n);
                    }
                }
                if (name.equals(main)) hasMain = true;
                if (manifest != null) hasType = validManifest(manifest.toByteArray(), main, mime);
            }
        }
        return hasMain && hasType;
    }

    private static boolean validManifest(byte[] manifest, String main, String mime) throws XMLStreamException {
        var factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        var xml = factory.createXMLStreamReader(new ByteArrayInputStream(manifest));
        try {
            boolean found = false;
            while (xml.hasNext()) {
                if (xml.next() != XMLStreamConstants.START_ELEMENT) {
                    continue;
                }
                String type = xml.getAttributeValue(null, "ContentType");
                if (type != null && type.toLowerCase(Locale.ROOT).contains("macroenabled")) {
                    return false;
                }
                if ("Override".equals(xml.getLocalName()) && ("/" + main).equals(xml.getAttributeValue(null, "PartName"))
                        && (mime + ".main+xml").equals(type)) found = true;
            }
            return found;
        } finally { xml.close(); }
    }
}
