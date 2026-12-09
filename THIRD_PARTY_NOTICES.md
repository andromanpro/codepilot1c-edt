# Sources and third-party notices

EDT Dark Factory by androman.pro is based on [Nspection/edt-agent-bridge](https://github.com/Nspection/edt-agent-bridge), starting from commit `87e8d5c154617ffc9f8f6869b1d321f1e6f91529` and incorporating the native-tools branch at `0e9b252aa539bb0742e8ad071639d050880a3052`. EDT Agent Bridge is derived from [ondysss/codepilot1c-edt](https://github.com/ondysss/codepilot1c-edt) at `846b37eafa6fa0b41ca5b9c3729148114c10e384`. Original Git history, copyright notices, and the GNU Affero General Public License version 3 in [LICENSE](LICENSE) are retained. This project is independently maintained; it is not an official upstream release.

## Ordinary-form container codecs

`V8Container.java` and `BraceTree.java` under `com.codepilot1c.core.edt.forms.ordinary` are adapted from the AI-EDT ordinary forms bundle by Desko77 under AGPL-3.0-or-later. The fork retains the original copyright and bounds container chains and layout nesting. The Eclipse resource tool and entry-level edits are additions to this fork. [Source revision](https://github.com/Desko77/ai-edt/tree/605e1f37801f24092b6f35b56a9c89933c4e08f8/mcp/bundles/ru.aiedt.mcp.oform/src/ru/aiedt/mcp/oform)

## Adapted source: DitriXNew/EDT-MCP

- Project: https://github.com/DitriXNew/EDT-MCP
- Source revision: https://github.com/DitriXNew/EDT-MCP/tree/d2cf6c8b5ab1c43868351b066ae6c67fd027e680
- Author notice: Copyright (C) 2025 DitriX (https://github.com/DitriXNew).
- License: AGPL-3.0-or-later. Original notices are retained in adapted files; the license text is included in LICENSE.
- Adapted files in `bundles/com.codepilot1c.core/src/com/codepilot1c/core/edt/metadata/`: `PredefinedWriter.java`, `SpreadsheetTemplateWriter.java`, `MdNameNormalizer.java`.
- Adapted test: `bundles/com.codepilot1c.core.tests/src/com/codepilot1c/core/edt/metadata/SpreadsheetTemplateWriterTest.java`.
- Modifications include the CodePilot package namespace, a local error adapter, integration with native CodePilot type creation and BM transactions, input validation, and one-based MCP spreadsheet coordinates.
- The EDT-MCP implementation was also consulted for native extension preparation and debug launch attributes. The complete EDT-MCP server and transport are not bundled here.

The surrounding `NativeContentModels` and `VendorToolResult` adapters are additions to this fork. Existing dependency notices elsewhere in the upstream repository remain applicable.

## External integrations (not redistributed)

- [Vanessa Automation](https://github.com/Pr-Mex/vanessa-automation) is an optional external scenario runner. This fork invokes a user-installed EPF and does not distribute Vanessa binaries, VanessaExt, or its feature libraries. Follow Vanessa's own license and installation instructions.
- 1C:Enterprise, 1C:EDT, and their SDK/runtime libraries are provided by their respective vendors under their own terms. The local override build uses an existing licensed EDT installation; no proprietary platform binaries or business configurations are included.

## Components included in the update site

- **Mermaid 10.9.1** renders diagrams in the chat. The vendored `web/mermaid.min.js` matches the [npm distribution](https://www.npmjs.com/package/mermaid/v/10.9.1). Copyright © 2014–2022 Knut Sveidqvist. Its [MIT license and copyright notice](bundles/com.codepilot1c.ui/web/LICENSE-mermaid.txt) are included beside the script in the UI bundle.
- Eight pinned Eclipse Terminal and CDT bundles are declared in [the Windows target manifest](agent-bridge/terminal-target-windows-x86_64.json). Their original `about.html` license notices travel with the bundles in the p2 archive.

## Changes in this fork

The fork adds native EDT editor navigation and snapshots, conditional and exception breakpoint control, richer debugger inspection, managed Vanessa runs with reusable profiles and visual checkpoints, native metadata creation/refactoring/content helpers, and targeted lifecycle/security fixes. Implementation and verification limits are described in [the automation guide](docs/release-notes/EDT-AI-AUTOMATION.md).

The original development checks used a local core-bundle override on EDT 2026.1. EDT Agent Bridge now has a standalone source build and an Eclipse-published p2 update site; the supported build and its validation boundaries are documented in agent-bridge/README.md. Historical upstream Maven/CLI files are not part of this product build.

## Native API interface headers

`native/agent-host/include/{ComponentBase.h,types.h,com.h,IMemoryManager.h}` are unchanged interface headers obtained from [lintest/AddinTemplate](https://github.com/lintest/AddinTemplate/tree/ca2e27976f8c00f892d7cd8c8660d72a76d0211a/include), revision `ca2e27976f8c00f892d7cd8c8660d72a76d0211a`. The template repository is MIT licensed, Copyright (c) 2020 Kandrashin Denis; the complete notice is preserved in `native/agent-host/include/LICENSE` and native release ZIPs. Header warnings are retained. No implementation code from Infactum/addin-template is bundled. The native transport implementation is an addition to EDT Agent Bridge under its AGPL-3.0 license. Proprietary 1C/EDT runtime binaries are not redistributed.

## Direct TestClient protocol adapter

`bundles/com.codepilot1c.core/resources/test-client/vendor/{tc1c.py,guids.py,_collection.py}` are vendored from ROCTUP/1c-testpilot, commit `46eaa7454292e3e8a8159f631190221b5ffdce72` (1.9.2), under AGPL-3.0-only. The original license and source SHA256 inventory are included beside them. Source: https://github.com/ROCTUP/1c-testpilot/tree/46eaa7454292e3e8a8159f631190221b5ffdce72. The narrow stdio worker and EDT adapter are Bridge code; no Testpilot MCP server, GUI keyboard automation, service processing, or credentials are bundled. Python dependencies are externally supplied in an isolated runtime.

## BSP skill references

The bundled `skills/bsp` catalog includes 24 reference sections from brake71/1c-ssl-skills at commit `aa43038b18844e19085df3e63ee08a8e7b94a361` and six selected workflow documents from Desko77/claude-code-skills-1c at commit `af48dc0c29f1dbe68019a96fce30c2735b036aca`. These materials retain their MIT license texts in `skills/bsp/licenses`. Each resource has its original repository, source path, commit and SHA-256 in `skills/bsp/PROVENANCE.json`. [brake71 source](https://github.com/brake71/1c-ssl-skills/tree/aa43038b18844e19085df3e63ee08a8e7b94a361), [Desko77 source](https://github.com/Desko77/claude-code-skills-1c/tree/af48dc0c29f1dbe68019a96fce30c2735b036aca)

The EDT router adapts the project's canonical BSP workflow to semantic EDT tools, bounded reference reads and architect questions. Its local additions follow this project's AGPL-3.0-only license. The reference BSP version is 3.1.11. Consumers verify API availability against their actual parent configuration.

## TestPilot public Python API

The optional owned UI driver includes a SHA-pinned public Python API snapshot from [ROCTUP/1c-testpilot](https://github.com/ROCTUP/1c-testpilot), version 1.9.2 based on commit 46eaa7454292e3e8a8159f631190221b5ffdce72 with locally verified fixes. The original AGPL-3.0-only license and the exact file inventory are included in resources/test-client/testpilot/LICENSE and SOURCE.json. Public API source files are copied byte-for-byte from the verified installed snapshot. The EDT adapter exposes its own semantic action allowlist and retains process ownership in the existing host.
