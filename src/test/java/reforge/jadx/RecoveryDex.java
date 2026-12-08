package reforge.jadx;

import java.nio.file.*;
import java.util.*;
import com.android.tools.smali.dexlib2.*;
import com.android.tools.smali.dexlib2.builder.MethodImplementationBuilder;
import com.android.tools.smali.dexlib2.builder.instruction.*;
import com.android.tools.smali.dexlib2.iface.MethodImplementation;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.immutable.*;
import com.android.tools.smali.dexlib2.immutable.instruction.*;
import com.android.tools.smali.dexlib2.immutable.reference.*;
import static com.android.tools.smali.dexlib2.Opcode.*;

final class RecoveryDex {
    private static final String SAMPLE = "Lfixture/Sample;", INNER = "Lfixture/Sample$Inner;";
    private static final String TASK = "Lfixture/Callback;", OBJECT = "Ljava/lang/Object;";
    private static final String RUNNABLE = "Ljava/lang/Runnable;", EXCEPTION = "Ljava/lang/UnsupportedOperationException;";
    private static final int PUBLIC = 1, STATIC = 8, NATIVE = 0x100, ABSTRACT = 0x400, SYNTHETIC = 0x1000;
    private static final ImmutableInstruction10x DONE = new ImmutableInstruction10x(RETURN_VOID);

    static void write(Path workspace) throws Exception {
        var empty = code(1, DONE);
        var annotation = new ImmutableAnnotation(AnnotationVisibility.RUNTIME, "Ljava/lang/Deprecated;", Set.of());
        var sample = new ImmutableClassDef(SAMPLE, PUBLIC | ABSTRACT, OBJECT, List.of(), null, Set.of(),
                List.of(new ImmutableField(SAMPLE, "number", "I", 2 | STATIC, null, Set.of(), Set.of())), List.of(
                method(SAMPLE, "aaa", List.of(), "V", PUBLIC | STATIC, empty),
                method(SAMPLE, "abstractOne", List.of(), "V", PUBLIC | ABSTRACT, null),
                new ImmutableMethod(SAMPLE, "annotated", List.of(), "V", PUBLIC, Set.of(annotation), Set.of(), empty),
                method(SAMPLE, "abstractTwoNative", List.of(), "V", PUBLIC | NATIVE, null),
                method(SAMPLE, "access$100", List.of(), "I", STATIC | SYNTHETIC, code(1,
                        new ImmutableInstruction21c(SGET, 0, new ImmutableFieldReference(SAMPLE, "number", "I")),
                        new ImmutableInstruction11x(RETURN, 0))),
                method(SAMPLE, "unsupported", List.of(), "V", PUBLIC | STATIC, code(2,
                        new ImmutableInstruction21c(NEW_INSTANCE, 0, new ImmutableTypeReference(EXCEPTION)),
                        new ImmutableInstruction21c(CONST_STRING, 1, new ImmutableStringReference("Method not decompiled: }; /*")),
                        new ImmutableInstruction35c(INVOKE_DIRECT, 2, 0, 1, 0, 0, 0,
                                new ImmutableMethodReference(EXCEPTION, "<init>", List.of("Ljava/lang/String;"), "V")),
                        new ImmutableInstruction11x(THROW, 0))),
                method(SAMPLE, "make", List.of(), RUNNABLE, PUBLIC | STATIC, code(1,
                        new ImmutableInstruction21c(NEW_INSTANCE, 0, new ImmutableTypeReference(TASK)),
                        constructor(TASK), new ImmutableInstruction11x(RETURN_OBJECT, 0))),
                method(SAMPLE, "badRegister", List.of(), "I", PUBLIC | STATIC,
                        code(1, new ImmutableInstruction11x(RETURN, 3))),
                method(SAMPLE, "choose value", List.of("I"), "I", PUBLIC | STATIC, dispatch()),
                method(SAMPLE, "choose value", List.of(), "V", PUBLIC | STATIC, empty)));
        var inner = new ImmutableClassDef(INNER, PUBLIC, OBJECT, List.of(), null, Set.of(), List.of(),
                List.of(method(INNER, "nested", List.of(), "V", PUBLIC, empty),
                        method(INNER, "read", List.of(), "I", PUBLIC, code(2,
                                new ImmutableInstruction35c(INVOKE_STATIC, 0, 0, 0, 0, 0, 0,
                                        new ImmutableMethodReference(SAMPLE, "access$100", List.of(), "I")),
                                new ImmutableInstruction11x(MOVE_RESULT, 0), new ImmutableInstruction11x(RETURN, 0)))));
        var callback = new ImmutableClassDef(TASK, SYNTHETIC, OBJECT, List.of(RUNNABLE), null, Set.of(), List.of(), List.of(
                method(TASK, "<init>", List.of(), "V", PUBLIC | 0x10000, code(1, constructor(OBJECT), DONE)),
                method(TASK, "run", List.of(), "V", PUBLIC, empty)));
        DexFileFactory.writeDexFile(workspace.resolve("fixture.dex").toString(),
                new ImmutableDexFile(Opcodes.forApi(30), List.of(sample, inner, callback)));
        JadxInputs.persist(workspace, JadxInputs.readInventory(workspace).add(workspace, "fixture.dex"));
    }

    private static ImmutableMethod method(String cls, String name, List<String> args, String ret,
                                          int flags, MethodImplementation body) {
        return new ImmutableMethod(cls, name, args.stream().map(a -> new ImmutableMethodParameter(a, Set.of(), null)).toList(),
                ret, flags, Set.of(), Set.of(), body);
    }

    private static ImmutableInstruction35c constructor(String cls) {
        return new ImmutableInstruction35c(INVOKE_DIRECT, 1, 0, 0, 0, 0, 0,
                new ImmutableMethodReference(cls, "<init>", List.of(), "V"));
    }

    private static ImmutableMethodImplementation code(int registers, Instruction... instructions) {
        return new ImmutableMethodImplementation(registers, List.of(instructions), List.of(), List.of());
    }

    private static MethodImplementation dispatch() {
        var body = new MethodImplementationBuilder(2);
        var start = body.addLabel("start");
        body.addInstruction(new BuilderInstruction31t(PACKED_SWITCH, 1, body.getLabel("payload")));
        var end = body.addLabel("end");
        body.addInstruction(new BuilderInstruction11x(RETURN, 1));
        var first = body.addLabel("first");
        body.addInstruction(new BuilderInstruction11n(CONST_4, 0, 4));
        body.addInstruction(new BuilderInstruction11x(RETURN, 0));
        var second = body.addLabel("second");
        body.addInstruction(new BuilderInstruction11n(CONST_4, 0, 5));
        body.addInstruction(new BuilderInstruction11x(RETURN, 0));
        var handler = body.addLabel("handler");
        body.addInstruction(new BuilderInstruction11x(MOVE_EXCEPTION, 0));
        body.addInstruction(new BuilderInstruction11x(THROW, 0));
        body.addCatch("Ljava/lang/Exception;", start, end, handler);
        body.addLabel("payload");
        body.addInstruction(new BuilderPackedSwitchPayload(1, List.of(first, second)));
        return body.getMethodImplementation();
    }
}
