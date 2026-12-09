// SPDX-License-Identifier: AGPL-3.0-only
// Read the rendered 1C web client DOM in one browser call.
({ maxRows, spreadsheetName }) => {
    const columnLimit = 32;
    const tableLimit = 8;
    const textLimit = 1200;
    function captureText(value, trim = true) {
        const source = String(value ?? "");
        const text = trim ? source.trim() : source;
        return { text: text.slice(0, textLimit), text_truncated: text.length > textLimit };
    }
    const visible = (element) => element.getClientRects().length > 0
        && getComputedStyle(element).visibility === "visible";
    const visibleNodes = (root, selector) => Array.from(root.querySelectorAll(selector)).filter(visible);

    function spreadsheetClipping(name) {
        const fields = visibleNodes(document, ".mainGroup[id$='_mainGroup']")
            .map((form) => document.getElementById(form.id.replace(/_mainGroup$/, "_") + name))
            .filter((field) => field && visible(field));
        if (fields.length !== 1) return { name, state: fields.length ? "ambiguous" : "missing" };

        const frames = visibleNodes(fields[0], "iframe");
        const clipped = [];
        const checked = new Set();
        let incomplete = !frames.length;
        let visited = 0;
        scan: for (const frame of frames) {
            const doc = frame.contentDocument;
            if (!doc?.body || !doc.defaultView) {
                incomplete = true;
                continue;
            }
            for (const cell of doc.body.querySelectorAll("div[y] > div[x]")) {
                if (++visited > 4000 || clipped.length >= 30) {
                    incomplete = true;
                    break scan;
                }
                const row = cell.parentElement.getAttribute("y");
                const column = cell.getAttribute("x");
                if (!/^\d{1,8}$/.test(row) || !/^\d{1,8}$/.test(column) || !cell.textContent.trim()) continue;
                const style = doc.defaultView.getComputedStyle(cell);
                if (style.visibility !== "visible" || !cell.clientWidth || !cell.clientHeight) continue;
                const key = `${row}:${column}`;
                checked.add(key);
                const clipX = style.overflowX === "hidden" || style.overflowX === "clip";
                const clipY = style.overflowY === "hidden" || style.overflowY === "clip";
                if (!clipX && !clipY) continue;

                const bounds = cell.getBoundingClientRect();
                const left = bounds.left + cell.clientLeft;
                const top = bounds.top + cell.clientTop;
                const walker = doc.createTreeWalker(cell, NodeFilter.SHOW_TEXT);
                let cutX = false;
                let cutY = false;
                for (let text = walker.nextNode(); text; text = walker.nextNode()) {
                    if (!text.data.trim() || doc.defaultView.getComputedStyle(text.parentElement).visibility !== "visible") continue;
                    const range = doc.createRange();
                    range.selectNodeContents(text);
                    for (const rect of range.getClientRects()) {
                        cutX ||= clipX && (rect.left < left - 1 || rect.right > left + cell.clientWidth + 1);
                        cutY ||= clipY && (rect.top < top - 1 || rect.bottom > top + cell.clientHeight + 1);
                    }
                }
                const address = `R${Number(row) + 1}C${Number(column) + 1}`;
                if ((cutX || cutY) && !clipped.some((finding) => finding.address === address)) {
                    clipped.push({ address, horizontal: cutX, vertical: cutY,
                        cell_width_px: cell.clientWidth, cell_height_px: cell.clientHeight });
                }
            }
        }
        return { name, state: checked.size ? "observed" : "no_visible_text", checked_cells: checked.size,
            clipped, incomplete };
    }

    function cells(line) {
        return visibleNodes(line, ":scope > .gridBox[colindex]").slice(0, columnLimit).map((cell) => ({
            column: Number(cell.getAttribute("colindex")),
            ...captureText(cell.querySelector(".gridBoxText")?.innerText ?? cell.innerText),
        }));
    }

    const grids = visibleNodes(document, ".gridContent");
    const tables = grids.slice(0, tableLimit).map((grid) => {
        const header = visibleNodes(grid, ":scope > .gridHead > .gridLine");
        const lines = visibleNodes(grid, ":scope > .gridBody > .gridLine");
        return {
            id: grid.id,
            name: grid.id.replace(/^grid_form\d+_/, ""),
            header: header.slice(0, 8).map(cells),
            rows: lines.slice(0, maxRows).map(cells),
            rendered_row_count: lines.length,
            row_scope: "rendered",
            row_limit_reached: lines.length > maxRows,
            column_limit_reached: [...header, ...lines.slice(0, maxRows)].some((line) =>
                visibleNodes(line, ":scope > .gridBox[colindex]").length > columnLimit),
        };
    });

    function fieldValue(input) {
        if (input.type === "checkbox") return { value: input.checked, value_truncated: false };
        const { text, text_truncated } = captureText(input.value, false);
        return { value: text, value_truncated: text_truncated };
    }

    const forms = visibleNodes(document, ".mainGroup[id^='form'][id$='_mainGroup']").slice(0, 12).map((form) => ({
        id: form.id,
        fields: visibleNodes(form, "input:not([type]),input[type='text'],input[type='number'],"
            + "input[type='checkbox'],textarea,select").slice(0, 40).map((input) => ({
            id: input.id,
            label: captureText(input.labels?.[0]?.innerText ?? input.getAttribute("aria-label")).text,
            ...fieldValue(input),
            readonly: Boolean(input.readOnly),
            enabled: !input.disabled,
        })),
    }));

    const commands = visibleNodes(document, "#curCmdCell .currentItem").slice(0, 40)
        .map((command) => captureText(command.innerText));
    return {
        title: captureText(document.title).text,
        forms,
        tables,
        commands: commands.filter((command) => !command.text_truncated).map((command) => command.text),
        command_text_limit_reached: commands.some((command) => command.text_truncated),
        messages: visibleNodes(document, ".staticText[id^='form'][id$='_Message']").slice(0, 12)
            .map((message) => ({ id: message.id, ...captureText(message.innerText) })),
        table_limit_reached: grids.length > tableLimit,
        ...(spreadsheetName ? { spreadsheet: spreadsheetClipping(spreadsheetName) } : {}),
    };
}
