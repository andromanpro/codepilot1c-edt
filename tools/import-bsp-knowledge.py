"""Import pinned, attributed BSP Markdown resources into the shipped skill catalog."""
import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
import zipfile


ROOT = Path(__file__).resolve().parent.parent
SOURCES = {
    "brake71": ("1c-ssl-skills", "aa43038b18844e19085df3e63ee08a8e7b94a361"),
    "Desko77": ("claude-code-skills-1c", "af48dc0c29f1dbe68019a96fce30c2735b036aca"),
}
ARCHIVE_SHA256 = {
    "brake71": "9594037d43df70a828877e985cf72b5bbc1ea9bf2cf3701977e6a8fdcac5dcf4",
    "Desko77": "50b4913c812c44fa8d773ee4e49e4ba7afcf0caae6d92147e227e68e0f001a2e",
}


def digest(data):
    return hashlib.sha256(data).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--archive-dir", required=True, type=Path)
    parser.add_argument("--canonical-skill", required=True, type=Path)
    args = parser.parse_args()
    output = ROOT / "bundles/com.codepilot1c.core/skills/bsp"
    records = {}
    payloads = {}
    archives = {}
    for owner, (repository, commit) in SOURCES.items():
        path = args.archive_dir / f"{owner}-{repository}-{commit}.zip"
        if digest(path.read_bytes()) != ARCHIVE_SHA256[owner]:
            raise ValueError("The pinned source archive changed: " + owner)
        archives[owner] = zipfile.ZipFile(path)

    def add(owner, source, target):
        repository, commit = SOURCES[owner]
        archive = archives[owner]
        prefix = f"{repository}-{commit}/"
        data = archive.read(prefix + source)
        relative = PurePosixPath(target)
        if relative.is_absolute() or ".." in relative.parts:
            raise ValueError("Confined output path required")
        data.decode("utf-8")
        payloads[target] = data
        records[target] = {
            "sha256": digest(data),
            "repository": f"https://github.com/{owner}/{repository}",
            "commit": commit,
            "source_path": source,
            "license": "MIT",
        }

    try:
        archive = archives["brake71"]
        repository, commit = SOURCES["brake71"]
        prefix = f"{repository}-{commit}/skills/bsp/references/"
        references = sorted(name for name in archive.namelist() if name.startswith(prefix) and name.endswith(".md"))
        if len(references) != 24:
            raise ValueError("The pinned BSP source must contain its 24 reference sections")
        for name in references:
            leaf = PurePosixPath(name).name
            add("brake71", "skills/bsp/references/" + leaf, "references/" + leaf)
        add("brake71", "LICENSE", "licenses/brake71-MIT.md")
        add("Desko77", "LICENSE.md", "licenses/Desko77-MIT.md")
        for name in ["attachable-commands", "printing", "base-functionality", "external-reports-processors"]:
            add("Desko77", f"skills/1c-ssl-patterns/references/{name}.md", f"references/desko/{name}.md")
        for name in ["1c-bsp-command", "1c-bsp-registration"]:
            add("Desko77", f"skills/{name}/SKILL.md", f"references/desko/{name}.md")
        for name in ["licenses/brake71-MIT.md", "licenses/Desko77-MIT.md"]:
            if b"MIT License" not in payloads[name]:
                raise ValueError("The complete upstream MIT license is required")

        canonical_bytes = args.canonical_skill.read_bytes()
        canonical = canonical_bytes.decode("utf-8-sig").replace("\r\n", "\n")
        workflow = canonical.split("## Порядок работы\n", 1)[1].split("## Чтение установленного справочника\n", 1)[0]
        navigation = canonical.split("## Навигация по задачам\n", 1)[1].split("## Шаблоны поиска по выгрузке конфигурации\n", 1)[0]
        header = '''---
name: bsp
description: "Применение БСП в прикладной разработке 1С. Поиск готового механизма, публичного API, контекста выполнения и ограничений фактической конфигурации."
---

# БСП в EDT

Справочник основан на БСП 3.1.11. Версию БСП и наличие методов проверяйте по назначенной конфигурации.

Начните с подходящей темы ниже. Для чтения вызывайте `skill` с `name=bsp`, относительным `resource`, `start_line` и `line_count`. Продолжение выдачи указано в `next_line`. Каждый ответ содержит SHA-256 выбранного ресурса, версию набора и сведения об источнике.

В EDT используйте семантический поиск модулей и методов, чтение их исходников, деталей метаданных и ссылок через каталог установленного плагина. Примеры `src/cf` и `bsp_api.py` в материалах относятся к XML-выгрузке. В EDT проверяйте те же сигнатуры, регионы и контекст через семантические инструменты. Изменения выполняйте через назначенные инструменты EDT.

Архитектор задаёт решение, существенные правила и ограничения. При отсутствующем API, противоречии или необходимости изменить архитектуру запросите уточнение через `ask_architect` до зависимой правки. Сохраняйте сообщения об ошибках и предусмотренное поведение потребителей.

## Порядок работы

'''
        tail = '''
## Дополнительные сценарии

Материалы Desko77 доступны адресно.

- `references/desko/attachable-commands.md` описывает подключаемые команды.
- `references/desko/printing.md` описывает печать.
- `references/desko/base-functionality.md` описывает общие функции и сообщения.
- `references/desko/external-reports-processors.md` описывает дополнительные отчёты и обработки.
- `references/desko/1c-bsp-command.md` описывает добавление команды обработки.
- `references/desko/1c-bsp-registration.md` описывает регистрацию обработки.

Версия, первичный путь, автор и MIT каждого материала закреплены в PROVENANCE.json. Лицензии включены в licenses/. Сигнатуры из справочника требуют сверки по целевому потребителю.
'''
        payloads["SKILL.md"] = (header + workflow + "\n## Навигация по задачам\n\n" + navigation + tail).encode("utf-8")
        records["SKILL.md"] = {
            "sha256": digest(payloads["SKILL.md"]),
            "author": "EDT Agent Bridge contributors",
            "source": "EDT adaptation of the canonical BSP workflow",
            "canonical_sha256": digest(canonical_bytes),
            "upstream_repository": "https://github.com/brake71/1c-ssl-skills",
            "upstream_commit": SOURCES["brake71"][1],
            "license": "AGPL-3.0-only for the EDT adaptation; MIT for upstream materials",
        }
        if output.exists():
            previous = json.loads((output / "PROVENANCE.json").read_text(encoding="utf-8"))
            for name, record in previous["resources"].items():
                if digest((output / name).read_bytes()) != record["sha256"]:
                    raise ValueError("Preserve modified BSP resource before import: " + name)
            if set(previous["resources"]) != set(payloads):
                raise ValueError("Source-set changes require an explicit migration of obsolete resources")
        manifest = {"schema_version": 1, "version": "bsp-edt-20261115-1", "reference_bsp_version": "3.1.11", "resources": records}
        for name, data in payloads.items():
            path = output / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)
        (output / "PROVENANCE.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(json.dumps({"resources": len(payloads), "bytes": sum(map(len, payloads.values())), "version": manifest["version"]}))
    finally:
        for archive in archives.values():
            archive.close()


if __name__ == "__main__":
    main()
