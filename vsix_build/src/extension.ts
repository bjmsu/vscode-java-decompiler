import * as vscode from 'vscode';
import * as os from 'os';
import * as path from 'path';
import { SCHEME, JarTreeProvider, JarNode, entryCommand } from './JarTreeProvider';
import { JarFileSystemProvider } from './JarFileSystemProvider';
import { JAR_LISTING_SCHEME, JarContentProvider, JarListingLinkProvider, OPEN_LISTING_ENTRY_COMMAND } from './JarContentProvider';

function escapeHtml(text: string): string {
    return text
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;')
        .replace(/"/g, '&quot;')
        .replace(/'/g, '&#39;');
}

function findJarViewerTab(uri: vscode.Uri): vscode.Tab | undefined {
    const target = uri.toString();
    for (const group of vscode.window.tabGroups.all) {
        for (const tab of group.tabs) {
            if (
                tab.input instanceof vscode.TabInputCustom &&
                tab.input.viewType === 'decompile-java.jarViewer' &&
                tab.input.uri.toString() === target
            ) {
                return tab;
            }
        }
    }
    return undefined;
}

function buildPreviewHtml(fileName: string): string {
    const safeName = escapeHtml(fileName);
    return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8">
<style>
    body {
        margin: 0;
        height: 100vh;
        display: flex;
        align-items: center;
        justify-content: center;
        font-family: var(--vscode-font-family);
        color: var(--vscode-foreground);
        background: var(--vscode-editor-background);
    }
    .box {
        text-align: center;
        padding: 24px 32px;
        max-width: 420px;
    }
    .title {
        font-size: 14px;
        font-weight: 600;
        margin-bottom: 8px;
        word-break: break-all;
    }
    .hint {
        font-size: 12px;
        color: var(--vscode-descriptionForeground);
        margin-bottom: 16px;
        line-height: 1.5;
    }
    button {
        padding: 6px 14px;
        font-size: 13px;
        border: none;
        border-radius: 2px;
        cursor: pointer;
        color: var(--vscode-button-foreground);
        background: var(--vscode-button-background);
    }
    button:hover {
        background: var(--vscode-button-hoverBackground);
    }
</style>
</head>
<body>
    <div class="box">
        <div class="title">${safeName}</div>
        <div class="hint">Double-click this file in the Explorer, right-click and choose <b>Open as Decompiled JAR/WAR</b>, or click below to open the archive.</div>
        <button id="openBtn">Open Archive</button>
    </div>
    <script>
        const vscode = acquireVsCodeApi();
        document.getElementById('openBtn').addEventListener('click', () => {
            vscode.postMessage({ command: 'openArchive' });
        });
    </script>
</body>
</html>`;
}

function normalizePath(fsPath: string): string {
    // 只在 Linux/WSL 下才需要转换 Windows 路径
    if (os.platform() !== 'linux') return fsPath;

    // C:\Users\... 或 C:/Users/...
    let match = fsPath.match(/^([A-Za-z]):[\\\/](.*)/s);
    if (match) {
        return `/mnt/${match[1].toLowerCase()}/${match[2].replace(/\\/g, '/')}`;
    }
    // /C:/Users/... （VS Code WSL 下 fsPath 有时带前缀 /）
    match = fsPath.match(/^\/([A-Za-z]):\/?(.*)/s);
    if (match) {
        return `/mnt/${match[1].toLowerCase()}/${match[2]}`;
    }
    return fsPath;
}

export function activate(context: vscode.ExtensionContext): void {
    const treeProvider = new JarTreeProvider();
    const fsProvider = new JarFileSystemProvider(treeProvider);

    // Java LS 就绪后自动刷新树视图
    vscode.extensions.getExtension('redhat.java')?.activate().then((javaApi) => {
        const onModeChange = javaApi?.onDidServerModeChange;
        if (onModeChange) {
            context.subscriptions.push(
                onModeChange((mode: string) => {
                    if (mode === 'Standard') treeProvider.refresh();
                })
            );
        }
    });

    context.subscriptions.push(
        vscode.workspace.registerFileSystemProvider(SCHEME, fsProvider, {
            isCaseSensitive: true,
            isReadonly: true
        })
    );

    context.subscriptions.push(
        vscode.workspace.registerTextDocumentContentProvider(
            JAR_LISTING_SCHEME,
            new JarContentProvider()
        ),
        vscode.languages.registerDocumentLinkProvider(
            { scheme: JAR_LISTING_SCHEME },
            new JarListingLinkProvider()
        ),
        vscode.commands.registerCommand(OPEN_LISTING_ENTRY_COMMAND, async (jarPath: string, entry: string) => {
            const command = entryCommand(treeProvider.addJar(jarPath), entry);
            if (command) {
                await vscode.commands.executeCommand(command.command, ...(command.arguments ?? []));
            }
        })
    );


    const treeView = vscode.window.createTreeView('decompile-java.jarExplorer', {
        treeDataProvider: treeProvider,
        showCollapseAll: true
    });
    context.subscriptions.push(treeView);

    treeView.onDidExpandElement(e => treeProvider.setNodeCollapsed(e.element, false), undefined, context.subscriptions);
    treeView.onDidCollapseElement(e => treeProvider.setNodeCollapsed(e.element, true), undefined, context.subscriptions);

    const openJar = async (uri: vscode.Uri) => {
        const previewTab = findJarViewerTab(uri);
        if (previewTab?.isPreview) {
            await vscode.window.tabGroups.close(previewTab, true);
        }
        treeProvider.addJar(normalizePath(uri.fsPath));
        await vscode.commands.executeCommand('workbench.view.explorer');
        await vscode.commands.executeCommand('decompile-java.jarExplorer.focus');
    };

    context.subscriptions.push(
        vscode.commands.registerCommand('decompile-java.openJar', openJar)
    );

    context.subscriptions.push(
        vscode.commands.registerCommand('decompile-java.closeJar', (node: JarNode) => {
            treeProvider.removeJar(node.jarId);
        })
    );

    context.subscriptions.push(
        vscode.commands.registerCommand('decompile-java.closeAllJars', () => {
            treeProvider.removeAllJars();
        })
    );

    context.subscriptions.push(
        vscode.commands.registerCommand('decompile-java.collapseNode', async (node: JarNode) => {
            await treeProvider.collapseNode(node);
        })
    );

    context.subscriptions.push(
        vscode.commands.registerCommand('decompile-java.expandAllNode', async (node: JarNode) => {
            await treeProvider.expandAllUnder(node);
        })
    );

    // 归档在项目 classpath 上时改用 jdt:// 打开，java-debug 才能在反编译代码上下断点
    const resolveJdtUri = async (uri: vscode.Uri): Promise<vscode.Uri | undefined> => {
        const fullPath = uri.path.replace(/^\//, '');
        if (!fullPath.endsWith('.java') || fullPath.includes('!/')) return undefined;
        const jarPath = treeProvider.getJarPath(parseInt(uri.authority, 10));
        if (!jarPath) return undefined;
        try {
            const jdtUri = await vscode.commands.executeCommand<string>(
                'java.execute.workspaceCommand',
                'decompile.resolveJdtUri', jarPath, fullPath.replace(/\.java$/, '.class')
            );
            return jdtUri ? vscode.Uri.parse(jdtUri, true) : undefined;
        } catch (_) {
            return undefined;
        }
    };

    context.subscriptions.push(
        vscode.commands.registerCommand('decompile-java.openEntry', async (uri: vscode.Uri, innerSuffix?: string) => {
            const doc = await vscode.workspace.openTextDocument((await resolveJdtUri(uri)) ?? uri);
            let position: vscode.Position | undefined;

            if (innerSuffix) {
                if (/^\d+$/.test(innerSuffix)) {
                    const n = parseInt(innerSuffix, 10);
                    // 1. 优先从字节码 LineNumberTable 拿原始行号
                    const id = parseInt(uri.authority, 10);
                    const jarPath = treeProvider.getJarPath(id);
                    if (jarPath) {
                        const fullPath = uri.path.replace(/^\//, '');
                        const bangIdx = fullPath.indexOf('!/');
                        try {
                            let lineNum: number | undefined;
                            if (bangIdx !== -1) {
                                const nestedJar = fullPath.slice(0, bangIdx);
                                const classEntry = fullPath.slice(bangIdx + 2).replace(/\.java$/, '.class');
                                lineNum = await vscode.commands.executeCommand<number>(
                                    'java.execute.workspaceCommand',
                                    'decompile.getNestedInnerClassLine', jarPath, nestedJar, classEntry
                                );
                            } else {
                                const classEntry = fullPath.replace(/\.java$/, '.class');
                                lineNum = await vscode.commands.executeCommand<number>(
                                    'java.execute.workspaceCommand',
                                    'decompile.getInnerClassLine', jarPath, classEntry
                                );
                            }
                            if (lineNum && lineNum > 0) {
                                position = new vscode.Position(lineNum - 1, 0);
                            }
                        } catch (_) { /* ignore */ }
                    }
                    // 2. 回退：在文本中计数第 N 个匿名类体 "new Xxx(...) {"
                    if (!position) {
                        let count = 0;
                        for (let i = 0; i < doc.lineCount; i++) {
                            const text = doc.lineAt(i).text;
                            if (/\bnew\s+\w/.test(text) && /\)\s*\{/.test(text)) {
                                if (++count === n) { position = new vscode.Position(i, 0); break; }
                            }
                        }
                    }
                } else if (/^[A-Za-z_]\w*$/.test(innerSuffix)) {
                    // 命名内部类：搜索 class/interface/enum/record 声明
                    const re = new RegExp(`\\b(?:class|interface|enum|record)\\s+${innerSuffix}\\b`);
                    for (let i = 0; i < doc.lineCount; i++) {
                        if (re.test(doc.lineAt(i).text)) { position = new vscode.Position(i, 0); break; }
                    }
                }
            }

            await vscode.window.showTextDocument(doc, {
                preview: false,
                selection: position ? new vscode.Range(position, position) : undefined
            });
        })
    );

    context.subscriptions.push(
        vscode.window.registerCustomEditorProvider(
            'decompile-java.jarViewer',
            {
                openCustomDocument(uri) { return { uri, dispose() {} }; },
                async resolveCustomEditor(document, webviewPanel) {
                    let opened = false;
                    let disposed = false;
                    const disposables: vscode.Disposable[] = [];

                    const cleanup = () => {
                        while (disposables.length) {
                            disposables.pop()?.dispose();
                        }
                    };

                    const openArchiveNow = async () => {
                        if (opened || disposed) return;
                        opened = true;
                        cleanup();
                        const normalizedPath = normalizePath(document.uri.fsPath);
                        const listingUri = vscode.Uri.from({
                            scheme: JAR_LISTING_SCHEME,
                            path: normalizedPath
                        });
                        try {
                            const doc = await vscode.workspace.openTextDocument(listingUri);
                            await vscode.window.showTextDocument(doc, {
                                preview: false,
                                viewColumn: webviewPanel.viewColumn
                            });
                        } catch (e) {
                            vscode.window.showErrorMessage(`Failed to open JAR listing: ${e}`);
                        } finally {
                            webviewPanel.dispose();
                        }
                        await openJar(document.uri);
                    };

                    webviewPanel.onDidDispose(() => {
                        disposed = true;
                        cleanup();
                    });

                    // 非预览模式（双击直接打开、拖拽打开、右键 "Open With..."）立即打开归档
                    const initialTab = findJarViewerTab(document.uri);
                    if (initialTab && !initialTab.isPreview) {
                        webviewPanel.webview.html = '<html><body></body></html>';
                        await openArchiveNow();
                        return;
                    }

                    // 预览模式（Explorer 单击）：仅展示轻量提示页，不解析/打开归档；
                    // 当用户双击将其转为非预览标签、或点击页面按钮时再真正打开
                    webviewPanel.webview.options = { enableScripts: true };
                    webviewPanel.webview.html = buildPreviewHtml(path.basename(document.uri.fsPath));

                    disposables.push(
                        webviewPanel.webview.onDidReceiveMessage((msg) => {
                            if (msg?.command === 'openArchive') {
                                void openArchiveNow();
                            }
                        })
                    );

                    const targetUri = document.uri.toString();
                    disposables.push(
                        vscode.window.tabGroups.onDidChangeTabs((e) => {
                            for (const tab of [...e.opened, ...e.changed]) {
                                if (
                                    tab.input instanceof vscode.TabInputCustom &&
                                    tab.input.viewType === 'decompile-java.jarViewer' &&
                                    tab.input.uri.toString() === targetUri &&
                                    !tab.isPreview
                                ) {
                                    void openArchiveNow();
                                    return;
                                }
                            }
                        })
                    );

                    // 防止注册监听器前已完成从 preview -> pinned 的竞态或 tab 延迟就绪
                    const timer = setTimeout(() => {
                        if (opened || disposed) return;
                        const currentTab = findJarViewerTab(document.uri);
                        if (currentTab && !currentTab.isPreview) {
                            void openArchiveNow();
                        }
                    }, 50);
                    disposables.push({ dispose: () => clearTimeout(timer) });
                }
            },
            { supportsMultipleEditorsPerDocument: false }
        )
    );
}

export function deactivate(): void {}
