import * as vscode from 'vscode';
import * as path from 'path';

export const JAR_LISTING_SCHEME = 'jar-listing';

export class JarContentProvider implements vscode.TextDocumentContentProvider {
    async provideTextDocumentContent(uri: vscode.Uri): Promise<string> {
        const jarPath = uri.path;

        let entries: string[] | undefined;
        try {
            entries = await vscode.commands.executeCommand<string[]>(
                'java.execute.workspaceCommand',
                'decompile.browseJar',
                jarPath
            );
        } catch (e) {
            return `Error loading ${path.basename(jarPath)}: ${e}`;
        }

        if (!entries?.length) {
            return [
                `JAR: ${jarPath}`,
                '',
                'No class entries found.',
                'Make sure the Java Language Server is running.'
            ].join('\n');
        }

        return [
            `JAR: ${jarPath}`,
            '─'.repeat(64),
            '',
            ...entries,
            '',
            `Total: ${entries.length} classes`
        ].join('\n');
    }
}

export const OPEN_LISTING_ENTRY_COMMAND = 'decompile-java.openListingEntry';

/** Makes every entry line of a JAR listing Ctrl+clickable. */
export class JarListingLinkProvider implements vscode.DocumentLinkProvider {
    provideDocumentLinks(document: vscode.TextDocument): vscode.DocumentLink[] {
        const jarPath = document.uri.path;
        const links: vscode.DocumentLink[] = [];
        for (let i = 0; i < document.lineCount; i++) {
            const line = document.lineAt(i);
            const entry = line.text.trim();
            if (!entry || entry.startsWith('JAR: ') || entry.startsWith('Total: ') || entry.startsWith('─')
                || entry.endsWith('/') || /\.(jar|war|zip)$/.test(entry)) {
                continue;
            }
            const args = encodeURIComponent(JSON.stringify([jarPath, entry]));
            const link = new vscode.DocumentLink(line.range, vscode.Uri.parse(`command:${OPEN_LISTING_ENTRY_COMMAND}?${args}`));
            link.tooltip = 'Open';
            links.push(link);
        }
        return links;
    }
}
