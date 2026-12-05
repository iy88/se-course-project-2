package edu.project2.rag;

import com.alibaba.dashscope.exception.ApiException;
import edu.project2.rag.document.DocumentParser;
import edu.project2.rag.document.ParsedDocument;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.ooxml.POIXMLException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
final class DocumentController {
    private final DocumentParser parser = new DocumentParser();
    private final DocumentIndex uploads;
    private final CorpusIndex corpus;

    DocumentController(DocumentIndex uploads, CorpusIndex corpus) {
        this.uploads = uploads;
        this.corpus = corpus;
    }

    @PostMapping(value = "/api/documents/parse", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ParsedDocument> parse(@RequestPart("file") MultipartFile file,
            @RequestParam(name = "includeAssets", defaultValue = "false") boolean includeAssets) {
        var parsed = read(file);
        var payload = includeAssets ? parsed : new ParsedDocument(parsed.fileName(), parsed.sourceSha256(),
                parsed.processingVersion(), parsed.chunks(), parsed.images(), parsed.links(), parsed.warnings(), Map.of());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(payload);
    }

    @PostMapping(value = "/api/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<DocumentIndex.ImportResult> ingest(@RequestPart("file") MultipartFile file) {
        if (!corpus.isReady()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "语料索引正在初始化。");
        }
        var parsed = read(file);
        try {
            var result = uploads.ingest(parsed);
            return ResponseEntity.status(result.reused() ? HttpStatus.OK : HttpStatus.CREATED)
                    .cacheControl(CacheControl.noStore()).body(result);
        }
        catch (ApiException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "百炼 Embedding 请求失败。");
        }
    }

    @GetMapping("/api/documents/{version}/images/{image}")
    ResponseEntity<byte[]> image(@PathVariable UUID version, @PathVariable String image) {
        if (!corpus.isReady()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        return uploads.asset(version, image, Integer.MAX_VALUE)
                .map(asset -> ResponseEntity.ok().cacheControl(CacheControl.noStore())
                        .contentType(MediaType.parseMediaType(asset.mediaType())).body(asset.body()))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    private ParsedDocument read(MultipartFile file) {
        if (file.isEmpty() || file.getSize() > DocumentParser.MAX_FILE_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择非空且不超过 20 MiB 的文件。");
        }
        try {
            return parser.parse(file.getOriginalFilename(), file.getBytes());
        }
        catch (EncryptedDocumentException ex) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "请先解除文档加密。");
        }
        catch (IOException | IllegalArgumentException | POIXMLException ex) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,
                    "无法解析文档，请检查实际格式、文件完整性和加密状态。");
        }
    }
}
