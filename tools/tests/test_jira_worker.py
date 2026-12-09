import importlib.util
import hashlib
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch


SPEC = importlib.util.spec_from_file_location("jira_worker", Path(__file__).parents[1] / "jira-worker.py")
worker = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(worker)

SITE = "https://sandbox.atlassian.net"
JOB = "9599c889-ffb1-41b4-bb77-6d704b5fcb3b"


def issue(description="Добавить проверку количества", updated="2026-11-30T10:20:00Z"):
    return {"id": "10001", "key": "DEMO-1",
            "fields": {"summary": "Проверка количества", "description": description, "updated": updated}}


class JiraWorkerTest(unittest.TestCase):
    def setUp(self):
        self.project = tempfile.TemporaryDirectory()
        self.addCleanup(self.project.cleanup)
        self.draft = worker.draft_task(SITE, issue(), self.project.name)
        self.status = {"job_id": JOB, "status": "COMPLETED", "acceptance_status": "accepted",
                       "execution": {"request_id": self.draft["specification_seed"]["request_id"]}}
        self.notes = {"job_id": JOB, "accepted_at": "2026-11-30T11:00:00Z", "artifact_sha256": "a" * 64,
                      "yaxunit_cases": ["check"], "ui_cases": ["form"]}
        self.jira = Mock(site=SITE)

    def test_incomplete_card_remains_a_draft(self):
        draft = worker.draft_task(SITE, issue(None))
        self.assertEqual(draft["state"], "needs_context")
        self.assertEqual(draft["missing"], ["issue_description", "edt_project"])
        self.assertEqual(draft["source"]["description"], "")
        self.assertIsNone(draft["specification_seed"]["project_path"])

    def test_revision_tracks_content_and_excludes_timestamp_changes_from_comment(self):
        later = worker.draft_task(SITE, issue(updated="2026-11-30T11:10:00Z"), self.project.name)
        edited = worker.draft_task(SITE, issue("Новые требования"), self.project.name)
        self.assertEqual(later["specification_seed"]["request_id"], self.status["execution"]["request_id"])
        self.assertNotEqual(edited["specification_seed"]["request_id"], self.status["execution"]["request_id"])

    def test_accepted_receipt_reports_the_verified_case_counts(self):
        summary, marker = worker.acceptance_comment(self.draft, self.status, self.notes)
        self.assertIn("YAxUnit: 1, интерфейсные сценарии: 1", summary)
        self.assertRegex(marker, "^[a-f0-9]{64}$")

    def test_no_publication_for_unaccepted_or_unrelated_jobs(self):
        with self.assertRaisesRegex(ValueError, "completed and accepted"):
            worker.acceptance_comment(self.draft, {**self.status, "acceptance_status": "not_reviewed"}, self.notes)
        with self.assertRaisesRegex(ValueError, "different task"):
            worker.acceptance_comment(self.draft, {**self.status, "execution": {"request_id": "unrelated"}}, self.notes)

    def test_stale_jira_text_blocks_publication(self):
        self.jira.issue.return_value = issue("Другое описание")
        with self.assertRaisesRegex(ValueError, "changed since import"):
            worker.publish(self.jira, self.draft, "Готово", "test", True)
        self.jira.add_comment.assert_not_called()

    def test_preview_sends_no_comment(self):
        self.jira.issue.return_value = issue()
        result = worker.publish(self.jira, self.draft, "Готово", "test", False)
        self.assertEqual(result["state"], "preview")
        self.jira.add_comment.assert_not_called()

    def test_publish_has_read_back_with_the_same_id(self):
        self.jira.issue.return_value = issue()
        self.jira.find_comment.side_effect = [None, "123"]
        self.jira.add_comment.return_value = "123"
        result = worker.publish(self.jira, self.draft, "Готово", "test", True)
        self.assertEqual(result["state"], "published")
        self.assertTrue(result["url"].endswith("?focusedCommentId=123"))
        self.jira.add_comment.assert_called_once_with("DEMO-1", "Готово\n\nКвитанция: EDF-test")

    def test_unverified_write_is_an_error_and_retry_reconciles_existing_comment(self):
        self.jira.issue.return_value = issue()
        self.jira.find_comment.side_effect = [None, None, "123"]
        self.jira.add_comment.return_value = "123"
        with self.assertRaisesRegex(worker.ProtocolError, "not confirmed"):
            worker.publish(self.jira, self.draft, "Готово", "test", True)
        result = worker.publish(self.jira, self.draft, "Готово", "test", True)
        self.assertEqual(result["state"], "already_published")
        self.jira.add_comment.assert_called_once()

    def test_staging_checks_binary_and_preserves_an_already_prepared_delivery(self):
        root = Path(self.project.name)
        binary = root / "Totals.erf"
        instruction = root / "how.md"
        analysis = root / "changes.md"
        binary.write_bytes(b"test fixture")
        instruction.write_text("Открыть отчёт.", encoding="utf-8")
        analysis.write_text("Сверен итог количества.", encoding="utf-8")
        approved = hashlib.sha256(binary.read_bytes()).hexdigest()
        notes = {**self.notes, "artifact_sha256": approved}
        with patch.object(worker, "edt_receipt", return_value=(self.status, notes)):
            args = (root, root / "edt.py", JOB, binary, instruction, analysis)
            first = worker.prepare_delivery(*args)
            self.assertEqual(first, worker.prepare_delivery(*args))
            self.assertEqual([item["name"] for item in first["attachments"]],
                             ["Totals.erf", "instructions.md", "analysis.md"])
            binary.write_bytes(b"changed")
            with self.assertRaisesRegex(ValueError, "checksum"):
                worker.prepare_delivery(*args)
