#!/usr/bin/env python3
"""Test-only SQL seed fixture for the I02-05 eligibility browser acceptance.

Scope is deliberately narrow: four synthetic accounts (student, teachers A/B, admin)
and one minimal published course/section/material graph.  Rows exist only because
registration/mail verification, course publication verification and OSS material
upload cannot be reached without the external services that this browser path must
not call.  Security state (sessions), notifications, feedback and maintenance items
are never seeded here; the acceptance spec creates those through the public HTTP API
after real browser sign-in.

The caller supplies I0205_SYNTHETIC_PASSWORD in the process environment.  Passwords
never enter the manifest, SQL logs or checked-in files; only the backend-compatible
PBKDF2-SHA-256 hash is written to the generated SQL file outside the repository.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
import re
import secrets
import uuid
from pathlib import Path

PBKDF2_ITERATIONS = 210_000
PBKDF2_PREFIX = f"pbkdf2-sha256${PBKDF2_ITERATIONS}$"
UUID_NAMESPACE = uuid.UUID("d9f9986e-2df5-4c8d-ae24-7b156c297a2e")
TAG_PATTERN = re.compile(r"^[a-z0-9][a-z0-9-]{2,23}$")


def password_hash(password: str) -> str:
    salt = secrets.token_bytes(16)
    digest = hashlib.pbkdf2_hmac(
        "sha256", password.encode("utf-8"), salt, PBKDF2_ITERATIONS, dklen=32
    )
    enc = lambda value: base64.urlsafe_b64encode(value).rstrip(b"=").decode("ascii")
    return f"{PBKDF2_PREFIX}{enc(salt)}${enc(digest)}"


def fixture_id(tag: str, name: str) -> str:
    return str(uuid.uuid5(UUID_NAMESPACE, f"i0205-eligibility:{tag}:{name}"))


def sql_text(value: str) -> str:
    return "'" + value.replace("'", "''") + "'"


def account_insert(
    account_id: str,
    email: str,
    display_name: str,
    stored_hash: str,
    role: str,
    qualification: str,
) -> str:
    return f"""INSERT INTO public.account
    (id, email_normalized, display_name, password_hash, email_verified_at, avatar_object_id,
     role, teacher_qualification_status, account_status, credential_version, revision,
     created_at, updated_at)
VALUES
    ({sql_text(account_id)}, {sql_text(email)}, {sql_text(display_name)}, {sql_text(stored_hash)},
     now(), NULL, {sql_text(role)}, {sql_text(qualification)}, 'ENABLED', 1, 1, now(), now());"""


def build_sql(tag: str, password: str) -> tuple[str, dict]:
    ids = {
        "student": fixture_id(tag, "account:student"),
        "teacherA": fixture_id(tag, "account:teacher-a"),
        "teacherB": fixture_id(tag, "account:teacher-b"),
        "admin": fixture_id(tag, "account:admin"),
        "category": fixture_id(tag, "category"),
        "course": fixture_id(tag, "course"),
        "content": fixture_id(tag, "course-content"),
        "chapterRow": fixture_id(tag, "chapter-row"),
        "chapter": fixture_id(tag, "chapter"),
        "sectionRow": fixture_id(tag, "section-row"),
        "section": fixture_id(tag, "section"),
        "maintainer": fixture_id(tag, "maintainer-a"),
        "material": fixture_id(tag, "material"),
        "materialVersion": fixture_id(tag, "material-version"),
        "materialObject": fixture_id(tag, "material-object"),
        "materialFile": fixture_id(tag, "material-file"),
        "materialUpload": fixture_id(tag, "material-upload"),
        "binding": fixture_id(tag, "binding"),
    }
    accounts = {
        "student": {
            "accountId": ids["student"],
            "email": f"i0205.{tag}.student@example.test",
            "displayName": f"I0205 Student {tag}",
        },
        "teacherA": {
            "accountId": ids["teacherA"],
            "email": f"i0205.{tag}.teacher.a@example.test",
            "displayName": f"I0205 Teacher A {tag}",
        },
        "teacherB": {
            "accountId": ids["teacherB"],
            "email": f"i0205.{tag}.teacher.b@example.test",
            "displayName": f"I0205 Teacher B {tag}",
        },
        "admin": {
            "accountId": ids["admin"],
            "email": f"i0205.{tag}.admin@example.test",
            "displayName": f"I0205 Admin {tag}",
        },
    }
    course_title = f"I0205 Course {tag}"
    material_title = f"I0205 Material {tag}"
    section_title = f"I0205 Section {tag}"
    category_title = f"I0205 Category {tag}"
    material_text = f"Synthetic acceptance material for {tag}.\n".encode("utf-8")
    material_checksum = hashlib.sha256(material_text).hexdigest()
    file_set_fingerprint = hashlib.sha256(f"{tag}:file-set".encode("utf-8")).hexdigest()
    material_object_key = f"i0205/{tag}/material.txt"

    statements = [
        "-- Test-only seed for I02-05 eligibility browser acceptance.",
        "-- Accounts and one published course/section/material only. No notification,",
        "-- feedback, maintenance, session or read-state rows are seeded.",
        "BEGIN;",
        account_insert(
            ids["student"],
            accounts["student"]["email"],
            accounts["student"]["displayName"],
            password_hash(password),
            "STUDENT",
            "NONE",
        ),
        account_insert(
            ids["teacherA"],
            accounts["teacherA"]["email"],
            accounts["teacherA"]["displayName"],
            password_hash(password),
            "TEACHER",
            "APPROVED",
        ),
        account_insert(
            ids["teacherB"],
            accounts["teacherB"]["email"],
            accounts["teacherB"]["displayName"],
            password_hash(password),
            "TEACHER",
            "APPROVED",
        ),
        account_insert(
            ids["admin"],
            accounts["admin"]["email"],
            accounts["admin"]["displayName"],
            password_hash(password),
            "ADMIN",
            "APPROVED",
        ),
        f"""INSERT INTO public.course_category
    (id, name, normalized_name, status, directory_revision, proposed_for_course_id,
     sort_order, updated_at)
VALUES
    ({sql_text(ids["category"])}, {sql_text(category_title)},
     {sql_text(f"i0205-category-{tag}")}, 'ACTIVE', 1, NULL, 0, now());""",
        f"""INSERT INTO public.course
    (id, name, created_by, created_at, current_published_content_id, draft_revision,
     row_version, first_published_at, publication_epoch, publication_status,
     last_publication_error, updated_at)
VALUES
    ({sql_text(ids["course"])}, {sql_text(course_title)}, {sql_text(ids["teacherA"])},
     now() - interval '3 minutes', NULL, 0, 1, now() - interval '2 minutes', 1,
     'PUBLISHED', NULL, now() - interval '2 minutes');""",
        f"""INSERT INTO public.course_content
    (id, course_id, kind, revision, name, intro, category_id, created_at)
VALUES
    ({sql_text(ids["content"])}, {sql_text(ids["course"])}, 'PUBLISHED', 1,
     {sql_text(course_title)}, 'Synthetic published course for eligibility acceptance.',
     {sql_text(ids["category"])}, now() - interval '2 minutes');""",
        f"""UPDATE public.course
SET current_published_content_id = {sql_text(ids["content"])}
WHERE id = {sql_text(ids["course"])};""",
        f"""INSERT INTO public.course_chapter
    (id, chapter_id, content_id, seq, title)
VALUES
    ({sql_text(ids["chapterRow"])}, {sql_text(ids["chapter"])},
     {sql_text(ids["content"])}, 0, 'Chapter 1');""",
        f"""INSERT INTO public.course_section
    (id, section_id, content_id, chapter_id, seq, title, body_markdown)
VALUES
    ({sql_text(ids["sectionRow"])}, {sql_text(ids["section"])},
     {sql_text(ids["content"])}, {sql_text(ids["chapter"])}, 0,
     {sql_text(section_title)}, 'Synthetic section body.');""",
        f"""INSERT INTO public.course_maintainer
    (id, course_id, account_id, granted_by, granted_at)
VALUES
    ({sql_text(ids["maintainer"])}, {sql_text(ids["course"])},
     {sql_text(ids["teacherA"])}, {sql_text(ids["teacherA"])}, now() - interval '3 minutes');""",
        f"""INSERT INTO public.material
    (id, name, current_maintainer_id, restrict_new_binding, created_by, created_at,
     row_version, source_revision)
VALUES
    ({sql_text(ids["material"])}, {sql_text(material_title)}, {sql_text(ids["teacherA"])},
     false, {sql_text(ids["teacherA"])}, now() - interval '2 minutes', 1, 1);""",
        f"""INSERT INTO public.material_version
    (id, material_id, version_no, version_status, version_note, submitted_at,
     effective_at, file_set_fingerprint, index_input_digest, withdrawn_at, withdraw_reason,
     created_by, created_at, row_version)
VALUES
    ({sql_text(ids["materialVersion"])}, {sql_text(ids["material"])}, 1, 'AVAILABLE',
     'Synthetic published material', now() - interval '2 minutes',
     now() - interval '1 minute', {sql_text(file_set_fingerprint)}, 'content-hash', NULL, NULL,
     {sql_text(ids["teacherA"])}, now() - interval '2 minutes', 2);""",
        f"""INSERT INTO public.material_object
    (id, object_key, object_status, media_type, size_bytes, checksum,
     checksum_algorithm, created_at)
VALUES
    ({sql_text(ids["materialObject"])}, {sql_text(material_object_key)}, 'CONFIRMED',
     'text/plain', {len(material_text)}, {sql_text(material_checksum)}, 'SHA-256', now());""",
        f"""INSERT INTO public.material_file
    (id, version_id, upload_id, object_id, file_name, media_type, size_bytes,
     checksum, upload_status, extraction_status, created_at)
VALUES
    ({sql_text(ids["materialFile"])}, {sql_text(ids["materialVersion"])},
     {sql_text(ids["materialUpload"])}, {sql_text(ids["materialObject"])},
     {sql_text(f"i0205-material-{tag}.txt")}, 'text/plain', {len(material_text)},
     {sql_text(material_checksum)}, 'CONFIRMED', 'READY', now());""",
        f"""INSERT INTO public.course_binding
    (id, content_id, target_type, target_id, material_id, created_by, created_at)
VALUES
    ({sql_text(ids["binding"])}, {sql_text(ids["content"])}, 'SECTION',
     {sql_text(ids["section"])}, {sql_text(ids["material"])},
     {sql_text(ids["teacherA"])}, now() - interval '1 minute');""",
        "COMMIT;",
    ]
    manifest = {
        "tag": tag,
        "accounts": accounts,
        "publishedCourse": {
            "courseId": ids["course"],
            "contentId": ids["content"],
            "categoryId": ids["category"],
            "chapterId": ids["chapter"],
            "sectionId": ids["section"],
            "title": course_title,
            "materialId": ids["material"],
            "materialVersionId": ids["materialVersion"],
            "materialFileId": ids["materialFile"],
            "materialTitle": material_title,
        },
    }
    return "\n".join(statements) + "\n", manifest


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Generate the narrowly scoped I02-05 browser acceptance seed SQL."
    )
    parser.add_argument("--output-dir", required=True, type=Path)
    parser.add_argument("--run-tag", default=None)
    args = parser.parse_args()

    password = os.environ.get("I0205_SYNTHETIC_PASSWORD", "")
    if not 12 <= len(password) <= 256:
        raise SystemExit(
            "Set I0205_SYNTHETIC_PASSWORD to a 12-256 character synthetic password"
        )
    tag = args.run_tag or secrets.token_hex(6)
    if not TAG_PATTERN.fullmatch(tag):
        raise SystemExit("--run-tag must match [a-z0-9][a-z0-9-]{2,23}")

    output_dir: Path = args.output_dir
    output_dir.mkdir(parents=True, exist_ok=True)
    os.chmod(output_dir, 0o700)
    sql, manifest = build_sql(tag, password)
    sql_path = output_dir / "i0205-seed.sql"
    manifest_path = output_dir / "i0205-manifest.json"
    sql_path.write_text(sql, encoding="utf-8")
    manifest_path.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    for path in (sql_path, manifest_path):
        os.chmod(path, 0o600)
    print(f"Generated seed SQL and manifest under {output_dir}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
