# Decompile Java Pretty

Decompile Java class files using **[Vineflower](https://github.com/Vineflower/vineflower)** (default) or [Procyon](https://github.com/mstrobel/procyon), with source line number alignment.

## Features

### 2026.12 (0.1.6)
- **Ctrl+click entries in the JAR listing** — every file line of the JAR listing document is a link that opens the entry (classes are decompiled) like the JAR / WAR browser does

### 2026.12 (0.1.5)
- **Breakpoints in classes opened from the JAR / WAR browser** — if the archive is on a project's classpath, the class now opens as a `jdt://` document, so the Java debugger can verify breakpoints set in the decompiled code (classes in archives outside the classpath still open as before)

### 2026.12 (0.1.4)
- **Vineflower is now the default decompiler engine** (`java.decompiler.engine` defaults to `vineflower`; switch back to `procyon` anytime)
- **Dedicated `VineflowerLineFormatter`** — recursive AST-guided member reordering (`static {}`, inner classes/enums/records, methods) + bidirectional line number alignment with LNDS outlier filtering and next-member ceiling protection
- **Improved Procyon `JavaParserFormater`** — supports Java 17+/21 syntax (`record`, `sealed`/`permits`, nested types), uses native `LineNumberPosition`, and fixes line alignment drift when output lines exceed original line numbers
- **Smarter JAR / WAR / ZIP opening** — single-clicking an archive in the Explorer now shows a lightweight preview instead of immediately loading it; double-click, drag in, or right-click **Open as Decompiled JAR/WAR** to open

### 2026.05 (0.1.3)
- **Dual decompiler engine: [Vineflower](https://github.com/Vineflower/vineflower) (default) + Procyon** — switch with a single setting, takes effect immediately
- **Vineflower** — better Java 17+ support, records, sealed classes, pattern matching; line numbers aligned via native bytecode-to-source mapping
- Added JAR / WAR / ZIP archive browser (TreeView in Explorer sidebar)
- Added nested JAR browsing (e.g. `WEB-INF/lib/*.jar` inside a WAR)
- Added support for viewing non-class files inside archives
- Added Spring Boot fat JAR support (`BOOT-INF/classes/` + loader classes at root)
- Added Windows + WSL path normalization
- Cache now uses content hash (SHA-256) instead of file identifier

### Switch decompiler engine

Open **Settings** and search for `java.decompiler.engine`:

| Value | Engine | Best for |
|---|---|---|
| `vineflower` *(default)* | Vineflower 1.11.1 | Java 17+ features, records, sealed classes |
| `procyon` | Procyon 0.6.0 | General use, legacy fallback |

### Decompile `.class` files
Open any `.class` file in a Java project — the decompiled source is shown automatically with line numbers aligned to the original bytecode.

To see it in action, right-click on a Java symbol for which you don't have the source code and choose **Go to Definition** (or Ctrl/Cmd+click). The decompiled code is displayed.

### Browse and decompile JAR / WAR / ZIP archives
Double-click a `.jar`, `.war`, or `.zip` file in the Explorer, drag it into VS Code, or right-click it and choose **Open as Decompiled JAR/WAR** (single-clicking only shows a lightweight preview without loading the archive).

- The file listing is shown in the editor
- The **JAR / WAR Contents** panel in the Explorer sidebar shows the full directory tree
- Click any `.class` entry to decompile it
- Click other files (`.xml`, `.properties`, `MANIFEST.MF`, etc.) to view their raw content

### Nested JAR support
JARs inside a WAR's `WEB-INF/lib/` directory are shown as expandable folders — contents are loaded lazily on expand.

### Spring Boot fat JAR support
Spring Boot executable JARs are fully supported — application classes under `BOOT-INF/classes/` and Spring Boot loader classes at the archive root are both handled correctly.

### Windows + WSL support
Windows file paths are automatically converted to WSL-compatible paths (`C:\...` → `/mnt/c/...`).

## Requirements

- [Language Support for Java&trade; by Red Hat](https://marketplace.visualstudio.com/items?itemName=redhat.java), version 0.12.0 or greater.

## Extension Settings

| Setting | Type | Default | Description |
|---|---|---|---|
| `java.decompiler.engine` | `string` | `vineflower` | Decompiler engine: `vineflower` or `procyon` |
| `java.decompiler.procyon.mergeVariables` | `boolean` | `false` | Attempt to merge variables |
| `java.decompiler.procyon.collapseImports` | `boolean` | `false` | Collapse wildcard imports |
| `java.decompiler.procyon.forceExplicitTypeArguments` | `boolean` | `false` | Always print generic type arguments |
| `java.decompiler.procyon.retainRedundantCasts` | `boolean` | `false` | Do not remove redundant casts |
| `java.decompiler.procyon.showSyntheticMembers` | `boolean` | `false` | Show compiler-generated members |
| `java.decompiler.procyon.excludeNestedTypes` | `boolean` | `false` | Exclude nested types when decompiling |
| `java.decompiler.procyon.isUnicodeOutputEnabled` | `boolean` | `false` | Output Unicode characters directly |
| `java.decompiler.procyon.flattenSwitchBlocks` | `boolean` | `false` | Drop braces around switch sections |
| `java.decompiler.procyon.simplifyMemberReferences` | `boolean` | `false` | Simplify type-qualified member references |
| `java.decompiler.procyon.disableForEachTransforms` | `boolean` | `false` | Disable for-each loop transforms |

## Changelog

![sample](https://raw.githubusercontent.com/bjmsu/vscode-java-decompiler/master/vsix_build/sample.jpg "sample")

### 0.1.4 (2026.12.09)
- Changed default decompiler engine to **Vineflower** (`java.decompiler.engine` default: `vineflower`)
- Added dedicated `VineflowerLineFormatter` with recursive AST member reordering, bidirectional line alignment, LNDS outlier spike filtering, and next-member ceiling protection
- Reworked Procyon `JavaParserFormater` to preserve original lines, handle `record` / `enum` / `sealed` / nested types, consume `LineNumberPosition`, and support negative-gap line compaction
- Changed `.jar` / `.war` / `.zip` Explorer behavior so single-click only shows a preview placeholder, while double-click, drag-and-drop, or right-click **Open as Decompiled JAR/WAR** opens the archive

### 0.1.3 (2026.05)
- **Dual engine: [Vineflower](https://github.com/Vineflower/vineflower) (default) + Procyon**
- `java.decompiler.engine` setting to switch engines at runtime (no restart required)
- Vineflower: line numbers aligned using `bytecode-source-mapping` + `__dump_original_lines__`
- Spring Boot fat JAR support (`BOOT-INF/classes/` and loader classes)
- Inner class decompilation fixed for both engines

### 0.1.2 (2026.05)
- Added JAR / WAR / ZIP archive browser
- Added nested JAR browsing
- Added Windows + WSL path support
- Cache uses SHA-256 content hash

### 0.1.1 (2024.08)
- Using JavaParser to format as priority; falls back to default formatter on failure

### 0.1.0 (2024.08)
- Removed fernflower/cfr decompilers
- Using Procyon `LineNumberFormatter` for debug line alignment

### 0.0.1 (2021.07)
- Initial release with Procyon decompiler
