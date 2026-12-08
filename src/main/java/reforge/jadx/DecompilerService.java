package reforge.jadx;

import java.util.*;
import static reforge.jadx.JadxModels.*;
import java.io.IOException;
import jadx.api.*;
import jadx.api.metadata.ICodeAnnotation;
import jadx.api.metadata.annotations.*;
import jadx.core.dex.nodes.*;

/** On-demand source and metadata; cache operations go through the cache owner. */
final class DecompilerService implements JadxServices.Decompiler {
    private final JadxNodes nodes;
    private final JadxCodeCache cache;
    private final MethodDeclarations declarations = new MethodDeclarations();
    DecompilerService(JadxNodes nodes, JadxCodeCache cache) { this.nodes = nodes; this.cache = cache; }

    @Override public ICodeInfo source(ClassNode cls) {
        ClassNode top = JadxNodes.sourceOwner(cls);
        cache.recordRequest(top.getRawName());
        ICodeInfo code = top.decompile();
        if (!code.hasMetadata() || code.getCodeStr().isBlank()) {
            String reason = code.hasMetadata() ? "Empty Java source" : "Missing Java source metadata";
            Set<String> details = SourceDiagnostics.errors(top);
            throw new IllegalStateException(reason + " for " + top.getRawName()
                    + (details.isEmpty() ? "" : ": " + String.join("\n", details)));
        }
        return code;
    }

    @Override public List<String> sourceErrors(ClassNode cls, Set<String> reported) {
        List<String> errors = new ArrayList<>();
        SourceDiagnostics.rendered(cls).forEach((id, problems) -> {
            if (reported.add(id)) errors.add(id + ": " + String.join("\n", problems));
        });
        return errors;
    }

    @Override public ClassSource classSource(String name, boolean numbered) {
        ClassNode cls = nodes.cls(name);
        ICodeInfo code = source(cls);
        String text = code.getCodeStr();
        if (numbered) {
            List<String> numberedLines = new ArrayList<>();
            for (String line : WorkerJson.lines(text)) numberedLines.add((numberedLines.size() + 1) + ": " + line);
            text = String.join("\n", numberedLines);
        }
        return new ClassSource(JadxNodes.describe(cls), text, sourceErrors(cls, new HashSet<>()));
    }

    @Override public MethodSource methodSource(MethodRequest request) {
        MethodNode method = nodes.method(request);
        Identity id = JadxNodes.describe(method);
        Set<String> problems = new LinkedHashSet<>();
        try {
            ICodeInfo code = source(method.getParentClass());
            problems.addAll(SourceDiagnostics.rendered(method.getParentClass()).getOrDefault(id.originalId(), List.of()));
            if (problems.isEmpty()) return new MethodSource(id, declarations.extract(method, code), List.of(), false);
        } catch (Exception | StackOverflowError failure) {
            problems.addAll(SourceDiagnostics.of(method));
            problems.addAll(SourceDiagnostics.errors(method));
            problems.add("Java source unavailable: " + failure);
        }
        try {
            return new MethodSource(id, ClassService.methodSmali(method), List.copyOf(problems), true);
        } catch (Exception failure) {
            throw new IllegalStateException(id.originalId() + ": " + String.join("\n", problems)
                    + "\nDisassembly failed: " + failure, failure);
        }
    }

    @Override public CacheStats cacheStats() throws IOException { return cache.stats(); }
    @Override public CacheStats clearCache() throws IOException { cache.clear(); return cache.stats(); }
    @Override public void invalidateCache() throws IOException { cache.invalidate(); }

    @Override public List<Variable> variables(ICodeInfo code) {
        Map<String, Variable> result = new LinkedHashMap<>();
        for (ICodeAnnotation value : code.getCodeMetadata().getAsMap().values()) {
            ICodeAnnotation ann = value instanceof NodeDeclareRef declaration ? declaration.getNode() : value;
            if (ann instanceof VarNode variable) {
                String method = JadxNodes.describe(variable.getMth()).originalId();
                result.put(method + ":" + variable.getReg() + ":" + variable.getSsa(), new Variable(method, variable.getName(), variable.getReg(), variable.getSsa()));
            }
        }
        return new ArrayList<>(result.values());
    }

    @Override public SortedMap<Integer, Target> lineTargets(ICodeInfo code) {
        String text = code.getCodeStr();
        List<Integer> starts = new ArrayList<>();
        if (!text.isEmpty()) starts.add(0);
        var matcher = WorkerJson.NEWLINE.matcher(text);
        while (matcher.find()) if (matcher.end() < text.length()) starts.add(matcher.end());
        SortedMap<Integer, Target> targets = new TreeMap<>();
        var metadata = code.getCodeMetadata();
        for (var entry : metadata.getAsMap().entrySet()) {
            int found = Collections.binarySearch(starts, entry.getKey());
            int line = found >= 0 ? found + 1 : -found - 1;
            if (entry.getValue() instanceof NodeDeclareRef declaration && declaration.getNode() instanceof ICodeNode node)
                targets.put(line, new Target(JadxNodes.nodeRef(node), null));
            else if (entry.getValue() instanceof InsnCodeOffset offset && metadata.getNodeAt(entry.getKey()) instanceof MethodNode method)
                targets.putIfAbsent(line, new Target(JadxNodes.nodeRef(method), new CodeRef("INSN", offset.getOffset())));
        }
        return targets;
    }
}
