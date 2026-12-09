"""Apply the BSP "This is an infobase copy" decision to an owned file copy."""
import argparse
from hashlib import file_digest
import json
from pathlib import Path
import sys

def snapshot(db, marker):
    state = db.Константы.ПараметрыБлокировкиРаботыСВнешнимиРесурсами.Получить().Получить()
    if state is None:
        return {"blocked": None, "identity": None, "marker_matches": False, "disabled_jobs": None}
    identity = db.String(state.ИдентификаторБазы)
    marker_text = marker.read_text(encoding="utf-8-sig") if marker.is_file() else ""
    marker_identity = marker_text.partition("\n")[0].strip()
    return {
        "blocked": state.РаботаСВнешнимиРесурсамиЗаблокирована,
        "identity": identity,
        "marker_matches": bool(identity and marker_identity and marker_identity.casefold() == identity.casefold()),
        "disabled_jobs": state.ОтключенныеЗадания.Count(),
    }


def file_identity(path):
    info = path.stat()
    if not info.st_ino:
        raise ValueError("The file system does not expose a stable infobase file identity")
    return [info.st_dev, info.st_ino]


def sha256(path):
    with path.open("rb") as stream:
        return file_digest(stream, "sha256").hexdigest()


def verify_copy(receipt, previous):
    target = Path(receipt["target"]).resolve(strict=True)
    original = Path(receipt["source"]).resolve(strict=True)
    if (not target.is_file() or not original.is_file() or target.name.casefold() != "1cv8.1cd"
            or original.name.casefold() != "1cv8.1cd" or target.samefile(original)):
        raise ValueError("The receipt must identify two distinct file infobases")

    proof = {"source": str(original), "target": str(target), "source_file_id": file_identity(original),
             "target_file_id": file_identity(target), "sha256": receipt["sha256"]}
    if previous:
        if (previous.get("status") not in {"confirmed", "already_confirmed"}
                or previous.get("copy") != proof):
            raise ValueError("The previous confirmation belongs to a different file copy")
    else:
        for path in (original, target):
            before = path.stat()
            digest = sha256(path)
            after = path.stat()
            if (digest != proof["sha256"] or before.st_mtime_ns != after.st_mtime_ns
                    or before.st_size != after.st_size or before.st_ino != after.st_ino):
                raise ValueError("The original or copy differs from the verified copy receipt")
        if file_identity(original) != proof["source_file_id"] or file_identity(target) != proof["target_file_id"]:
            raise ValueError("The original or copy was replaced during verification")
    return target, proof


def settle_copy(db, marker, result, apply, previous):
    if not db.ОбщегоНазначения.ИнформационнаяБазаФайловая():
        raise RuntimeError("BSP has not identified this infobase as file-based")
    before = snapshot(db, marker)
    result["before"] = before
    if previous:
        original_identity = previous["source_bsp_identity"]
        if (before["blocked"] is not True or not before["marker_matches"] or not before["identity"]
                or before["identity"] == original_identity or before["identity"] != previous["after"]["identity"]):
            raise RuntimeError("The current BSP identity or blocking state differs from the previous confirmation")
        result.update(status="already_confirmed", source_bsp_identity=original_identity, after=before)
        return

    original_identity = before["identity"]
    result["source_bsp_identity"] = original_identity
    if not apply:
        result["status"] = "preview"
        return

    # Even a matching marker may have come from the original. Fresh copies need their own BSP identity.
    db.БлокировкаРаботыСВнешнимиРесурсами.ЗапретитьРаботуСВнешнимиРесурсами()
    after = snapshot(db, marker)
    result["after"] = after
    if (after["blocked"] is not True or not after["marker_matches"] or not after["identity"]
            or after["identity"] == original_identity):
        raise RuntimeError("BSP did not confirm the copy with a new matching identity")
    result["status"] = "confirmed"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--copy-receipt", type=Path, required=True,
                        help="Existing ownership receipt containing the original and copied 1Cv8.1CD paths")
    parser.add_argument("--login-file", type=Path, help="Local JSON file with user and optional password")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--previous-confirmation", type=Path,
                        help="Prior confirmation from this helper for the same physical copy")
    parser.add_argument("--apply", action="store_true", help="Confirm the copy decision and retain external blocking")
    args = parser.parse_args()
    receipt = json.loads(args.copy_receipt.read_bytes())
    previous = json.loads(args.previous_confirmation.read_bytes()) if args.previous_confirmation else None
    try:
        target, copy = verify_copy(receipt, previous)
    except (KeyError, OSError, ValueError) as error:
        parser.error(str(error))
    base = target.parent
    login = json.loads(args.login_file.read_bytes()) if args.login_file else {"user": "Администратор"}
    user = login["user"]
    password = login.get("password", "")
    if '"' in user or '"' in password:
        parser.error("Unsupported quotation mark in connection credentials")

    marker = base / "DoNotCopy.txt"
    result = {"status": "failed", "base": str(base), "decision": "copy", "requested_apply": args.apply,
              "copy": copy}
    with args.output.open("x", encoding="utf-8") as output:
        try:
            from win32com.client import Dispatch

            if file_identity(target) != copy["target_file_id"]:
                raise RuntimeError("The copied infobase was replaced before connection")
            connection = f'File="{base}";Usr="{user}";Pwd="{password}";'
            db = Dispatch("V83.COMConnector").Connect(connection)
            result["configuration"] = db.Metadata.Name
            result["configuration_version"] = db.Metadata.Version
            settle_copy(db, marker, result, args.apply, previous)
        except Exception as error:
            result["error_type"] = type(error).__name__
            message = str(error)
            result["error"] = message.replace(password, "<redacted>") if password else message
        finally:
            json.dump(result, output, ensure_ascii=False, indent=2)
            output.write("\n")
    sys.stdout.reconfigure(encoding="utf-8")
    print(json.dumps(result, ensure_ascii=False))
    return 1 if result["status"] == "failed" else 0


if __name__ == "__main__":
    raise SystemExit(main())
