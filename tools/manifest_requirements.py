"""Reject duplicate OSGi requirements before compiling a product bundle."""

import re
import shlex


def validate_manifest_requirements(text):
    unfolded = text.replace("\r\n", "\n").replace("\n ", "")
    headers = {}
    for line in unfolded.splitlines():
        if not line:
            continue
        name, separator, value = line.partition(":")
        if not separator or not name:
            raise ValueError("Invalid bundle manifest header")
        key = name.casefold()
        if key in headers:
            raise ValueError("Duplicate bundle manifest header: " + name)
        headers[key] = value.strip()
    for name in ["import-package", "export-package", "require-bundle"]:
        value = re.sub(r"\s*(:?=)\s*", r"\1", headers.get(name, ""))
        lexer = shlex.shlex(value, posix=True, punctuation_chars=",;")
        lexer.whitespace_split = True
        lexer.commenters = ""
        components = set()
        attributes = False
        for token in lexer:
            if token == ",":
                attributes = False
            elif token == ";":
                continue
            elif "=" in token:
                attributes = True
            elif not attributes:
                if token in components:
                    raise ValueError("Duplicate " + name + " component: " + token)
                components.add(token)
