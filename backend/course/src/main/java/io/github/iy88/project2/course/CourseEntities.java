package io.github.iy88.project2.course;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * V8 course tables. Enum-like columns stay text so migration checks remain the source of truth.
 * The entities are package-private; services in this package are the only writers.
 */
final class CourseEntities {
    private CourseEntities() {
    }
}

@Entity
@Table(name = "course", schema = "public")
class CourseEntity {
    @Id
    UUID id;
    @Column(name = "name")
    String name;
    @Column(name = "created_by")
    UUID createdBy;
    @Column(name = "created_at")
    Instant createdAt;
    @Column(name = "current_published_content_id")
    UUID currentPublishedContentId;
    @Column(name = "draft_revision")
    long draftRevision;
    @Column(name = "row_version")
    long rowVersion;
    @Column(name = "first_published_at")
    Instant firstPublishedAt;
    @Column(name = "publication_epoch")
    long publicationEpoch;
    @Column(name = "publication_status")
    String publicationStatus;
    @Column(name = "last_publication_error")
    String lastPublicationError;
    @Column(name = "updated_at")
    Instant updatedAt;
}

@Entity
@Table(name = "course_maintainer", schema = "public")
class CourseMaintainerEntity {
    @Id
    UUID id;
    @Column(name = "course_id")
    UUID courseId;
    @Column(name = "account_id")
    UUID accountId;
    @Column(name = "granted_by")
    UUID grantedBy;
    @Column(name = "granted_at")
    Instant grantedAt;
}

@Entity
@Table(name = "course_maintainer_event", schema = "public")
class CourseMaintainerEventEntity {
    @Id
    UUID id;
    @Column(name = "course_id")
    UUID courseId;
    @Column(name = "account_id")
    UUID accountId;
    @Column(name = "change_type")
    String changeType;
    @Column(name = "actor_id")
    UUID actorId;
    @Column(name = "actor_role")
    String actorRole;
    @Column(name = "occurred_at")
    Instant occurredAt;
}

@Entity
@Table(name = "course_content", schema = "public")
class CourseContentEntity {
    @Id
    UUID id;
    @Column(name = "course_id")
    UUID courseId;
    @Column(name = "kind")
    String kind;
    @Column(name = "revision")
    long revision;
    @Column(name = "name")
    String name;
    @Column(name = "intro")
    String intro;
    @Column(name = "cover_object_key")
    String coverObjectKey;
    @Column(name = "cover_media_type")
    String coverMediaType;
    @Column(name = "category_id")
    UUID categoryId;
    @Column(name = "created_at")
    Instant createdAt;
}

@Entity
@Table(name = "course_chapter", schema = "public")
class CourseChapterEntity {
    @Id
    UUID id;
    @Column(name = "chapter_id")
    UUID chapterId;
    @Column(name = "content_id")
    UUID contentId;
    @Column(name = "seq")
    int seq;
    @Column(name = "title")
    String title;
}

@Entity
@Table(name = "course_section", schema = "public")
class CourseSectionEntity {
    @Id
    UUID id;
    @Column(name = "section_id")
    UUID sectionId;
    @Column(name = "content_id")
    UUID contentId;
    @Column(name = "chapter_id")
    UUID chapterId;
    @Column(name = "seq")
    int seq;
    @Column(name = "title")
    String title;
    @Column(name = "body_markdown")
    String bodyMarkdown;
}

@Entity
@Table(name = "course_binding", schema = "public")
class CourseBindingEntity {
    @Id
    UUID id;
    @Column(name = "content_id")
    UUID contentId;
    @Column(name = "target_type")
    String targetType;
    @Column(name = "target_id")
    UUID targetId;
    @Column(name = "material_id")
    UUID materialId;
    @Column(name = "created_by")
    UUID createdBy;
    @Column(name = "created_at")
    Instant createdAt;
}

@Entity
@Table(name = "course_section_reference", schema = "public")
class CourseSectionReferenceEntity {
    @Id
    UUID id;
    @Column(name = "content_id")
    UUID contentId;
    @Column(name = "section_id")
    UUID sectionId;
    @Column(name = "reference_id")
    UUID referenceId;
    @Column(name = "logical_file_id")
    UUID logicalFileId;
    @Column(name = "material_id")
    UUID materialId;
    @Column(name = "display_mode")
    String displayMode;
    @Column(name = "ordinal")
    int ordinal;
}

@Entity
@Table(name = "course_category", schema = "public")
class CourseCategoryEntity {
    @Id
    UUID id;
    @Column(name = "name")
    String name;
    @Column(name = "normalized_name")
    String normalizedName;
    @Column(name = "status")
    String status;
    @Column(name = "directory_revision")
    long directoryRevision;
    @Column(name = "proposed_for_course_id")
    UUID proposedForCourseId;
    @Column(name = "sort_order")
    int sortOrder;
    @Column(name = "updated_at")
    Instant updatedAt;
}

@Entity
@Table(name = "course_tag", schema = "public")
class CourseTagEntity {
    @Id
    UUID id;
    @Column(name = "name")
    String name;
    @Column(name = "normalized_name")
    String normalizedName;
    @Column(name = "status")
    String status;
    @Column(name = "directory_revision")
    long directoryRevision;
    @Column(name = "proposed_for_course_id")
    UUID proposedForCourseId;
    @Column(name = "sort_order")
    int sortOrder;
    @Column(name = "updated_at")
    Instant updatedAt;
}

@Entity
@Table(name = "course_content_tag", schema = "public")
class CourseContentTagEntity {
    @Id
    UUID id;
    @Column(name = "content_id")
    UUID contentId;
    @Column(name = "tag_id")
    UUID tagId;
}

@Entity
@Table(name = "course_category_rename_proposal", schema = "public")
class CourseCategoryRenameProposalEntity {
    @Id
    UUID id;
    @Column(name = "content_id")
    UUID contentId;
    @Column(name = "directory_id")
    UUID directoryId;
    @Column(name = "expected_directory_revision")
    long expectedDirectoryRevision;
    @Column(name = "original_name")
    String originalName;
    @Column(name = "proposed_name")
    String proposedName;
    @Column(name = "proposed_normalized_name")
    String proposedNormalizedName;
}

@Entity
@Table(name = "course_tag_rename_proposal", schema = "public")
class CourseTagRenameProposalEntity {
    @Id
    UUID id;
    @Column(name = "content_id")
    UUID contentId;
    @Column(name = "directory_id")
    UUID directoryId;
    @Column(name = "expected_directory_revision")
    long expectedDirectoryRevision;
    @Column(name = "original_name")
    String originalName;
    @Column(name = "proposed_name")
    String proposedName;
    @Column(name = "proposed_normalized_name")
    String proposedNormalizedName;
}

@Entity
@Table(name = "course_review_request", schema = "public")
class CourseReviewRequestEntity {
    @Id
    UUID id;
    @Column(name = "course_id")
    UUID courseId;
    @Column(name = "type")
    String type;
    @Column(name = "status")
    String status;
    @Column(name = "target_revision")
    long targetRevision;
    @Column(name = "applicant_id")
    UUID applicantId;
    @Column(name = "applicant_role")
    String applicantRole;
    @Column(name = "reviewer_id")
    UUID reviewerId;
    @Column(name = "reviewer_role")
    String reviewerRole;
    @Column(name = "reason")
    String reason;
    @Column(name = "require_modification")
    boolean requireModification;
    @Column(name = "modification_requirement")
    String modificationRequirement;
    @Column(name = "submitted_at")
    Instant submittedAt;
    @Column(name = "decided_at")
    Instant decidedAt;
    @Column(name = "candidate_content_id")
    UUID candidateContentId;
    @Column(name = "publication_content_id")
    UUID publicationContentId;
    @Column(name = "snapshot_id")
    UUID snapshotId;
    @Column(name = "previous_snapshot_id")
    UUID previousSnapshotId;
}

@Entity
@Table(name = "course_review_material", schema = "public")
class CourseReviewMaterialEntity {
    @Id
    UUID id;
    @Column(name = "review_request_id")
    UUID reviewRequestId;
    @Column(name = "material_id")
    UUID materialId;
    @Column(name = "material_version_id")
    UUID materialVersionId;
    @Column(name = "material_file_id")
    UUID materialFileId;
    @Column(name = "material_version_no")
    int materialVersionNo;
    @Column(name = "material_name")
    String materialName;
    @Column(name = "file_name")
    String fileName;
    @Column(name = "media_type")
    String mediaType;
    @Column(name = "size_bytes")
    long sizeBytes;
    @Column(name = "material_upload_state")
    String materialUploadState;
    @Column(name = "material_extraction_state")
    String materialExtractionState;
    @Column(name = "created_at")
    Instant createdAt;
}

@Entity
@Table(name = "course_maintenance_item", schema = "public")
class CourseMaintenanceItemEntity {
    @Id
    UUID id;
    @Column(name = "course_id")
    UUID courseId;
    @Column(name = "source_review_request_id")
    UUID sourceReviewRequestId;
    @Column(name = "requirement")
    String requirement;
    @Column(name = "disposition")
    String disposition;
    @Column(name = "status")
    String status;
    @Column(name = "assignee_id")
    UUID assigneeId;
    @Column(name = "revision")
    long revision;
    @Column(name = "progress")
    String progress;
    @Column(name = "conclusion")
    String conclusion;
    @Column(name = "updated_at")
    Instant updatedAt;
    @Column(name = "closed_at")
    Instant closedAt;
    @Column(name = "created_by")
    UUID createdBy;
    @Column(name = "created_at")
    Instant createdAt;
}

@Entity
@Table(name = "course_maintenance_transfer", schema = "public")
class CourseMaintenanceTransferEntity {
    @Id
    UUID id;
    @Column(name = "item_id")
    UUID itemId;
    @Column(name = "from_account_id")
    UUID fromAccountId;
    @Column(name = "target_account_id")
    UUID targetAccountId;
    @Column(name = "status")
    String status;
    @Column(name = "requested_at")
    Instant requestedAt;
    @Column(name = "resolved_at")
    Instant resolvedAt;
    @Column(name = "close_reason")
    String closeReason;
}

@Entity
@Table(name = "course_maintenance_event", schema = "public")
class CourseMaintenanceEventEntity {
    @Id
    UUID id;
    @Column(name = "item_id")
    UUID itemId;
    @Column(name = "seq")
    int seq;
    @Column(name = "occurred_at")
    Instant occurredAt;
    @Column(name = "actor_type")
    String actorType;
    @Column(name = "actor_id")
    UUID actorId;
    @Column(name = "action")
    String action;
    @Column(name = "from_assignee_id")
    UUID fromAssigneeId;
    @Column(name = "to_assignee_id")
    UUID toAssigneeId;
    @Column(name = "transfer_id")
    UUID transferId;
    @Column(name = "target_account_id")
    UUID targetAccountId;
    @Column(name = "reason")
    String reason;
    @Column(name = "progress")
    String progress;
    @Column(name = "conclusion")
    String conclusion;
}

@Entity
@Table(name = "course_maintenance_command_receipt", schema = "public")
class CourseMaintenanceCommandReceiptEntity {
    @Id
    UUID id;
    @Column(name = "item_id")
    UUID itemId;
    @Column(name = "actor_id")
    UUID actorId;
    @Column(name = "idempotency_key")
    String idempotencyKey;
    @Column(name = "operation")
    String operation;
    @Column(name = "payload_fingerprint")
    String payloadFingerprint;
    @Column(name = "created_at")
    Instant createdAt;
}

@Entity
@Table(name = "course_snapshot", schema = "public")
class CourseSnapshotEntity {
    @Id
    UUID id;
    @Column(name = "course_id")
    UUID courseId;
    @Column(name = "event")
    String event;
    @Column(name = "content_id")
    UUID contentId;
    @Column(name = "published_flag")
    boolean publishedFlag;
    @Column(name = "review_request_id")
    UUID reviewRequestId;
    @Column(name = "taken_at")
    Instant takenAt;
    @Column(name = "taken_by")
    UUID takenBy;
}

@Entity
@Table(name = "course_snapshot_binding", schema = "public")
class CourseSnapshotBindingEntity {
    @Id
    UUID id;
    @Column(name = "snapshot_id")
    UUID snapshotId;
    @Column(name = "target_type")
    String targetType;
    @Column(name = "target_id")
    UUID targetId;
    @Column(name = "material_id")
    UUID materialId;
    @Column(name = "material_name_snapshot")
    String materialNameSnapshot;
    @Column(name = "material_version_label_snapshot")
    String materialVersionLabelSnapshot;
}

@Entity
@Table(name = "course_publication", schema = "public")
class CoursePublicationEntity {
    @Id
    @Column(name = "content_id")
    UUID contentId;
    @Column(name = "course_id")
    UUID courseId;
    @Column(name = "expected_published_content_id")
    UUID expectedPublishedContentId;
    @Column(name = "publication_epoch")
    long publicationEpoch;
    @Column(name = "status")
    String status;
    @Column(name = "attempt")
    long attempt;
    @Column(name = "failure_code")
    String failureCode;
    @Column(name = "input_digest")
    String inputDigest;
    @Column(name = "index_scope")
    String indexScope;
    @Column(name = "receipt_checked_at")
    Instant receiptCheckedAt;
    @Column(name = "created_at")
    Instant createdAt;
    @Column(name = "updated_at")
    Instant updatedAt;
}
