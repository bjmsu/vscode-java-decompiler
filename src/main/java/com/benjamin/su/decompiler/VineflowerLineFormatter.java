package com.benjamin.su.decompiler;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Range;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.InitializerDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dedicated line-reordering and line-alignment formatter for Vineflower decompiler output.
 *
 * <p>Performs two passes:
 * <ol>
 *   <li>AST-guided source-slice reordering: recursively sorts members (methods, constructors,
 *       initializers, inner types, initialized fields) of every type declaration by their
 *       earliest original bytecode line number while preserving Vineflower's exact source lines.</li>
 *   <li>Bidirectional line alignment with intra-member LNDS outlier filtering and next-member
 *       ceiling protection: inserts blank lines before member headers (or statements) when ahead
 *       of target line, ignores forward/backward line spikes inside method bodies so they cannot
 *       push subsequent methods off-line, and gently compacts blank lines, imports, and wrapped
 *       signatures when behind target line.</li>
 * </ol>
 */
public class VineflowerLineFormatter {

    // Matches Vineflower's trailing "// N" or "// N M ..." original line comment
    private static final Pattern LINE_NUM_PATTERN =
            Pattern.compile("^(.*)//\\s*(\\d+(?:\\s+\\d+)*)\\s*$");

    private static final Pattern IMPORT_PATTERN =
            Pattern.compile("^import\\s+([\\w.$]+)\\.([\\w$]+)\\s*;$");

    private final String source;
    private final int[] mapping;

    public VineflowerLineFormatter(String source) {
        this(source, null);
    }

    public VineflowerLineFormatter(String source, int[] mapping) {
        this.source = source;
        this.mapping = mapping;
    }

    public String reformatFile() {
        if (source == null || source.isEmpty()) {
            return source;
        }
        String normalized = source.replace("\r\n", "\n");
        String[] rawLines = normalized.split("\n", -1);

        List<LineEntry> entries = buildLineEntries(rawLines);
        boolean hasAnyMapping = false;
        for (LineEntry e : entries) {
            if (e.origLines.length > 0) {
                hasAnyMapping = true;
                break;
            }
        }
        if (!hasAnyMapping) {
            return normalized;
        }

        // Pass 1: AST-guided recursive member reordering (preserving exact source lines)
        List<LineEntry> reordered = reorderMembersByAst(normalized, entries);

        // Pass 2: Bidirectional line alignment with LNDS spike filtering & next-member ceiling
        List<String> aligned = alignLines(reordered);

        return String.join("\n", aligned);
    }

    // -------------------------------------------------------------------------
    // Pass 0: Build line entries with original line numbers
    // -------------------------------------------------------------------------

    private List<LineEntry> buildLineEntries(String[] rawLines) {
        Map<Integer, TreeSet<Integer>> mapByDecompiledLine = new HashMap<>();
        if (mapping != null && mapping.length >= 2) {
            for (int i = 0; i + 1 < mapping.length; i += 2) {
                int origLine = mapping[i];
                int decompLine = mapping[i + 1];
                if (origLine > 0 && decompLine >= 1 && decompLine <= rawLines.length) {
                    mapByDecompiledLine.computeIfAbsent(decompLine, k -> new TreeSet<>()).add(origLine);
                }
            }
        }

        List<LineEntry> entries = new ArrayList<>(rawLines.length);
        for (int i = 0; i < rawLines.length; i++) {
            int lineNo = i + 1;
            int[] origLines;
            TreeSet<Integer> fromMap = mapByDecompiledLine.get(lineNo);
            if (fromMap != null && !fromMap.isEmpty()) {
                origLines = fromMap.stream().mapToInt(Integer::intValue).toArray();
            } else {
                origLines = parseLineComment(rawLines[i]);
            }
            entries.add(new LineEntry(rawLines[i], origLines, false));
        }
        return entries;
    }

    private static int[] parseLineComment(String line) {
        Matcher m = LINE_NUM_PATTERN.matcher(line);
        if (!m.matches()) {
            return EMPTY_INTS;
        }
        if (isInsideStringLiteral(m.group(1))) {
            return EMPTY_INTS;
        }
        String[] parts = m.group(2).trim().split("\\s+");
        TreeSet<Integer> nums = new TreeSet<>();
        for (String p : parts) {
            try {
                int v = Integer.parseInt(p);
                if (v > 0) {
                    nums.add(v);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return nums.isEmpty() ? EMPTY_INTS : nums.stream().mapToInt(Integer::intValue).toArray();
    }

    private static boolean isInsideStringLiteral(String prefix) {
        boolean inString = false;
        boolean inChar = false;
        for (int i = 0; i < prefix.length(); i++) {
            char c = prefix.charAt(i);
            if (c == '\\') {
                i++;
                continue;
            }
            if (c == '"' && !inChar) {
                inString = !inString;
            } else if (c == '\'' && !inString) {
                inChar = !inChar;
            }
        }
        return inString || inChar;
    }

    // -------------------------------------------------------------------------
    // Pass 1: AST-guided recursive member reordering
    // -------------------------------------------------------------------------

    private List<LineEntry> reorderMembersByAst(String normalized, List<LineEntry> entries) {
        try {
            ParserConfiguration cfg = new ParserConfiguration();
            cfg.setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE);
            ParseResult<CompilationUnit> parseResult = new JavaParser(cfg).parse(normalized);
            if (!parseResult.isSuccessful() || parseResult.getResult().isEmpty()) {
                return entries;
            }
            CompilationUnit cu = parseResult.getResult().get();
            NodeList<TypeDeclaration<?>> types = cu.getTypes();
            if (types.isEmpty()) {
                return entries;
            }

            List<MemberSlice> topSlices = new ArrayList<>();
            for (TypeDeclaration<?> type : types) {
                Optional<Range> rangeOpt = type.getRange();
                if (rangeOpt.isEmpty()) {
                    return entries;
                }
                int start = getEffectiveStartLine(type, rangeOpt.get().begin.line);
                int end = rangeOpt.get().end.line;
                if (start < 1 || end > entries.size() || start > end) {
                    return entries;
                }
                topSlices.add(new MemberSlice(start, end, type, null, false));
            }
            for (int i = 1; i < topSlices.size(); i++) {
                if (topSlices.get(i - 1).endLine >= topSlices.get(i).startLine) {
                    return entries;
                }
            }

            List<LineEntry> result = new ArrayList<>(entries.size());
            int cursor = 1;
            for (MemberSlice slice : topSlices) {
                while (cursor < slice.startLine) {
                    result.add(entries.get(cursor - 1));
                    cursor++;
                }
                List<LineEntry> transformed = reorderTypeDeclaration(
                        (TypeDeclaration<?>) slice.node, slice.startLine, slice.endLine, entries);
                result.addAll(transformed);
                cursor = slice.endLine + 1;
            }
            while (cursor <= entries.size()) {
                result.add(entries.get(cursor - 1));
                cursor++;
            }
            return result;
        } catch (Exception e) {
            return entries;
        }
    }

    private List<LineEntry> reorderTypeDeclaration(
            TypeDeclaration<?> typeDecl, int typeStartLine, int typeEndLine, List<LineEntry> allEntries) {
        NodeList<BodyDeclaration<?>> members = typeDecl.getMembers();
        if (members.isEmpty()) {
            return copyRange(allEntries, typeStartLine, typeEndLine);
        }

        List<MemberSlice> slices = new ArrayList<>(members.size());
        for (BodyDeclaration<?> member : members) {
            Optional<Range> rangeOpt = member.getRange();
            if (rangeOpt.isEmpty()) {
                return copyRange(allEntries, typeStartLine, typeEndLine);
            }
            int start = getEffectiveStartLine(member, rangeOpt.get().begin.line);
            int end = rangeOpt.get().end.line;
            if (start <= typeStartLine || end >= typeEndLine || start > end) {
                return copyRange(allEntries, typeStartLine, typeEndLine);
            }
            boolean alignBefore = (member instanceof CallableDeclaration)
                    || (member instanceof InitializerDeclaration)
                    || (member instanceof TypeDeclaration);
            slices.add(new MemberSlice(start, end, member, null, alignBefore));
        }

        for (int i = 1; i < slices.size(); i++) {
            if (slices.get(i - 1).endLine >= slices.get(i).startLine) {
                return copyRange(allEntries, typeStartLine, typeEndLine);
            }
        }

        for (int i = 0; i < slices.size(); i++) {
            MemberSlice s = slices.get(i);
            List<LineEntry> memberLines;
            if (s.node instanceof TypeDeclaration) {
                memberLines = reorderTypeDeclaration(
                        (TypeDeclaration<?>) s.node, s.startLine, s.endLine, allEntries);
            } else {
                memberLines = copyRange(allEntries, s.startLine, s.endLine);
            }
            if (s.alignBefore && !memberLines.isEmpty()) {
                LineEntry first = memberLines.get(0);
                memberLines.set(0, new LineEntry(first.text, first.origLines, true));
            }
            s.lines = memberLines;
            s.minOrigLine = computeMinOrigLine(memberLines);
            s.originalIndex = i;
        }

        List<List<LineEntry>> interGaps = new ArrayList<>(slices.size());
        for (int i = 0; i < slices.size() - 1; i++) {
            int gapStart = slices.get(i).endLine + 1;
            int gapEnd = slices.get(i + 1).startLine - 1;
            List<LineEntry> gap = (gapStart <= gapEnd)
                    ? copyRange(allEntries, gapStart, gapEnd)
                    : new ArrayList<>();
            for (LineEntry ge : gap) {
                if (!ge.text.trim().isEmpty()) {
                    return copyRange(allEntries, typeStartLine, typeEndLine);
                }
            }
            interGaps.add(gap);
        }

        // Stable-sort only members with original line numbers back into numbered slots
        List<Integer> numberedSlots = new ArrayList<>();
        List<MemberSlice> numberedSlices = new ArrayList<>();
        for (int i = 0; i < slices.size(); i++) {
            if (slices.get(i).minOrigLine > 0) {
                numberedSlots.add(i);
                numberedSlices.add(slices.get(i));
            }
        }
        numberedSlices.sort(Comparator.comparingInt((MemberSlice s) -> s.minOrigLine)
                .thenComparingInt(s -> s.originalIndex));

        List<MemberSlice> reordered = new ArrayList<>(slices);
        for (int i = 0; i < numberedSlots.size(); i++) {
            reordered.set(numberedSlots.get(i), numberedSlices.get(i));
        }

        List<LineEntry> out = new ArrayList<>();
        for (int ln = typeStartLine; ln < slices.get(0).startLine; ln++) {
            out.add(allEntries.get(ln - 1));
        }
        for (int i = 0; i < reordered.size(); i++) {
            MemberSlice cur = reordered.get(i);
            out.addAll(cur.lines);
            if (i < reordered.size() - 1) {
                MemberSlice next = reordered.get(i + 1);
                if (cur.alignBefore || next.alignBefore || cur.lines.size() > 1 || next.lines.size() > 1) {
                    out.add(new LineEntry("", EMPTY_INTS, false));
                } else {
                    out.addAll(interGaps.get(i));
                }
            }
        }
        for (int ln = slices.get(slices.size() - 1).endLine + 1; ln <= typeEndLine; ln++) {
            out.add(allEntries.get(ln - 1));
        }
        return out;
    }

    private static int getEffectiveStartLine(BodyDeclaration<?> decl, int rangeStart) {
        int start = rangeStart;
        if (decl.getComment().isPresent() && decl.getComment().get().getRange().isPresent()) {
            start = Math.min(start, decl.getComment().get().getRange().get().begin.line);
        }
        return start;
    }

    private static List<LineEntry> copyRange(List<LineEntry> all, int startLine1Based, int endLine1Based) {
        List<LineEntry> list = new ArrayList<>(Math.max(0, endLine1Based - startLine1Based + 1));
        for (int ln = startLine1Based; ln <= endLine1Based; ln++) {
            list.add(all.get(ln - 1));
        }
        return list;
    }

    private static int computeMinOrigLine(List<LineEntry> lines) {
        int min = Integer.MAX_VALUE;
        for (LineEntry e : lines) {
            for (int n : e.origLines) {
                if (n > 0 && n < min) {
                    min = n;
                }
            }
        }
        return min == Integer.MAX_VALUE ? -1 : min;
    }

    // -------------------------------------------------------------------------
    // Pass 2: Bidirectional line alignment with LNDS filtering & ceiling guard
    // -------------------------------------------------------------------------

    private List<String> alignLines(List<LineEntry> entries) {
        int n = entries.size();

        // Precompute non-blank prefix counts so we can compute exact next-member line budgets
        int[] nonBlankPrefix = new int[n + 1];
        for (int i = 0; i < n; i++) {
            nonBlankPrefix[i + 1] = nonBlankPrefix[i] + (entries.get(i).text.trim().isEmpty() ? 0 : 1);
        }

        // Identify member segments (separated by memberStart lines) and compute per-segment
        // Longest Non-Decreasing Subsequence (LNDS) anchors so forward spikes (e.g. inverted
        // if/else early returns or for-loop updates) never insert spurious blank lines.
        boolean[] isAnchor = new boolean[n];
        int[] resolvedTarget = new int[n];
        List<int[]> memberFirstAnchors = new ArrayList<>(); // [entryIndex, targetLine]

        List<Integer> segmentStarts = new ArrayList<>();
        segmentStarts.add(0);
        for (int i = 1; i < n; i++) {
            if (entries.get(i).memberStart) {
                segmentStarts.add(i);
            }
        }
        segmentStarts.add(n);

        for (int seg = 0; seg < segmentStarts.size() - 1; seg++) {
            int segStart = segmentStarts.get(seg);
            int segEnd = segmentStarts.get(seg + 1);
            List<Integer> mappedIdx = new ArrayList<>();
            List<Integer> mappedVal = new ArrayList<>();
            int segLastVal = 0;
            for (int i = segStart; i < segEnd; i++) {
                int[] origs = entries.get(i).origLines;
                if (origs.length > 0) {
                    int chosen = selectTargetLine(origs, segLastVal);
                    mappedIdx.add(i);
                    mappedVal.add(chosen);
                    resolvedTarget[i] = chosen;
                    if (chosen > segLastVal) {
                        segLastVal = chosen;
                    }
                }
            }
            if (mappedIdx.isEmpty()) {
                continue;
            }

            // Record the first mapped line of each member segment (for next-member ceiling)
            if (seg > 0 && entries.get(segStart).memberStart) {
                memberFirstAnchors.add(new int[]{mappedIdx.get(0), mappedVal.get(0)});
            }

            // Compute LNDS over mappedVal in this segment
            List<Integer> lndsPositions = computeLndsIndices(mappedVal);
            for (int pos : lndsPositions) {
                isAnchor[mappedIdx.get(pos)] = true;
            }
            // Always allow the very first mapped line of a member to align the member header
            isAnchor[mappedIdx.get(0)] = true;
        }

        // For each entry index i, compute the tightest ceiling imposed by subsequent members:
        // ceiling[i] = min over future member anchors (idx > i) of:
        //              anchorTarget - nonBlankLinesBetween(i, idx)
        int[] nextMemberCeiling = new int[n];
        int[] nextMemberMinTarget = new int[n];
        Arrays.fill(nextMemberCeiling, Integer.MAX_VALUE);
        Arrays.fill(nextMemberMinTarget, Integer.MAX_VALUE);
        int anchorPtr = 0;
        for (int i = 0; i < n; i++) {
            while (anchorPtr < memberFirstAnchors.size() && memberFirstAnchors.get(anchorPtr)[0] <= i) {
                anchorPtr++;
            }
            int minCeiling = Integer.MAX_VALUE;
            int minTarget = Integer.MAX_VALUE;
            for (int k = anchorPtr; k < memberFirstAnchors.size(); k++) {
                int aIdx = memberFirstAnchors.get(k)[0];
                int aTarget = memberFirstAnchors.get(k)[1];
                int nonBlankBetween = nonBlankPrefix[aIdx] - nonBlankPrefix[i];
                int c = aTarget - nonBlankBetween;
                if (c < minCeiling) {
                    minCeiling = c;
                }
                if (aTarget < minTarget) {
                    minTarget = aTarget;
                }
            }
            nextMemberCeiling[i] = minCeiling;
            nextMemberMinTarget[i] = minTarget;
        }

        List<String> result = new ArrayList<>(n);
        List<LineEntry> pending = new ArrayList<>();
        int lastTargetLine = 0;

        for (int idx = 0; idx < n; idx++) {
            LineEntry entry = entries.get(idx);
            if (entry.origLines.length == 0) {
                pending.add(entry);
                continue;
            }

            int insertPos = findFirstMemberStartIndex(pending);
            if (insertPos >= 0) {
                lastTargetLine = 0;
            }
            int targetLine = selectTargetLine(entry.origLines, lastTargetLine);
            if (resolvedTarget[idx] > 0 && !isAnchor[idx]) {
                // Non-anchor outlier inside a method: do not jump forward or squash; emit normally
                for (LineEntry p : pending) {
                    result.add(p.text);
                }
                pending.clear();
                result.add(entry.text);
                continue;
            }

            boolean isBackwardJump = (targetLine <= lastTargetLine);
            int projectedLine = result.size() + pending.size() + 1;
            int gap = targetLine - projectedLine;

            if (gap > 0) {
                int effectiveGap = gap;
                // When inserting blank lines INSIDE a member, or when a member's first mapped line
                // is an outlier greater than a subsequent member's target line (e.g. enum $values()),
                // never push past the ceiling required by subsequent methods!
                if ((insertPos < 0 || targetLine > nextMemberMinTarget[idx]) && nextMemberCeiling[idx] < Integer.MAX_VALUE) {
                    int maxAllowedGap = nextMemberCeiling[idx] - projectedLine;
                    effectiveGap = Math.max(0, Math.min(gap, maxAllowedGap));
                }
                emitPendingWithGap(result, pending, insertPos, effectiveGap);
                pending.clear();
                result.add(entry.text);
            } else if (gap < 0 && !isBackwardJump) {
                int deficit = -gap;
                List<LineEntry> compacted = compactPendingLines(pending, deficit);
                pending.clear();

                // If compaction overshot (e.g. collapsing a large import group saved more lines
                // than deficit), pad back before memberStart so we land EXACTLY on targetLine!
                int newProjected = result.size() + compacted.size() + 1;
                int overshootGap = targetLine - newProjected;
                if (overshootGap > 0) {
                    int compactedInsertPos = findFirstMemberStartIndex(compacted);
                    emitPendingWithGap(result, compacted, compactedInsertPos, overshootGap);
                } else {
                    for (LineEntry c : compacted) {
                        result.add(c.text);
                    }
                }
                result.add(entry.text);
            } else {
                for (LineEntry p : pending) {
                    result.add(p.text);
                }
                pending.clear();
                result.add(entry.text);
            }

            if (targetLine > lastTargetLine) {
                lastTargetLine = targetLine;
            }
        }

        for (LineEntry p : pending) {
            result.add(p.text);
        }
        return result;
    }

    private static void emitPendingWithGap(List<String> result, List<LineEntry> pending, int insertPos, int gap) {
        if (gap <= 0) {
            for (LineEntry p : pending) {
                result.add(p.text);
            }
            return;
        }
        if (insertPos >= 0) {
            for (int i = 0; i < insertPos; i++) {
                result.add(pending.get(i).text);
            }
            for (int i = 0; i < gap; i++) {
                result.add("");
            }
            for (int i = insertPos; i < pending.size(); i++) {
                result.add(pending.get(i).text);
            }
        } else {
            for (LineEntry p : pending) {
                result.add(p.text);
            }
            for (int i = 0; i < gap; i++) {
                result.add("");
            }
        }
    }

    /**
     * Computes the indices (0-based into {@code vals}) of a Longest Non-Decreasing Subsequence.
     * Uses O(m log m) patience sorting; ties naturally keep the smaller tail value, which
     * rejects forward spikes (e.g. 85, 133, 87, 88 -> keeps 85, 87, 88).
     */
    private static List<Integer> computeLndsIndices(List<Integer> vals) {
        int m = vals.size();
        int[] tails = new int[m];       // tail value of LNDS of length len+1
        int[] tailIdx = new int[m];     // index in vals of that tail
        int[] prev = new int[m];        // predecessor index in vals
        Arrays.fill(prev, -1);
        int len = 0;

        for (int i = 0; i < m; i++) {
            int v = vals.get(i);
            // upper_bound: first position in tails[0..len) strictly greater than v
            int lo = 0, hi = len;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (tails[mid] <= v) {
                    lo = mid + 1;
                } else {
                    hi = mid;
                }
            }
            tails[lo] = v;
            tailIdx[lo] = i;
            if (lo > 0) {
                prev[i] = tailIdx[lo - 1];
            }
            if (lo == len) {
                len++;
            }
        }

        List<Integer> indices = new ArrayList<>(len);
        int cur = tailIdx[len - 1];
        while (cur >= 0) {
            indices.add(cur);
            cur = prev[cur];
        }
        // reverse
        for (int i = 0, j = indices.size() - 1; i < j; i++, j--) {
            int tmp = indices.get(i);
            indices.set(i, indices.get(j));
            indices.set(j, tmp);
        }
        return indices;
    }

    private static int selectTargetLine(int[] origLines, int lastTargetLine) {
        for (int n : origLines) {
            if (n >= lastTargetLine) {
                return n;
            }
        }
        return origLines[0];
    }

    private static int findFirstMemberStartIndex(List<LineEntry> pending) {
        for (int i = 0; i < pending.size(); i++) {
            if (pending.get(i).memberStart) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Reclaims up to {@code deficit} lines from a block of unmapped pending lines while preserving
     * valid Java syntax and memberStart markers:
     * <ol>
     *   <li>Drop blank lines.</li>
     *   <li>Collapse same-package explicit imports into wildcard imports.</li>
     *   <li>Pack consecutive import statements onto shared lines if still needed.</li>
     *   <li>Unwrap multi-line signatures / calls / empty blocks onto single lines.</li>
     *   <li>Merge remaining adjacent safe lines (never merging across a memberStart boundary).</li>
     * </ol>
     */
    private static List<LineEntry> compactPendingLines(List<LineEntry> pending, int deficit) {
        List<LineEntry> lines = new ArrayList<>(pending);
        if (deficit <= 0 || lines.isEmpty()) {
            return lines;
        }

        int saved = 0;

        // Step 1: Remove blank lines
        List<LineEntry> step1 = new ArrayList<>(lines.size());
        for (LineEntry e : lines) {
            if (saved < deficit && e.text.trim().isEmpty() && !e.memberStart) {
                saved++;
            } else {
                step1.add(e);
            }
        }
        lines = step1;
        if (saved >= deficit) {
            return lines;
        }

        // Step 2: Collapse same-package imports into wildcard imports
        int beforeCollapse = lines.size();
        lines = collapseImportsIfNeeded(lines, deficit - saved);
        saved += (beforeCollapse - lines.size());
        if (saved >= deficit) {
            return lines;
        }

        // Step 3: Pack consecutive import statements onto shared lines if still needed
        int beforePack = lines.size();
        lines = packImportLines(lines, deficit - saved);
        saved += (beforePack - lines.size());
        if (saved >= deficit) {
            return lines;
        }

        // Step 4: Unwrap multi-line expressions / signatures / empty blocks
        int beforeUnwrap = lines.size();
        lines = unwrapContinuationLines(lines, deficit - saved);
        saved += (beforeUnwrap - lines.size());
        if (saved >= deficit) {
            return lines;
        }

        // Step 5: Merge remaining adjacent safe lines (respecting memberStart boundaries)
        lines = mergeAdjacentSafeLines(lines, deficit - saved);
        return lines;
    }

    private static List<LineEntry> collapseImportsIfNeeded(List<LineEntry> lines, int needToSave) {
        if (needToSave <= 0) {
            return lines;
        }
        Map<String, List<Integer>> pkgToIndices = new LinkedHashMap<>();
        for (int i = 0; i < lines.size(); i++) {
            Matcher m = IMPORT_PATTERN.matcher(lines.get(i).text.trim());
            if (m.matches()) {
                String pkg = m.group(1);
                pkgToIndices.computeIfAbsent(pkg, k -> new ArrayList<>()).add(i);
            }
        }

        List<Map.Entry<String, List<Integer>>> candidates = new ArrayList<>();
        for (Map.Entry<String, List<Integer>> e : pkgToIndices.entrySet()) {
            if (e.getValue().size() >= 2) {
                candidates.add(e);
            }
        }
        candidates.sort((a, b) -> Integer.compare(b.getValue().size(), a.getValue().size()));

        Set<Integer> removeIndices = new HashSet<>();
        Map<Integer, String> replaceIndex = new HashMap<>();
        int saved = 0;
        for (Map.Entry<String, List<Integer>> cand : candidates) {
            if (saved >= needToSave) {
                break;
            }
            List<Integer> idxs = cand.getValue();
            replaceIndex.put(idxs.get(0), "import " + cand.getKey() + ".*;");
            for (int k = 1; k < idxs.size(); k++) {
                removeIndices.add(idxs.get(k));
            }
            saved += (idxs.size() - 1);
        }

        if (removeIndices.isEmpty()) {
            return lines;
        }
        List<LineEntry> out = new ArrayList<>(lines.size() - removeIndices.size());
        for (int i = 0; i < lines.size(); i++) {
            if (removeIndices.contains(i)) {
                continue;
            }
            LineEntry cur = lines.get(i);
            String repl = replaceIndex.get(i);
            out.add(repl != null ? new LineEntry(repl, cur.origLines, cur.memberStart) : cur);
        }
        return out;
    }

    private static List<LineEntry> packImportLines(List<LineEntry> lines, int needToSave) {
        if (needToSave <= 0) {
            return lines;
        }
        List<LineEntry> out = new ArrayList<>(lines.size());
        int saved = 0;
        for (LineEntry e : lines) {
            String trimmed = e.text.trim();
            if (saved < needToSave && !out.isEmpty() && !e.memberStart
                    && trimmed.startsWith("import ") && trimmed.endsWith(";")
                    && out.get(out.size() - 1).text.trim().startsWith("import ")
                    && out.get(out.size() - 1).text.trim().endsWith(";")) {
                LineEntry prev = out.get(out.size() - 1);
                out.set(out.size() - 1, new LineEntry(prev.text + " " + trimmed, prev.origLines, prev.memberStart));
                saved++;
            } else {
                out.add(e);
            }
        }
        return out;
    }

    private static List<LineEntry> unwrapContinuationLines(List<LineEntry> lines, int needToSave) {
        if (needToSave <= 0 || lines.size() < 2) {
            return lines;
        }
        List<LineEntry> out = new ArrayList<>(lines.size());
        int saved = 0;
        for (LineEntry e : lines) {
            if (saved < needToSave && !out.isEmpty() && !e.memberStart) {
                LineEntry prev = out.get(out.size() - 1);
                if (isLikelyContinuation(prev.text, e.text)) {
                    out.set(out.size() - 1, new LineEntry(
                            joinCodeLines(prev.text, e.text), prev.origLines, prev.memberStart));
                    saved++;
                    continue;
                }
            }
            out.add(e);
        }
        return out;
    }

    private static boolean isLikelyContinuation(String prev, String next) {
        String p = prev.trim();
        String n = next.trim();
        if (p.isEmpty() || n.isEmpty()) {
            return false;
        }
        if (hasUnquotedLineComment(p)) {
            return false;
        }
        if (p.endsWith("{") && n.equals("}")) {
            return true;
        }
        if (p.startsWith("@") && !p.endsWith(";") && !p.endsWith("{") && !p.endsWith("}")) {
            return true;
        }
        char last = p.charAt(p.length() - 1);
        if (last == '(' || last == ',' || last == '+' || last == '-' || last == '*'
                || last == '=' || last == '.' || last == '<' || last == '?' || last == ':') {
            return true;
        }
        if (p.endsWith("&&") || p.endsWith("||") || p.endsWith("throws")
                || p.endsWith("extends") || p.endsWith("implements")) {
            return true;
        }
        if (n.startsWith(")") || n.startsWith(".") || n.startsWith(",") || n.startsWith("?")
                || n.startsWith(":") || n.startsWith("&&") || n.startsWith("||")
                || n.startsWith("else") || n.startsWith("catch") || n.startsWith("finally")) {
            return true;
        }
        return false;
    }

    private static List<LineEntry> mergeAdjacentSafeLines(List<LineEntry> lines, int needToSave) {
        if (needToSave <= 0 || lines.size() < 2) {
            return lines;
        }
        List<LineEntry> out = new ArrayList<>(lines.size());
        int saved = 0;
        for (LineEntry e : lines) {
            if (saved < needToSave && !out.isEmpty() && !e.memberStart) {
                LineEntry prev = out.get(out.size() - 1);
                if (canSafelyAppendToPrevious(prev.text, e.text)) {
                    out.set(out.size() - 1, new LineEntry(
                            joinCodeLines(prev.text, e.text), prev.origLines, prev.memberStart));
                    saved++;
                    continue;
                }
            }
            out.add(e);
        }
        return out;
    }

    private static boolean canSafelyAppendToPrevious(String prev, String next) {
        String p = prev.trim();
        String n = next.trim();
        if (p.isEmpty() || n.isEmpty()) {
            return false;
        }
        if (p.startsWith("//")) {
            return false;
        }
        if (p.startsWith("package ")) {
            return false;
        }
        return true;
    }

    private static String joinCodeLines(String prev, String next) {
        String safePrev = convertTrailingLineCommentToBlock(prev);
        String trimmedNext = next.trim();
        if (safePrev.endsWith("(") || trimmedNext.startsWith(")")
                || trimmedNext.startsWith(",") || trimmedNext.startsWith(".")) {
            return safePrev + trimmedNext;
        }
        return safePrev + " " + trimmedNext;
    }

    private static String convertTrailingLineCommentToBlock(String line) {
        int idx = findUnquotedLineCommentIndex(line);
        if (idx < 0) {
            return line;
        }
        String code = line.substring(0, idx).stripTrailing();
        String commentBody = line.substring(idx + 2).replace("*/", "* /").trim();
        if (commentBody.isEmpty()) {
            return code;
        }
        return code + " /* " + commentBody + " */";
    }

    private static boolean hasUnquotedLineComment(String line) {
        return findUnquotedLineCommentIndex(line) >= 0;
    }

    private static int findUnquotedLineCommentIndex(String line) {
        boolean inString = false;
        boolean inChar = false;
        boolean inBlockComment = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inBlockComment) {
                if (c == '*' && i + 1 < line.length() && line.charAt(i + 1) == '/') {
                    inBlockComment = false;
                    i++;
                }
                continue;
            }
            if (c == '\\' && (inString || inChar)) {
                i++;
                continue;
            }
            if (c == '"' && !inChar) {
                inString = !inString;
            } else if (c == '\'' && !inString) {
                inChar = !inChar;
            } else if (!inString && !inChar && c == '/' && i + 1 < line.length()) {
                char next = line.charAt(i + 1);
                if (next == '/') {
                    return i;
                } else if (next == '*') {
                    inBlockComment = true;
                    i++;
                }
            }
        }
        return -1;
    }

    // -------------------------------------------------------------------------
    // Helper data structures
    // -------------------------------------------------------------------------

    private static final int[] EMPTY_INTS = new int[0];

    private static final class LineEntry {
        final String text;
        final int[] origLines;
        final boolean memberStart;

        LineEntry(String text, int[] origLines, boolean memberStart) {
            this.text = text;
            this.origLines = origLines;
            this.memberStart = memberStart;
        }
    }

    private static final class MemberSlice {
        final int startLine;
        final int endLine;
        final BodyDeclaration<?> node;
        final boolean alignBefore;
        List<LineEntry> lines;
        int minOrigLine;
        int originalIndex;

        MemberSlice(int startLine, int endLine, BodyDeclaration<?> node, List<LineEntry> lines, boolean alignBefore) {
            this.startLine = startLine;
            this.endLine = endLine;
            this.node = node;
            this.lines = lines;
            this.alignBefore = alignBefore;
        }
    }
}
