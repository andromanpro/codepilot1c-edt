"""Import Jira Cloud work for an EDT architect and return verified worker results."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import tomllib
from urllib.parse import urlencode, urlunsplit
from uuid import UUID

sys.path.insert(0, str(Path(__file__).resolve().parent / "worker-pilot"))
from codex_appserver import CodexAppServer, ProtocolError, write_json

SERVER = "atlassian"
ISSUE_FIELDS = ["summary", "description", "updated"]
KEY = re.compile(r"[A-Z][A-Z0-9_]*-[1-9][0-9]*")
SITE = re.compile(r"https://[a-z0-9][a-z0-9-]*\.atlassian\.net")
SHA256 = re.compile(r"[a-f0-9]{64}")


def digest(value):
    return hashlib.sha256(json.dumps(value, ensure_ascii=False, sort_keys=True).encode()).hexdigest()


def checked_site(value):
    site = value.rstrip("/")
    if not SITE.fullmatch(site):
        raise ValueError("Use the HTTPS address of a Jira Cloud site")
    return site


class Jira:
    def __init__(self, client, site):
        self.client = client
        self.site = checked_site(site)
        client.request("initialize", {
            "clientInfo": {"name": "edt-dark-factory-jira", "version": "1.0"},
            "capabilities": {"experimentalApi": True},
        })
        client.send({"method": "initialized", "params": {}})
        self.thread_id = client.request("thread/start", {"ephemeral": True})["thread"]["id"]
        rows = client.request("mcpServerStatus/list", {
            "threadId": self.thread_id, "serverName": SERVER, "detail": "toolsAndAuthOnly",
        })["data"]
        self.tools = next((row["tools"] for row in rows if row["name"] == SERVER), {})
        sites = self.call("getAccessibleAtlassianResources")["resources"]
        self.cloud_id = next((item["cloudId"] for item in sites
                              if item.get("url", "").rstrip("/") == self.site), None)
        if not self.cloud_id:
            raise ValueError("The authenticated Atlassian connection cannot see this Jira site")

    def call(self, tool_name, **arguments):
        if tool_name not in self.tools:
            raise ValueError(f"Atlassian MCP did not offer {tool_name} with the current authorization")
        response = self.client.request("mcpServer/tool/call", {
            "threadId": self.thread_id, "server": SERVER, "tool": tool_name, "arguments": arguments,
        })
        if response.get("isError"):
            raise ProtocolError(f"Jira rejected {tool_name}")
        # Jira's text result carries the same data envelope for issues, sites
        # and comments. The optional structured projection varies by tool.
        blocks = [part["text"] for part in response["content"] if part.get("type") == "text"]
        if len(blocks) != 1:
            raise ProtocolError(f"Unexpected Atlassian MCP response for {tool_name}")
        payload = json.loads(blocks[0])
        if not isinstance(payload, dict) or not isinstance(payload.get("data"), dict):
            raise ProtocolError(f"Missing Jira data for {tool_name}")
        return payload["data"]

    def issue(self, key):
        if not KEY.fullmatch(key):
            raise ValueError("Expected a Jira issue key such as TEAM-42")
        issue = self.call("getJiraIssue", cloudId=self.cloud_id, issueIdOrKey=key,
                          fields=ISSUE_FIELDS, responseContentFormat="markdown")
        if issue.get("key") != key or not str(issue.get("id", "")).isdigit():
            raise ProtocolError("Jira returned a different or unidentified issue")
        return issue

    def find_comment(self, key, marker):
        start = 0
        while True:
            page = self.call("listJiraIssueComments", cloudId=self.cloud_id, issueIdOrKey=key,
                             startAt=start, maxResults=20, orderBy="-created", view="full")
            comments = page["comments"]
            for comment in comments:
                if marker in json.dumps(comment.get("body"), ensure_ascii=False):
                    return str(comment["id"])
            start += len(comments)
            if start >= page["total"]:
                return None
            if not comments:
                raise ProtocolError("Jira comment pagination stopped before its reported total")

    def add_comment(self, key, body):
        comment = self.call("addOrEditJiraIssueComment", cloudId=self.cloud_id,
                            issueIdOrKey=key, body=body, contentFormat="markdown")
        if not str(comment.get("id", "")).isdigit():
            raise ProtocolError("Jira did not return a comment ID. Reconcile before retrying.")
        return str(comment["id"])


def snapshot(site, issue):
    site = checked_site(site)
    fields = issue["fields"]
    summary, description = fields["summary"], fields.get("description") or ""
    if not isinstance(summary, str) or not summary.strip() or not isinstance(description, str):
        raise ProtocolError("Jira did not provide a textual title and description")
    revision = digest([summary, description])
    key = issue["key"]
    return {"site": site, "id": str(issue["id"]), "key": key,
            "url": f"{site}/browse/{key}", "updated": fields["updated"],
            "revision": revision, "summary": summary, "description": description}


def draft_task(site, issue, project_path=None):
    card = snapshot(site, issue)
    project = str(Path(project_path).resolve(strict=True)) if project_path else None
    if project and not Path(project).is_dir():
        raise ValueError("The selected EDT project path must be a directory")
    missing = []
    if not card["description"].strip():
        missing.append("issue_description")
    if project is None:
        missing.append("edt_project")
    request_id = "jira." + digest([card["site"], card["id"], card["revision"], project])
    seed = {"request_id": request_id, "project_path": project,
            "task": f'{card["key"]}: {card["summary"]}\n\n{card["description"]}'.strip()}
    return {"schema_version": 1, "source": card, "state": "needs_context" if missing else "architect_review",
            "missing": missing, "specification_seed": seed}


def edt_receipt(helper, job_id):
    job_id = str(UUID(job_id))
    def read(action):
        args = {"op": "agent_worker", "args": {"action": action, "job_id": job_id}}
        result = subprocess.run([sys.executable, "-X", "utf8", str(helper), "codepilot", "edt.edit", "-"],
                                input=json.dumps(args), capture_output=True, encoding="utf-8",
                                timeout=65, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        if result.returncode:
            raise ProtocolError(f"EDT rejected worker {action} (exit {result.returncode})")
        return json.loads(result.stdout)
    status = read("status")
    if status.get("status") != "COMPLETED" or status.get("acceptance_status") != "accepted":
        raise ValueError("The EDT worker job must be completed and accepted")
    return status, read("release_notes")


def prepare_delivery(directory, helper, job_id, binary=None, instructions=None, analysis=None, commit_url=None):
    job_id = str(UUID(job_id))
    _, notes = edt_receipt(helper, job_id)
    artifact = notes["artifact_sha256"]
    if notes["job_id"] != job_id or not SHA256.fullmatch(artifact):
        raise ValueError("EDT returned an invalid accepted delivery identity")
    if not binary and not commit_url:
        raise ValueError("Pass an approved binary or commit URL")
    if binary:
        if binary.suffix.lower() not in {".epf", ".erf", ".cfe", ".zip"} or any(
                document is None or document.suffix.lower() not in {".md", ".pdf", ".docx"}
                for document in (instructions, analysis)):
            raise ValueError("A binary delivery needs its user instructions and analysis")
    root = directory.resolve(strict=True)
    target = root / job_id
    with tempfile.TemporaryDirectory(prefix="prepare-", dir=root) as temp:
        stage = Path(temp) / "delivery"
        stage.mkdir()
        receipt = {"job_id": job_id, "artifact_sha256": artifact, "attachments": []}
        if commit_url:
            receipt["commit_url"] = commit_url
        if binary:
            files = [(binary, binary.name), (instructions, "instructions" + instructions.suffix),
                     (analysis, "analysis" + analysis.suffix)]
            for source, name in files:
                destination = stage / name
                if destination.exists():
                    raise ValueError("Delivery filenames collide")
                shutil.copyfile(source, destination)
                with destination.open("rb") as stream:
                    sha = hashlib.file_digest(stream, "sha256").hexdigest()
                if source == binary and sha != artifact:
                    raise ValueError("Binary checksum does not match the accepted EDT result")
                receipt["attachments"].append({"name": name, "sha256": sha})
        write_json(stage / "delivery.json", receipt)
        if not target.exists():
            try:
                stage.rename(target)
            except OSError:
                if not target.is_dir():
                    raise
        if target.is_symlink() or target.resolve().parent != root:
            raise ValueError("Delivery directory is outside the configured root")
        if json.loads((target / "delivery.json").read_text(encoding="utf-8")) != receipt:
            raise ValueError("Another delivery has already been staged for this EDT job")
        for entry in receipt["attachments"]:
            with (target / entry["name"]).open("rb") as stream:
                if hashlib.file_digest(stream, "sha256").hexdigest() != entry["sha256"]:
                    raise ValueError("The staged delivery is incomplete or has changed")
    return {"delivery": str(target / "delivery.json"), **receipt}


def acceptance_comment(draft, status, notes):
    if draft["state"] != "architect_review":
        raise ValueError("The Jira task is missing its description or its EDT project")
    if status.get("status") != "COMPLETED" or status.get("acceptance_status") != "accepted":
        raise ValueError("The EDT worker job must be completed and accepted")
    expected = draft["specification_seed"]["request_id"]
    if status.get("execution", {}).get("request_id") != expected or notes.get("job_id") != status.get("job_id"):
        raise ValueError("The EDT receipt belongs to a different task or revision")
    sha = notes.get("artifact_sha256", "")
    if not SHA256.fullmatch(sha):
        raise ValueError("The EDT receipt is missing a valid artifact SHA-256")
    unit_cases, ui_cases = notes["yaxunit_cases"], notes["ui_cases"]
    if not isinstance(unit_cases, list) or not isinstance(ui_cases, list):
        raise ValueError("EDT returned an invalid list of accepted checks")
    summary = (f"Доработка принята в EDT Dark Factory. Задание: {notes['job_id']}.\n\n"
               f"YAxUnit: {len(unit_cases)}, интерфейсные сценарии: {len(ui_cases)}.\n\n"
               f"SHA-256 принятого результата: {sha}.")
    return summary, digest([expected, notes["job_id"], notes["accepted_at"], sha])


def publish(jira, draft, message, publication_id, apply):
    card = draft["source"]
    current = snapshot(jira.site, jira.issue(card["key"]))
    if any(current[field] != card[field] for field in ("site", "id", "key", "revision")):
        raise ValueError("The Jira issue changed since import. Import its current revision first.")
    marker = "EDF-" + publication_id
    body = f"{message}\n\nКвитанция: {marker}"
    result = {"issue": card["key"], "revision": card["revision"], "comment": body}
    if not apply:
        return {**result, "state": "preview"}
    existing = jira.find_comment(card["key"], marker)
    comment_id = existing or jira.add_comment(card["key"], body)
    if not existing and jira.find_comment(card["key"], marker) != comment_id:
        raise ProtocolError("Jira returned a comment ID, but the comment was not confirmed by read-back")
    query = urlencode({"focusedCommentId": comment_id})
    comment_url = urlunsplit(("https", jira.site.removeprefix("https://"),
                              f"/browse/{card['key']}", query, ""))
    return {**result, "state": "already_published" if existing else "published",
            "comment_id": comment_id, "url": comment_url}


def parser():
    root = argparse.ArgumentParser(description=__doc__)
    root.add_argument("--site")
    root.add_argument("--codex-exe", type=Path, default=shutil.which("codex.exe") or shutil.which("codex"))
    commands = root.add_subparsers(dest="action", required=True)
    download = commands.add_parser("import", help="Save a draft for the architect")
    download.add_argument("key")
    download.add_argument("--project-path", type=Path)
    download.add_argument("--output", type=Path, required=True)
    upload = commands.add_parser("publish", help="Preview or publish an accepted EDT worker result")
    upload.add_argument("--draft", type=Path, required=True)
    upload.add_argument("--job", required=True)
    upload.add_argument("--edt-helper", type=Path, required=True)
    upload.add_argument("--apply", action="store_true")
    stage = commands.add_parser("prepare-delivery", help="Stage an accepted delivery for the EDT Jira queue")
    stage.add_argument("--job", required=True)
    stage.add_argument("--edt-helper", type=Path, required=True)
    stage.add_argument("--delivery-root", type=Path, required=True)
    stage.add_argument("--binary", type=Path)
    stage.add_argument("--instructions", type=Path)
    stage.add_argument("--analysis", type=Path)
    stage.add_argument("--commit-url")
    return root


def main():
    args = parser().parse_args()
    try:
        if args.action == "prepare-delivery":
            result = prepare_delivery(args.delivery_root, args.edt_helper, args.job,
                                      args.binary, args.instructions, args.analysis, args.commit_url)
            print(json.dumps(result, ensure_ascii=False, indent=2))
            return 0
        if args.site is None:
            raise ValueError("Pass --site with import or publish")
        site = checked_site(args.site)
        if args.codex_exe is None:
            raise ValueError("Codex executable unavailable. Pass --codex-exe.")
        if args.action == "publish":
            draft = json.loads(args.draft.read_text(encoding="utf-8"))
            if draft["schema_version"] != 1 or draft["source"]["site"] != site:
                raise ValueError("The draft belongs to a different site or schema")
            if draft["state"] != "architect_review":
                raise ValueError("The Jira task is missing its description or its EDT project")
            message, publication_id = acceptance_comment(draft, *edt_receipt(args.edt_helper, args.job))
        with tempfile.TemporaryDirectory(prefix="edf-jira-") as temp:
            command = [str(args.codex_exe), "app-server", "--stdio"]
            config = Path(os.environ.get("CODEX_HOME", Path.home() / ".codex")) / "config.toml"
            if config.is_file():
                servers = tomllib.loads(config.read_text(encoding="utf-8")).get("mcp_servers", {})
                for name in servers:
                    if name != SERVER and re.fullmatch(r"[A-Za-z0-9_-]+", name):
                        command += ["-c", f"mcp_servers.{name}.enabled=false"]
            client = CodexAppServer(command, Path.cwd(), Path(temp) / "protocol", os.environ.copy(),
                                    record_payloads=False)
            try:
                jira = Jira(client, site)
                if args.action == "import":
                    result = draft_task(site, jira.issue(args.key), args.project_path)
                    write_json(args.output, result)
                    result = {"draft": str(args.output), "issue": args.key,
                              "state": result["state"], "missing": result["missing"]}
                else:
                    result = publish(jira, draft, message, publication_id, args.apply)
            finally:
                client.close()
        print(json.dumps(result, ensure_ascii=False, indent=2))
    except (OSError, KeyError, TypeError, ValueError, RuntimeError, subprocess.TimeoutExpired) as error:
        print(str(error), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
