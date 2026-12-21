package com.example.EasyApply.profile;

import com.example.EasyApply.common.DocumentFiles;
import com.example.EasyApply.domain.AppUser;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

@Service
public class ProfileService {

    private final UserDocumentRepository documents;

    public ProfileService(UserDocumentRepository documents) {
        this.documents = documents;
    }

    @Transactional(readOnly = true)
    public Optional<DocumentMeta> cvMeta(AppUser user) {
        return documents.findMeta(user.getId(), UserDocument.KIND_CV);
    }

    @Transactional(readOnly = true)
    public Optional<UserDocument> loadCv(AppUser user) {
        return documents.findByUserIdAndKind(user.getId(), UserDocument.KIND_CV);
    }

    public DocumentMeta saveCv(AppUser user, MultipartFile file) {
        DocumentFiles.Validated validated = DocumentFiles.validate(file);
        try {
            return store(user, validated);
        } catch (DataIntegrityViolationException race) {
            return store(user, validated); // two uploads at once: the retry updates the row the other one created
        }
    }

    private DocumentMeta store(AppUser user, DocumentFiles.Validated validated) {
        UserDocument doc = documents.findByUserIdAndKind(user.getId(), UserDocument.KIND_CV).orElseGet(UserDocument::new);
        doc.setUserId(user.getId());
        doc.setKind(UserDocument.KIND_CV);
        doc.setFilename(validated.filename());
        doc.setContentType(validated.contentType());
        doc.setSizeBytes(validated.content().length);
        doc.setContent(validated.content());
        doc.setUploadedAt(Instant.now());
        documents.saveAndFlush(doc);
        return new DocumentMeta(doc.getFilename(), doc.getContentType(), doc.getSizeBytes(), doc.getUploadedAt());
    }

    @Transactional
    public void deleteCv(AppUser user) {
        documents.deleteByUserIdAndKind(user.getId(), UserDocument.KIND_CV);
    }

    public static Map<String, Object> toJson(DocumentMeta meta) {
        if (meta == null) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("filename", meta.filename());
        map.put("contentType", meta.contentType());
        map.put("sizeBytes", meta.sizeBytes());
        map.put("uploadedAt", meta.uploadedAt());
        return map;
    }
}
