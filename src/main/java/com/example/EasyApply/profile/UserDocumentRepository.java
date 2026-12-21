package com.example.EasyApply.profile;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

public interface UserDocumentRepository extends JpaRepository<UserDocument, Long> {

    Optional<UserDocument> findByUserIdAndKind(Long userId, String kind);

    @Query("""
            select new com.example.EasyApply.profile.DocumentMeta(d.filename, d.contentType, d.sizeBytes, d.uploadedAt)
            from UserDocument d where d.userId = :userId and d.kind = :kind
            """)
    Optional<DocumentMeta> findMeta(@Param("userId") Long userId, @Param("kind") String kind);

    @Transactional
    @Modifying
    @Query("delete from UserDocument d where d.userId = :userId and d.kind = :kind")
    int deleteByUserIdAndKind(@Param("userId") Long userId, @Param("kind") String kind);

    @Transactional
    @Modifying
    @Query("delete from UserDocument d where d.userId = :userId")
    int deleteAllForUser(@Param("userId") Long userId);
}
