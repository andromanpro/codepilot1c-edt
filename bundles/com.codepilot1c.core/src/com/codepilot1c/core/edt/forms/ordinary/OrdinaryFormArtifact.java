// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.forms.ordinary;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import com.codepilot1c.core.edt.forms.ordinary.BraceTree.ListNode;
import com.codepilot1c.core.edt.forms.ordinary.BraceTree.Node;
import com.codepilot1c.core.edt.forms.ordinary.BraceTree.Token;

/** Reads an ordinary-form container and edits only the addressed entry. */
public final class OrdinaryFormArtifact {
    public static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final byte[] BOM = {(byte) 0xef, (byte) 0xbb, (byte) 0xbf};
    private static final Set<String> EDITABLE_LAYOUTS = Set.of("25", "26", "27");

    private final V8Container container;
    private final ListNode layout;

    public OrdinaryFormArtifact(byte[] bytes) {
        if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("Ordinary form exceeds 16 MiB");
        container = V8Container.read(bytes);
        layout = BraceTree.parse(text(requireUnique("form", true)));
    }

    public String version() {
        return scalar(layout.get(0));
    }

    public Map<String, String> titles() {
        var titles = new LinkedHashMap<String, String>();
        for (var entry : localizedTitles().entrySet()) {
            titles.put(entry.getKey(), ((Token) entry.getValue().get(1)).value());
        }
        return titles;
    }

    public String module() {
        var entry = requireUnique("module", false);
        return entry == null ? null : text(entry);
    }

    public void replaceModuleText(String expected, String replacement) {
        String current = module();
        int at = current == null || expected.isEmpty() ? -1 : current.indexOf(expected);
        if (at < 0 || current.indexOf(expected, at + 1) >= 0) {
            throw new IllegalArgumentException("Module text must match exactly once");
        }
        setText(requireUnique("module", true),
                current.substring(0, at) + replacement + current.substring(at + expected.length()));
    }

    public void setTitle(String language, String value) {
        if (!EDITABLE_LAYOUTS.contains(version())) {
            throw new IllegalArgumentException("Ordinary form layout version is read-only: " + version());
        }
        var pair = localizedTitles().get(language);
        if (pair == null) throw new IllegalArgumentException("The form has no title in the requested language");
        if (((Token) pair.get(1)).value().equals(value)) return;
        pair.items().set(1, Token.string(value));
        setText(requireUnique("form", true), BraceTree.serialize(layout));
    }

    public byte[] bytes() {
        byte[] result = container.write();
        if (result.length > MAX_BYTES) throw new IllegalArgumentException("Ordinary form exceeds 16 MiB");
        return result;
    }

    private Map<String, ListNode> localizedTitles() {
        if (layout.size() < 2 || !(layout.get(1) instanceof ListNode body) || body.size() < 2
                || !(body.get(1) instanceof ListNode head) || head.size() == 0
                || !(head.get(0) instanceof ListNode localized) || localized.size() < 2
                || !"1".equals(scalar(localized.get(0)))
                || !Integer.toString(localized.size() - 2).equals(scalar(localized.get(1)))) {
            throw new IllegalArgumentException("Unsupported ordinary-form title record");
        }
        var pairs = new LinkedHashMap<String, ListNode>();
        for (int i = 2; i < localized.size(); i++) {
            if (!(localized.get(i) instanceof ListNode pair) || pair.size() != 2
                    || !(pair.get(0) instanceof Token language) || !language.isString()
                    || !(pair.get(1) instanceof Token value) || !value.isString()
                    || pairs.putIfAbsent(language.value(), pair) != null) {
                throw new IllegalArgumentException("Invalid ordinary-form title translations");
            }
        }
        return pairs;
    }

    private V8Container.Entry requireUnique(String name, boolean required) {
        var matches = container.getEntries().stream().filter(entry -> entry.getName().equals(name)).toList();
        if (matches.size() > 1 || (required && matches.isEmpty())) {
            throw new IllegalArgumentException("Missing or ambiguous ordinary-form entry: " + name);
        }
        return matches.isEmpty() ? null : matches.get(0);
    }

    private static String scalar(Node node) {
        return node instanceof Token token ? token.text() : "";
    }

    private static String text(V8Container.Entry entry) {
        byte[] bytes = entry.getData();
        int offset = startsWithBom(bytes) ? BOM.length : 0;
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset)).toString();
        } catch (CharacterCodingException invalid) {
            throw new IllegalArgumentException("Invalid UTF-8 in ordinary-form entry " + entry.getName(), invalid);
        }
    }

    private static void setText(V8Container.Entry entry, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (startsWithBom(entry.getData())) {
            byte[] withBom = Arrays.copyOf(BOM, BOM.length + bytes.length);
            System.arraycopy(bytes, 0, withBom, BOM.length, bytes.length);
            bytes = withBom;
        }
        entry.setData(bytes);
    }

    private static boolean startsWithBom(byte[] bytes) {
        return bytes.length >= BOM.length && Arrays.equals(bytes, 0, BOM.length, BOM, 0, BOM.length);
    }
}
