package reforge.jadx;

import java.util.*;
import jadx.api.*;
import jadx.api.impl.AnnotatedCodeWriter;
import jadx.api.metadata.ICodeNodeRef;
import jadx.api.metadata.annotations.NodeDeclareRef;
import jadx.api.plugins.input.data.attributes.*;
import jadx.api.plugins.pass.JadxPassInfo;
import jadx.api.plugins.pass.impl.OrderedJadxPassInfo;
import jadx.api.plugins.pass.types.JadxDecompilePass;
import jadx.core.dex.attributes.*;
import jadx.core.dex.nodes.*;

/** Keep method diagnostics when JADX unloads its intermediate representation after code generation. */
final class SourceDiagnostics implements JadxDecompilePass {
    private record Problems(List<String> messages) implements IJadxAttribute {
        private static final IJadxAttrType<Problems> TYPE = IJadxAttrType.create("method source problems");
        @Override public IJadxAttrType<Problems> getAttrType() { return TYPE; }
        @Override public boolean keepLoaded() { return true; }
    }

    private record Rendered(Map<String, List<String>> errors) implements IJadxAttribute {
        private static final IJadxAttrType<Rendered> TYPE = IJadxAttrType.create("rendered source errors");
        @Override public IJadxAttrType<Rendered> getAttrType() { return TYPE; }
        @Override public boolean keepLoaded() { return true; }
    }

    static Map<String, List<String>> rendered(ClassNode cls) {
        Rendered snapshot = JadxNodes.sourceOwner(cls).get(Rendered.TYPE);
        if (snapshot == null) throw new IllegalStateException("Missing rendering diagnostics for " + cls.getRawName());
        return snapshot.errors();
    }

    static List<String> of(MethodNode method) {
        Problems problems = method.get(Problems.TYPE);
        return problems == null ? List.of() : problems.messages();
    }

    static Set<String> errors(ICodeNode node) {
        Set<String> errors = new LinkedHashSet<>();
        node.getAll(AType.JADX_ERROR).forEach(e -> {
            String message = e.getError();
            for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause())
                message += ": " + cause;
            errors.add(message);
        });
        return errors;
    }

    private static Set<String> current(MethodNode method) {
        Set<String> messages = errors(method);
        var comments = method.get(AType.JADX_COMMENTS);
        if (comments != null) comments.getComments().getOrDefault(CommentsLevel.WARN, Set.of()).stream()
                .filter(s -> s.startsWith("Code restructure failed:")).forEach(messages::add);
        if (messages.isEmpty() && method.contains(AFlag.INCONSISTENT_CODE))
            messages.add("JADX marked this method's control flow as inconsistent");
        return messages;
    }

    static class Writer extends AnnotatedCodeWriter {
        Writer(JadxArgs args) { super(args); }

        @Override public void attachDefinition(ICodeNodeRef node) {
            if (node instanceof MethodNode m && !m.isNoCode() && m.getRegion() == null && of(m).isEmpty())
                m.addAttr(new Problems(List.of("JADX has no structured region for this method")));
            super.attachDefinition(node);
        }

        @Override public ICodeInfo finish() {
            // The final writer contains the merged annotations for the whole compilation unit.
            getRawAnnotations().entrySet().stream()
                    .filter(e -> e.getValue() instanceof NodeDeclareRef ref && ref.getNode() instanceof ClassNode)
                    .min(Map.Entry.comparingByKey())
                    .ifPresent(e -> snapshot((ClassNode) ((NodeDeclareRef) e.getValue()).getNode()));
            return super.finish();
        }
    }

    private static void snapshot(ClassNode owner) {
        Set<ClassNode> classes = new LinkedHashSet<>(List.of(owner));
        owner.getInnerAndInlinedClassesRecursive(classes);
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (ClassNode cls : classes) {
            Set<String> classErrors = errors(cls);
            if (!classErrors.isEmpty()) result.put(cls.getRawName(), List.copyOf(classErrors));
            for (MethodNode method : cls.getMethods()) {
                Set<String> messages = new LinkedHashSet<>(of(method));
                messages.addAll(current(method));
                if (!messages.isEmpty()) result.put(JadxNodes.describe(method).originalId(), List.copyOf(messages));
            }
        }
        owner.addAttr(new Rendered(Collections.unmodifiableMap(result)));
    }

    @Override public JadxPassInfo getInfo() {
        return new OrderedJadxPassInfo("KeepSourceDiagnostics", "Retain incomplete method diagnostics").before(JadxPassInfo.END);
    }

    @Override public void init(RootNode ignored) {}
    @Override public void visit(MethodNode ignored) {}

    @Override public boolean visit(ClassNode cls) {
        // JADX skips method visitors once the method has an error.
        for (MethodNode method : cls.getMethods()) {
            Set<String> messages = current(method);
            if (messages.isEmpty()) method.remove(Problems.TYPE);
            else method.addAttr(new Problems(List.copyOf(messages)));
        }
        return true;
    }
}
