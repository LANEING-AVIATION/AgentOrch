# Office control

Deploy `runtime/windows/word_com.ps1` in `C:\ProgramData\AgentOrch` on the Windows host. Use the registered SSH account that owns the open Word session. The controller runs a temporary interactive task under that account with Windows PowerShell 5.1 in STA mode. The adapter attaches to the running Word instance through COM. It checks the document name or exact path, rejects ambiguous targets and verifies the edited range. The controller removes the task and its result file after execution.

Run from the project root with `./java/run-dashboard.sh word NODE` followed by one operation.

| Operation | Effect |
| --- | --- |
| `list` | List open documents |
| `find DOCUMENT` | Identify a single open document |
| `append DOCUMENT TEXT` | Append a paragraph and select it. An identical final paragraph is reused. |
| `replace DOCUMENT SEARCH TEXT` | Replace a unique exact match and select the result |

Edits stay in the open window by default. Add `--save` to save the entire document. After a timeout, check the document before retrying. For a trusted existing VBA macro, Word exposes Application.Run. The current adapter uses COM directly without installing macros.

## Native Word automation

The Java controller stages the PowerShell adapter, request, and any image files over authenticated SSH. It runs the adapter in the logged-in Windows user's session and cleans up the temporary task and files after execution.

```sh
./agentorch word NODE inspect DOCUMENT
./agentorch word NODE com DOCUMENT request.json
./agentorch word NODE section DOCUMENT section.json --save
./agentorch word NODE sections DOCUMENT batch.json
./agentorch word NODE pdf DOCUMENT review.pdf
```

A batch uses `{"start": 1, "sections": [...]}`, with the actual starting position from `inspect`. Each item contains a title, blocks and expected counts. PDF export writes a local file and does not save the Word document.

Use inspect to obtain the version, current position, headings, and object counts. For COM discovery use a request such as

    {"root":"document","path":[{"name":"OMaths"}],"op":"members"}

The root is document or application. Each step can read a property or call a method with an argument array. For example, to inspect the first paragraph use

    {"path":[{"name":"Paragraphs"},{"name":"Item","call":true,"args":[1]}],"op":"members"}

Use op get to return a scalar or inspect the returned COM object. Use op set with member and value to assign a property. These calls are for trusted operator input. Check the installed object model and method signatures before writing. A COM invocation can change the live document even if the caller does not save it.

For section writes, use the inspected length as start, a title, an ordered blocks array and expected count increments for math, images, tables, endnotes and fields. Blocks can be paragraphs with a built-in style ID, text and optional Flat OPC paragraph containing OMML, embedded images, captions with SEQ fields, and tables. Use the notes array on a paragraph to anchor full references at matching text. Image files live beside the request file. For a batch, use the Java `sections` command with a single initial start. Each section checks the resulting object counts before the next begins. Inspect before resuming after a failure. Word 2010 uses range deletion for a failed append. Word 2013 and later support custom undo records. Use --save only when requested.

The Java Word command uses the shared word_hidden.vbs launcher. Task Scheduler launches Windows Script Host in the desktop session, and the launcher starts the STA worker with window style 0 and waits for completion. Each request uses a private temporary working directory or a unique per-task filename. Use a single section batch for related edits to limit process startup overhead.

To set a first-line indent in character units for normal prose, use the com operation with the following payload. The adapter skips tables, images, captions, headings, blank paragraphs, keywords and display equations.

    {"op":"paragraphIndent","value":2}

On Windows PowerShell 5.1 the adapter is sent with a UTF-8 BOM. Word 2010 uses a duplicated Range with SetRange and verifies the result of each section. The standalone COM entry point also supports inspecting properties and invoking methods without adding a new adapter command.
