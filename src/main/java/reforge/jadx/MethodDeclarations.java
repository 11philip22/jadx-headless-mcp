package reforge.jadx;

import java.io.IOException;
import java.net.URI;
import java.util.*;
import javax.tools.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import jadx.api.ICodeInfo;
import jadx.api.metadata.annotations.*;
import jadx.core.dex.nodes.MethodNode;

/** Match JADX's declaration anchors to the JDK parser's source ranges, without resolving application types. */
final class MethodDeclarations {
    private record Range(int start, int end) {}
    private final Map<ICodeInfo, Map<MethodNode, Range>> parsed = new WeakHashMap<>();

    String extract(MethodNode method, ICodeInfo code) throws IOException {
        Map<MethodNode, Range> ranges = parsed.get(code);
        if (ranges == null) {
            ranges = parse(code);
            parsed.put(code, ranges);
        }
        Range range = ranges.get(method);
        if (range == null) throw new IllegalStateException(ranges.containsKey(method)
                ? "No verified Java declaration boundaries" : "No Java declaration rendered");
        return code.getCodeStr().substring(range.start(), range.end());
    }

    private static Map<MethodNode, Range> parse(ICodeInfo code) throws IOException {
        String text = code.getCodeStr();
        var source = new SimpleJavaFileObject(URI.create("string:///Source.java"), JavaFileObject.Kind.SOURCE) {
            @Override public CharSequence getCharContent(boolean ignored) { return text; }
        };
        var anchors = new TreeMap<Integer, MethodNode>();
        code.getCodeMetadata().getAsMap().forEach((offset, annotation) -> {
            if (annotation instanceof NodeDeclareRef ref && ref.getNode() instanceof MethodNode method)
                anchors.put(offset, method);
        });
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new IllegalStateException("The JDK source parser is unavailable");
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        Map<MethodNode, Range> result = new HashMap<>();
        Set<MethodNode> ambiguous = new HashSet<>();
        for (MethodNode method : anchors.values()) {
            if (result.containsKey(method)) ambiguous.add(method);
            result.put(method, null);
        }
        try (var files = compiler.getStandardFileManager(diagnostics, null, null)) {
            var task = (JavacTask) compiler.getTask(null, files, diagnostics, List.of("-proc:none"), null, List.of(source));
            CompilationUnitTree unit = task.parse().iterator().next();
            var positions = Trees.instance(task).getSourcePositions();
            var errors = new TreeSet<Long>();
            diagnostics.getDiagnostics().stream().filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
                    .forEach(d -> errors.add(d.getPosition()));
            new TreeScanner<Void, Void>() {
                @Override public Void visitMethod(MethodTree tree, Void unused) {
                    recordRange(tree, tree.getBody(), tree.getName().toString());
                    return super.visitMethod(tree, unused);
                }

                @Override public Void visitClass(ClassTree tree, Void unused) {
                    for (Tree member : tree.getMembers())
                        if (member instanceof BlockTree block) recordRange(block, block, block.isStatic() ? "<clinit>" : "<init>");
                    return super.visitClass(tree, unused);
                }

                private void recordRange(Tree tree, BlockTree body, String name) {
                    int start = (int) positions.getStartPosition(unit, tree);
                    int end = (int) positions.getEndPosition(unit, tree);
                    if (start < 0 || end <= start || end > text.length()) return;
                    int headerEnd = body == null ? end - 1 : (int) positions.getStartPosition(unit, body);
                    if (headerEnd < start || !errors.subSet((long) start, (long) end).isEmpty()) return;
                    var header = anchors.subMap(start, true, headerEnd, true);
                    if (header.size() != 1) return;
                    MethodNode method = header.firstEntry().getValue();
                    if (ambiguous.contains(method) || !name.equals(method.getAlias()) && !name.equals(method.getName())) return;
                    if (body == null) {
                        var flags = method.getAccessFlags();
                        if (!(flags.isAbstract() || flags.isNative()) || text.charAt(end - 1) != ';') return;
                    } else if (method.isNoCode() || text.charAt(end - 1) != '}'
                            || !(code.getCodeMetadata().getAt(end) instanceof NodeEnd)) return;
                    int lineStart = text.lastIndexOf('\n', start - 1) + 1;
                    result.put(method, new Range(text.substring(lineStart, start).isBlank() ? lineStart : start, end));
                }
            }.scan(unit, null);
        }
        return result;
    }
}
