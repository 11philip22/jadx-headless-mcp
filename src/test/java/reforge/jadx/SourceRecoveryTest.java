package reforge.jadx;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.*;
import com.google.gson.JsonObject;
import io.modelcontextprotocol.spec.McpSchema;
import jadx.api.*;
import jadx.api.impl.SimpleCodeWriter;
import jadx.api.metadata.ICodeAnnotation;
import jadx.api.metadata.ICodeNodeRef;
import jadx.api.metadata.annotations.NodeEnd;
import jadx.api.plugins.input.data.IClassData;
import jadx.core.codegen.RegionGen;
import jadx.core.dex.attributes.AttrNode;
import jadx.core.dex.nodes.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static reforge.jadx.JadxModels.*;

class SourceRecoveryTest {
    private static final String SAMPLE = "fixture.Sample";
    @TempDir Path workspace;
    private JadxSession session;
    private JadxNodes nodes;
    private DecompilerService source;

    @BeforeEach void fixture() throws Exception { RecoveryDex.write(workspace); }
    @AfterEach void close() { if (session != null) session.close(); }

    private void open() throws Exception {
        Path directory = workspace.resolve("analysis/jadx");
        session = new JadxSession(directory, JadxInputs.read(workspace), new JadxEditStore(directory));
        nodes = new JadxNodes(session);
        source = new DecompilerService(nodes, session.codeCache());
    }

    private MethodSource method(String name) {
        return source.methodSource(new MethodRequest(SAMPLE, name, null));
    }

    private static String java(MethodSource result) {
        assertFalse(result.smali(), () -> result.analysisErrors().toString());
        assertEquals(List.of(), result.analysisErrors());
        return result.code().replace("\r\n", "\n").strip();
    }

    private static String smali(MethodSource result, String reason) {
        assertTrue(result.smali(), result::code);
        assertTrue(result.analysisErrors().stream().anyMatch(e -> e.contains(reason)), () -> result.analysisErrors().toString());
        assertTrue(result.code().startsWith(".method "));
        assertTrue(result.code().endsWith(".end method"));
        assertEquals(1, result.code().lines().filter(".end method"::equals).count());
        return result.code();
    }

    @Test void boundsJavaAndPreservesOriginalLookups() throws Exception {
        open();
        assertEquals("public static void aaa() {\n    }", java(method("aaa")));
        assertEquals("public abstract void abstractOne();", java(method("abstractOne")));
        assertEquals("public native void abstractTwoNative();", java(method("abstractTwoNative")));
        assertEquals("@Deprecated\n    public void annotated() {\n    }", java(method("annotated")));
        assertTrue(java(method("access$100")).contains("return number;"));
        String unsupported = java(method("unsupported"));
        assertTrue(unsupported.contains("throw new UnsupportedOperationException(\"Method not decompiled: }; /*\");"), unsupported);
        var nested = source.methodSource(new MethodRequest("fixture.Sample.Inner", "nested", null));
        assertEquals("fixture.Sample$Inner->nested()V", nested.identity().originalId());
        assertEquals("public void nested() {\n        }", java(nested));
        String outer = java(method("make"));
        assertTrue(outer.startsWith("public static Runnable make() {"), outer);
        assertTrue(outer.contains("public void run() {"), outer);
        assertTrue(outer.endsWith("};\n    }"), outer);
        var run = source.methodSource(new MethodRequest("fixture.Callback", "run", null));
        assertTrue(java(run).contains("public void run() {"));
        assertEquals("fixture.Callback->run()V", run.identity().originalId());
    }

    @Test void analysisErrorsAndQuotedSmaliUseTheOriginalOverload() throws Exception {
        open();
        var target = nodes.cls(SAMPLE).searchMethodByShortId("choose value(I)I");
        target.addWarnComment("Code restructure failed: missing block: B:7");
        var result = source.methodSource(new MethodRequest(SAMPLE, "choose value", "(I)I"));
        String block = smali(result, "missing block: B:7");
        assertTrue(block.startsWith(".method public static `choose value`(I)I"), block);
        assertTrue(block.contains(".packed-switch 0x1"), block);
        var labels = block.lines().map(String::strip).filter(l -> l.startsWith(":pswitch_") && !l.contains("data")).toList();
        assertEquals(2, new HashSet<>(labels).size(), block);
        labels.forEach(l -> assertEquals(2, Collections.frequency(labels, l), block));
        assertTrue(block.contains(".catch Ljava/lang/Exception;"), block);
        assertTrue(block.contains("move-exception"), block);
        assertTrue(target.getParentClass().getClsData().getDisassembledCode().contains(block));
        assertEquals(List.of("Code restructure failed: missing block: B:7"), result.analysisErrors());
        smali(method("badRegister"), "register");
        java(source.methodSource(new MethodRequest(SAMPLE, "choose value", "()V")));
    }

    private static final class BrokenBlock extends AttrNode implements IContainer {
        @Override public String baseString() { return "broken fixture block"; }
        @Override public void generate(RegionGen gen, ICodeWriter code) { throw new IllegalStateException("late fixture failure"); }
    }

    @Test void finishCapturesRenderingFailureAndInlinedMethodsOnce() throws Exception {
        open();
        ClassNode owner = nodes.cls(SAMPLE);
        owner.searchMethodByShortId("aaa()V").addWarnComment("Code restructure failed: missing block before rendering");
        owner.root().getArgs().setCodeWriterProvider(args -> new SourceDiagnostics.Writer(args) {
            @Override public void attachDefinition(ICodeNodeRef node) {
                if (node instanceof MethodNode m && Set.of("aaa", "run").contains(m.getName())) m.getRegion().add(new BrokenBlock());
                super.attachDefinition(node);
            }
        });
        var cold = method("aaa");
        smali(cold, "late fixture failure");
        assertEquals(1, cold.analysisErrors().stream().filter(e -> e.contains("missing block before rendering")).count());
        assertEquals(1, cold.analysisErrors().stream().filter(e -> e.contains("late fixture failure")).count());
        assertEquals(cold, method("aaa"));
        java(method("annotated"));
        var cls = source.classSource(SAMPLE, true);
        String inlined = "fixture.Callback->run()V";
        assertTrue(owner.getInlinedClasses().contains(nodes.cls("fixture.Callback")));
        assertFalse(owner.getInnerClasses().contains(nodes.cls("fixture.Callback")));
        smali(source.methodSource(new MethodRequest("fixture.Callback", "run", null)), "late fixture failure");
        assertEquals(1, cls.analysisErrors().stream().filter(e -> e.startsWith(inlined) && e.contains("late fixture failure")).count());
        assertTrue(cls.code().contains("throw new UnsupportedOperationException"), cls::code);
        assertTrue(cls.code().startsWith("1: "));
        var search = new SearchService(session, nodes, source, new JadxEditStore(workspace.resolve("analysis/jadx")));
        var found = search.search(new SearchRequest(Set.of("code"), new PageRequest(0, 0), "runnable", "fixture"));
        assertEquals(1, found.partialFailures().stream().filter(SourceErrors.class::isInstance).map(SourceErrors.class::cast)
                .flatMap(f -> f.errors().stream()).filter(e -> e.startsWith(inlined) && e.contains("late fixture failure")).count());
        owner.root().getArgs().setCodeWriterProvider(SourceDiagnostics.Writer::new);
        source.clearCache();
        java(method("aaa"));
        assertFalse(source.classSource(SAMPLE, false).analysisErrors().toString().contains("late fixture failure"));
    }

    @Test void recoversFromClassFailureMissingMetadataAndMissingRegion() throws Exception {
        open();
        var args = nodes.cls(SAMPLE).root().getArgs();
        args.setCodeWriterProvider(a -> new SourceDiagnostics.Writer(a) {
            @Override public ICodeInfo finish() { throw new IllegalStateException("class fixture failure"); }
        });
        smali(method("aaa"), "class fixture failure");
        source.clearCache();
        args.setCodeWriterProvider(SimpleCodeWriter::new);
        smali(method("aaa"), "Missing Java source metadata");
        source.clearCache();
        args.setCodeWriterProvider(a -> new SourceDiagnostics.Writer(a) {
            @Override public void attachDefinition(ICodeNodeRef node) {
                if (node instanceof MethodNode m && m.getName().equals("aaa")) m.setRegion(null);
                super.attachDefinition(node);
            }
        });
        smali(method("aaa"), "no structured region");
        java(method("annotated"));
    }

    @Test void requiresBothADeclarationAndItsOwnEnd() throws Exception {
        open();
        nodes.cls(SAMPLE).root().getArgs().setCodeWriterProvider(args -> new SourceDiagnostics.Writer(args) {
            private boolean omitEnd;
            @Override public void attachDefinition(ICodeNodeRef node) {
                if (node instanceof MethodNode method) {
                    if (method.getName().equals("aaa")) return;
                    omitEnd = method.getName().equals("annotated");
                }
                super.attachDefinition(node);
            }
            @Override public void attachAnnotation(ICodeAnnotation annotation) {
                if (omitEnd && annotation instanceof NodeEnd) omitEnd = false;
                else super.attachAnnotation(annotation);
            }
        });
        smali(method("aaa"), "No Java declaration rendered");
        smali(method("annotated"), "No verified Java declaration boundaries");
        java(method("abstractTwoNative"));
    }

    @Test void reportsBothFailuresAgainstTheResolvedMethod() throws Exception {
        open();
        var cls = nodes.cls(SAMPLE);
        var broken = new ClassNode(cls.root(), cls.getClsData()) {
            @Override public ICodeInfo decompile() { throw new IllegalStateException("fixture render failed"); }
            @Override public IClassData getClsData() { throw new IllegalStateException("fixture disassembly failed"); }
        };
        var methods = cls.getMethods();
        methods.set(methods.indexOf(cls.searchMethodByShortId("aaa()V")), broken.searchMethodByShortId("aaa()V"));
        String error = assertThrows(IllegalStateException.class, () -> method("aaa")).getMessage();
        assertTrue(error.contains(SAMPLE + "->aaa()V"), error);
        assertTrue(error.contains("fixture render failed"), error);
        assertTrue(error.contains("fixture disassembly failed"), error);
    }

    @Test void mcpLifecycleIsLazyAndRegeneratesOriginalIds() throws Exception {
        PrintStream stdout = System.out, stderr = System.err;
        try (var worker = new JadxWorker(workspace)) {
            var tools = new JadxTools(worker);
            JsonObject initial = success(tools, "get_cache_stats", Map.of());
            assertEquals(0, initial.get("source_request_misses").getAsInt());
            assertEquals(0, initial.get("cached_classes").getAsInt());
            var request = Map.<String, Object>of("class_name", SAMPLE, "method_name", "badRegister");
            JsonObject cold = success(tools, "get_method_by_name", request);
            assertEquals("smali", cold.get("source_format").getAsString());
            assertEquals(SAMPLE + "->badRegister()I", cold.get("original_id").getAsString());
            assertTrue(cold.get("code").getAsString().endsWith(".end method"));
            assertFalse(cold.getAsJsonArray("analysis_errors").isEmpty());
            assertEquals(cold, success(tools, "get_method_by_name", request));
            assertEquals(1, success(tools, "get_cache_stats", Map.of()).get("source_request_hits").getAsInt());
            var javaRequest = Map.<String, Object>of("class_name", SAMPLE, "method_name", "aaa");
            success(tools, "rename_method", Map.of("class_name", SAMPLE, "method_name", "aaa", "new_name", "renamed"));
            for (String operation : List.of("clear_cache", "reload_inputs")) {
                success(tools, operation, Map.of());
                assertEquals(0, success(tools, "get_cache_stats", Map.of()).get("cached_classes").getAsInt());
                assertEquals(cold, success(tools, "get_method_by_name", request));
                var renamed = success(tools, "get_method_by_name", javaRequest);
                assertEquals(SAMPLE + "->aaa()V", renamed.get("original_id").getAsString());
                assertTrue(renamed.get("code").getAsString().contains("void renamed()"));
                assertTrue(renamed.getAsJsonArray("analysis_errors").isEmpty());
                assertFalse(renamed.has("source_format"));
            }
            String ambiguous = failure(tools, Map.of("class_name", SAMPLE, "method_name", "choose value"));
            assertTrue(ambiguous.contains(SAMPLE + "->choose value(I)I") && ambiguous.contains(SAMPLE + "->choose value()V"), ambiguous);
            assertTrue(failure(tools, Map.of("class_name", "fixture.Absent", "method_name", "x")).contains("fixture.Absent"));
            assertTrue(failure(tools, Map.of("class_name", SAMPLE, "method_name", "absent")).contains(SAMPLE + "->absent"));
        } finally {
            if (System.err != stderr) System.err.close();
            System.setOut(stdout);
            System.setErr(stderr);
        }
    }

    private static McpSchema.CallToolResult call(JadxTools tools, String name, Map<String, Object> args) {
        return tools.tools.stream().filter(t -> t.tool().name().equals(name)).findFirst().orElseThrow()
                .callHandler().apply(null, new McpSchema.CallToolRequest(name, args));
    }

    private static JsonObject success(JadxTools tools, String name, Map<String, Object> args) {
        var response = call(tools, name, args);
        assertFalse(Boolean.TRUE.equals(response.isError()), () -> response.content().toString());
        return WorkerJson.JSON.toJsonTree(response.structuredContent()).getAsJsonObject();
    }

    private static String failure(JadxTools tools, Map<String, Object> args) {
        var response = call(tools, "get_method_by_name", args);
        assertTrue(response.isError());
        return ((McpSchema.TextContent) response.content().getFirst()).text();
    }
}
