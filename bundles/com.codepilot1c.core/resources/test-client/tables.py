# SPDX-License-Identifier: AGPL-3.0-only
"""Bounded flat-table operations. Bulk reads explicitly change owned UI selection."""
import json
import re
from collections import Counter


class RowsUnproven(ValueError):
    pass


class TableEngine:
    def __init__(self, worker, rejected):
        self.w, self.Rejected = worker, rejected
        version = getattr(worker.client, "platform_version", "")
        if not re.fullmatch(r"\d+\.\d+\.\d+(?:\.\d+)?", version):
            raise rejected("A verified platform version is required for table operations")
        platform = tuple(map(int, version.split(".")[:3]))
        if platform < (8, 3, 6):
            raise rejected("Table operations require platform 8.3.6 or newer")
        self.native_rows = platform >= (8, 5, 1)
        self.available_columns = []
        self.other_rows = []

    def flag(self, guid, item):
        return self.w.wire.decode_bool(self.w.send(guid, item["key"], middle=b"\xe1", handle=item["handle"]))

    def guard(self, signature):
        window, form, public = self.w.form()
        if (window["key"], (form or {}).get("handle")) != signature:
            raise self.Rejected("Active form changed during table operation")

    def resolve(self, name, snapshot=None):
        window, form, public = self.w.form()
        table = self.w.one(self.w.elements(form), name, {"Table"})
        if snapshot is not None:
            prior = self.w.one(snapshot["elements"], name, {"Table"})
            if (prior["key"], prior["handle"]) != (table["key"], table["handle"]):
                raise self.Rejected("Table changed since observation")
        if self.flag(self.w.guids.CURRENT_VISIBLE, table) is not True:
            raise self.Rejected("Table is hidden or visibility is unknown")
        signature = (window["key"], (form or {}).get("handle"))
        columns, pending, visited = [], [(table["key"], 0)], set()
        while pending:
            parent, depth = pending.pop(0)
            if parent in visited or depth > 5 or len(visited) >= 100 or len(columns) > 100:
                raise self.Rejected("Table column tree exceeds limits")
            visited.add(parent)
            for item in self.w.collection(self.w.guids.GET_CHILD_OBJECTS, parent):
                if item["class"] == "EditField":
                    columns.append(item)
                elif item["class"] == "Group":
                    pending.append((item["key"], depth + 1))
        self.guard(signature)
        self.available_columns = columns
        return table, columns, signature

    def columns(self, columns, names):
        result = {}
        for name in names:
            col = self.w.one(columns, name, {"EditField"})
            title = col.get("title")
            if not title or sum(c.get("title") == title for c in columns) != 1:
                raise self.Rejected("Table column title is absent or ambiguous: " + name)
            result[name] = col
        return result

    def current(self, table):
        self.w.stage = "table.current_row"
        if self.native_rows:
            rows = self.w.wire.decode_rows(self.w.send(self.w.guids.GET_CURRENT_ROW, table["key"],
                                                       middle=b"\xe0\x4b\x55", handle=table["handle"]))
        else:
            editing = self.flag(self.w.guids.CURRENT_MODE_IS_EDIT, table)
            if editing is not False:
                raise self.Rejected("Finish row editing before selecting its descriptor")
            self.goto_current(table)
            rows = self.selected(table)
        if len(rows) > 1:
            raise self.Rejected("Ambiguous current row")
        return rows[0] if rows else None

    def row_identity(self, row):
        if self.native_rows:
            return row
        titles = [column.get("title") for column in self.available_columns]
        identity = {title: row[title] for title in titles if title in row}
        if not identity or any(titles.count(title) != 1 for title in identity):
            raise self.Rejected("Current row has no unambiguous observable cell identity")
        return identity

    def unique_anchor(self, row):
        identity = self.row_identity(row)
        if any(self.row_identity(other) == identity for other in self.other_rows):
            raise self.Rejected("Cell change would make the current row identity ambiguous")

    def anchor_matches(self, table, anchor, *, allow_selection=True):
        if self.native_rows:
            return self.current(table) == anchor
        editing = self.flag(self.w.guids.CURRENT_MODE_IS_EDIT, table)
        if editing is False and allow_selection:
            return self.current(table) == anchor
        if editing is not True and editing is not False:
            raise self.Rejected("Current row edit state is unknown")
        identity = self.row_identity(anchor)
        actual = {}
        for column in self.available_columns:
            title = column["title"]
            if title not in identity:
                continue
            try:
                actual[title] = self.read_cell(table, column)
            except self.Rejected:
                if identity[title] not in (None, ""):
                    raise
                # A null GetCellText never establishes empty text. A complete typed
                # value from this exact active InputField editor can establish it.
                current = self.w.collection(self.w.guids.GET_CURRENT_ITEM, table["key"], middle=b"\xe0\x4b\x55")
                if (editing is True and column.get("type") == "InputField" and len(current) == 1
                        and current[0]["key"] == column["key"] and current[0]["handle"] == column["handle"]):
                    actual[title] = self.w.value(column)
        if not actual:
            raise self.Rejected("Current row has no readable identity cells")
        if any(actual[title] != identity[title] for title in actual):
            return False
        if any(all(other.get(title) == value for title, value in actual.items()) for other in self.other_rows):
            raise self.Rejected("Readable current cells cannot distinguish the assigned row")
        return True

    def refresh_anchor(self, table, signature, expected, *, verify_current=True):
        rows = self.bulk(table, signature)
        identity = self.row_identity(expected)
        matching = [row for row in rows if self.row_identity(row) == identity]
        if len(matching) != 1:
            raise self.Rejected("Row handlers changed or duplicated the expected row identity")
        other_rows = [row for row in rows if self.row_identity(row) != identity]
        canonical = lambda row: json.dumps(row, sort_keys=True, ensure_ascii=False)
        if Counter(map(canonical, other_rows)) != Counter(map(canonical, self.other_rows)):
            raise self.Rejected("Row handlers changed data outside the assigned row")
        if verify_current and not self.anchor_matches(table, expected, allow_selection=False):
            raise self.Rejected("Current row changed during post-edit verification")

    def selected(self, table):
        return self.w.wire.decode_rows(self.w.send(self.w.guids.GET_SELECTED_ROWS, table["key"],
                                                 middle=b"\xe0\x4b\x55", handle=table["handle"]))

    def goto_current(self, table, *, toggle=False):
        self.w.dispatched = True
        raw = self.w.send(self.w.guids.GOTO_ROW, table["key"],
                          middle=self.w.wire.mk_gotorow(toggle_selection=toggle),
                          handle=table["handle"], pad=self.w.wire.GOTOROW_PAD)
        if self.w.wire.decode_goto_row(raw) is not True:
            raise self.Rejected("Could not establish the current row selection")

    def clear_selection(self, table):
        if self.native_rows:
            self.w.mutate(self.w.guids.DESELECT_ALL_ROWS, table["key"], handle=table["handle"])
        elif self.selected(table):
            self.goto_current(table)
            selected = self.selected(table)
            if len(selected) != 1:
                raise self.Rejected("Could not reduce selection to one current row")
            self.goto_current(table, toggle=True)
        if self.selected(table):
            raise self.Rejected("Could not establish empty table selection")

    def project(self, row, columns):
        result = {}
        for name, col in columns.items():
            if col["title"] not in row:
                raise self.Rejected("Requested cell is unavailable: " + name)
            value = row[col["title"]]
            if value is not None and (not isinstance(value, str) or len(value) > 4096):
                raise self.Rejected("Requested cell is unsupported or exceeds limit: " + name)
            # Null is explicitly unavailable, never invented empty text.
            result[name] = value
        return result

    def describe(self, request):
        table, columns, signature = self.resolve(request["table"])
        chosen = self.columns(columns, request["columns"])
        if not self.native_rows:
            raise self.Rejected("Observational current-row descriptors require platform 8.5.1 or newer")
        row = self.current(table)
        self.guard(signature)
        return {"name": request["table"], "columns": [{"name": n, "title": c["title"], "type": c.get("type")} for n,c in chosen.items()],
                "current_row": self.project(row, chosen) if row is not None else None,
                "scope": "current_row_only", "selection_changed": False}

    def bulk(self, table, signature):
        if self.flag(self.w.guids.CURRENT_MODE_IS_EDIT, table) is not False:
            raise self.Rejected("Finish the existing row edit before table reading or selection")
        self.guard(signature)
        # Start with known empty selection: a no-op SelectAllRows on a single-selection
        # table must not masquerade as a complete one-row table.
        self.clear_selection(table)
        self.w.mutate(self.w.guids.SELECT_ALL_ROWS, table["key"], handle=table["handle"])
        rows = self.w.wire.decode_rows(self.w.send(self.w.guids.GET_SELECTED_ROWS, table["key"],
                                                  middle=b"\xe0\x4b\x55", handle=table["handle"]))
        # Leave the final observed selection in place. A cleanup navigation can run
        # handlers and invalidate the row values that were just read.
        self.guard(signature)
        if not rows:
            raise RowsUnproven("No selected rows: empty and unavailable/single-selection tables cannot be distinguished")
        if len(rows) > 1000:
            raise self.Rejected("Table exceeds 1000-row scan limit")
        return rows

    def read_cell(self, table, col):
        raw = self.w.send(self.w.guids.GET_CELL_TEXT, table["key"], middle=self.w.wire.mk_cell(col["name"]), handle=table["handle"])
        decoded, text = self.w.wire.decode_cell_text(raw)
        if not decoded or text is None or len(text) > 4096:
            raise self.Rejected("Displayed cell text is unavailable; null does not prove empty text")
        return text

    def seek(self, table, columns, match, signature):
        self.w.dispatched = True  # Native read-kind navigation still changes UI state.
        self.w.send(self.w.guids.GOTO_FIRST_ROW, table["key"], middle=b"\xe1", handle=table["handle"])
        raw = self.w.send(self.w.guids.GOTO_ROW, table["key"],
                          middle=self.w.wire.mk_gotorow(fields=[(columns[n]["title"], v) for n,v in match.items()]),
                          handle=table["handle"], pad=self.w.wire.GOTOROW_PAD)
        if self.w.wire.decode_goto_row(raw) is not True:
            raise self.Rejected("Native row search did not confirm a match")
        row = self.current(table)
        if row is None or self.project(row, columns) != match:
            raise self.Rejected("Selected row differs from the exact criteria")
        self.guard(signature)

    def edit(self, table, columns, cells, signature, anchor):
        for name, value in cells.items():
            if anchor is None or not self.anchor_matches(table, anchor):
                raise self.Rejected("Current row changed before cell input")
            col = columns[name]
            self.unique_anchor(anchor)
            expected = dict(anchor)
            expected[col["title"]] = value
            self.unique_anchor(expected)
            if col.get("type") != "InputField":
                raise self.Rejected("Only ordinary InputField table cells support text input")
            for guid in (self.w.guids.CURRENT_VISIBLE, self.w.guids.CURRENT_ENABLE):
                if self.flag(guid, col) is not True:
                    raise self.Rejected("Cell is hidden or disabled")
            if self.flag(self.w.guids.CURRENT_READONLY, col) is not False:
                raise self.Rejected("Cell is read-only or its state is unknown")
            self.guard(signature)
            self.w.stage = "table.focus_cell"
            self.w.mutate(self.w.guids.ACTIVATE, col["key"], handle=col["handle"])
            self.w.stage = "table.current_cell"
            items = self.w.collection(self.w.guids.GET_CURRENT_ITEM, table["key"], middle=b"\xe0\x4b\x55")
            if not any(i["key"] == col["key"] for i in items):
                raise self.Rejected("Requested cell did not become current")
            mode = self.flag(self.w.guids.CURRENT_MODE_IS_EDIT, table)
            if mode is False:
                self.refresh_anchor(table, signature, anchor, verify_current=False)
                self.goto_current(table)
                current_items = self.w.collection(self.w.guids.GET_CURRENT_ITEM, table["key"], middle=b"\xe0\x4b\x55")
                if not any(item["key"] == col["key"] and item["handle"] == col["handle"] for item in current_items):
                    raise self.Rejected("Current cell changed while verifying the row after focus")
                self.w.mutate(self.w.guids.CHANGE_ROW, table["key"], handle=table["handle"])
            if self.flag(self.w.guids.CURRENT_MODE_IS_EDIT, table) is not True:
                raise self.Rejected("Row edit was refused")
            self.guard(signature)
            if not self.anchor_matches(table, anchor):
                raise self.Rejected("Current row changed while focusing or beginning cell edit")
            self.w.stage = "table.input_cell"
            self.w.mutate(self.w.guids.INPUT_TEXT if value else self.w.guids.CLEAR, col["key"],
                          self.w.wire.mk_input_text(value) if value else b"", col["handle"])
            self.w.stage = "table.finish_row_edit"
            self.w.mutate(self.w.guids.END_EDIT_ROW, table["key"], b"\xe1", table["handle"])
            self.guard(signature)
            if self.flag(self.w.guids.CURRENT_MODE_IS_EDIT, table) is not False or not self.anchor_matches(table, expected) or self.read_cell(table, col) != value:
                raise self.Rejected("Row/cell changed after EndEdit; inspect partial changes")
            self.refresh_anchor(table, signature, expected)
            anchor = expected

    def run(self, request, snapshot=None):
        table, available, signature = self.resolve(request["table"], snapshot)
        action = request["action"]
        match, cells = request.get("row_match", {}), request.get("cells", {})
        if any(value == "" for value in cells.values()):
            raise self.Rejected("Empty table-cell writes cannot be reliably verified in this stage")
        names = list(dict.fromkeys(request.get("columns", []) + list(match) + list(cells)))
        columns = self.columns(available, names)
        if action in {"table_add", "table_set"}:
            if self.flag(self.w.guids.CURRENT_ENABLE, table) is not True or self.flag(self.w.guids.CURRENT_READONLY, table) is not False:
                raise self.Rejected("Table is disabled or read-only")
            # Validate every target before any row/data change.
            for name in cells:
                col = columns[name]
                if col.get("type") != "InputField" or self.flag(self.w.guids.CURRENT_VISIBLE,col) is not True or self.flag(self.w.guids.CURRENT_ENABLE,col) is not True or self.flag(self.w.guids.CURRENT_READONLY,col) is not False:
                    raise self.Rejected("Requested column is unavailable for input: " + name)
        result = {"name": request["table"], "selection_changed": True, "scope": "current_filters_selectable_rows"}
        if action != "table_add":
            try:
                all_rows = self.bulk(table, signature)
                rows = [self.project(row, columns) for row in all_rows]
            except RowsUnproven:
                return dict(result,success=False,postcondition_verified=False,reason="table_rows_unproven",complete=False,row_count=None,data_changed=False)
            matches = [row for row in rows if all(row[n] == v for n,v in match.items())]
            if action == "table_read":
                offset, limit = int(request.get("offset",0)), int(request.get("max_rows",10))
                selected = [{n:r[n] for n in request["columns"]} for r in matches[offset:offset+limit]]
                if len(json.dumps(selected,ensure_ascii=False).encode('utf-8')) > 65536:
                    raise self.Rejected("Requested table slice exceeds 64 KiB; request fewer rows/columns")
                result.update(rows=selected, row_count=len(matches), returned_rows=len(selected), truncated=offset+limit<len(matches))
                verified = "expect_count" in request or "expect_rows" in request
                passed = request.get("expect_count",len(matches)) == len(matches)
                if "expect_rows" in request:
                    canon=lambda r:json.dumps(r,sort_keys=True,ensure_ascii=False)
                    passed = passed and Counter(map(canon,selected)) == Counter(map(canon,request["expect_rows"]))
                return dict(result,success=passed,postcondition_verified=verified and passed,selection_left=True)
            if len(matches) != 1:
                return dict(result,success=False,postcondition_verified=False,reason="row_not_found" if not matches else "ambiguous_row",match_count=len(matches),data_changed=False)
            self.seek(table, {n:columns[n] for n in match}, match, signature)
            if action == "table_select":
                return dict(result,success=True,postcondition_verified=True,row={n:matches[0][n] for n in names})
            matching_columns = {name: columns[name] for name in match}
            self.other_rows = [row for row in all_rows if self.project(row, matching_columns) != match]
        else:
            if self.flag(self.w.guids.CURRENT_MODE_IS_EDIT, table) is not False:
                raise self.Rejected("Finish existing row editing before adding a row")
            try:
                before = self.bulk(table, signature)
            except RowsUnproven:
                return dict(result,success=False,postcondition_verified=False,reason="table_rows_unproven",complete=False,data_changed=False)
            self.w.mutate(self.w.guids.ACTIVATE, table["key"], handle=table["handle"])
            self.w.mutate(self.w.guids.ADD_ROW, table["key"], handle=table["handle"])
            self.guard(signature)
            if self.flag(self.w.guids.CURRENT_MODE_IS_EDIT, table) is True:
                self.w.mutate(self.w.guids.END_EDIT_ROW, table["key"], b"\xe1", table["handle"])
            # Native ok only acknowledges AddRow: a handler can cancel it. Establish
            # one new descriptor and its identity before sending any cell text.
            try:
                after = self.bulk(table, signature)
            except RowsUnproven:
                raise self.Rejected("Cannot verify added row; no cell input sent")
            canon = lambda row: json.dumps(row,sort_keys=True,ensure_ascii=False)
            old, now = Counter(map(canon,before)), Counter(map(canon,after))
            delta = now-old
            current = self.current(table)
            if len(after)!=len(before)+1 or old-now or sum(delta.values())!=1 or current is None or delta.get(canon(current))!=1 or now[canon(current)]!=1:
                raise self.Rejected("AddRow did not establish one distinct new current row; no cell input sent")
            self.other_rows = [row for row in after if row != current]
        anchor = current if action == "table_add" else self.current(table)
        if action == "table_set" and (anchor is None or self.project(anchor, {n:columns[n] for n in match}) != match):
            raise self.Rejected("Target row changed before editing")
        self.edit(table, columns, cells, signature, anchor)
        # Read back all cells together after the final edit (handlers can alter earlier cells).
        actual = {n:self.read_cell(table,columns[n]) for n in cells}
        return dict(result,success=actual==cells,postcondition_verified=actual==cells,cells=actual,data_changed=True)
