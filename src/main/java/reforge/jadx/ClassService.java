package reforge.jadx;

import java.util.*;
import java.util.regex.Pattern;
import java.io.*;
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter;
import com.android.tools.smali.dexlib2.AccessFlags;
import com.android.tools.smali.dexlib2.HiddenApiRestriction;
import static reforge.jadx.JadxModels.*;
import jadx.core.codegen.TypeGen;
import jadx.core.dex.nodes.*;

/** Bytecode inventories and disassembly, without source generation. */
final class ClassService implements JadxServices.Classes {
    private final JadxSession session;
    private final JadxNodes nodes;
    ClassService(JadxSession session, JadxNodes nodes) { this.session = session; this.nodes = nodes; }

    @Override public Page<Identity> allClasses(PageRequest page) { return page.select(session.classes().values().stream().map(JadxNodes::describe).toList()); }
    @Override public PackageTree packageTree() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        session.classes().values().forEach(c -> counts.merge(c.getPackage(), 1, Integer::sum));
        return new PackageTree(session.classes().size(), counts.size(),
                counts.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                        .map(e -> new PackageCount(e.getKey(), e.getValue())).toList());
    }
    @Override public Methods methods(String name) { return new Methods(nodes.cls(name).getMethods().stream().map(JadxNodes::describe).toList()); }
    @Override public Fields fields(String name) { return new Fields(nodes.cls(name).getFields().stream().map(JadxNodes::describe).toList()); }
    @Override public Smali smali(String name) {
        ClassNode cls = nodes.cls(name);
        String smali = cls.getDisassembledCode();
        if (smali.isEmpty()) throw new IllegalStateException("No bytecode disassembly available");
        return new Smali(JadxNodes.describe(cls), smali);
    }

    private static final Pattern METHOD_DIRECTIVE = Pattern.compile("(?m)^\\.method ([^\\r\\n]*)$|^\\.end method$");

    static String methodSmali(MethodNode method) throws IOException {
        var data = method.getParentClass().getClsData();
        if (data == null) throw new IllegalStateException("No class bytecode available");
        var info = method.getMethodInfo();
        StringWriter signature = new StringWriter();
        var writer = new BaksmaliWriter(signature);
        // Baksmali writes the name and return type verbatim on methods without an implementation.
        boolean noImplementation = method.getCodeReader() == null;
        if (noImplementation) writer.write(info.getName());
        else writer.writeSimpleName(info.getName());
        writer.write('(');
        for (var type : info.getArgumentsTypes()) writer.writeType(TypeGen.signature(type));
        writer.write(')');
        String returnType = TypeGen.signature(info.getReturnType());
        if (noImplementation) writer.write(returnType);
        else writer.writeType(returnType);

        String smali = data.getDisassembledCode();
        String descriptor = signature.toString();
        var directives = METHOD_DIRECTIVE.matcher(smali);
        int start = -1;
        String result = null;
        while (directives.find()) {
            String header = directives.group(1);
            if (header != null) {
                start = matchesDeclaration(header, descriptor) ? directives.start() : -1;
            } else if (start >= 0) {
                if (result != null) throw new IllegalStateException("Ambiguous smali declaration for " + descriptor);
                result = smali.substring(start, directives.end());
                start = -1;
            }
        }
        if (result == null) {
            String error = smali.lines().filter(l -> l.startsWith("Error generating smali code:")).findFirst()
                    .orElse("No complete .method block for " + descriptor);
            throw new IllegalStateException(error);
        }
        return result;
    }

    private static boolean matchesDeclaration(String header, String descriptor) {
        if (header.equals(descriptor)) return true;
        if (!header.endsWith(" " + descriptor)) return false;
        String flags = header.substring(0, header.length() - descriptor.length() - 1);
        return Arrays.stream(flags.split(" ")).allMatch(f ->
                AccessFlags.getAccessFlag(f) != null || HiddenApiRestriction.forName(f) != null);
    }
    @Override public List<Identity> inPackages(Set<String> packages) {
        return session.classes().values().stream()
                .filter(c -> packages.stream().anyMatch(p -> JadxNodes.inPackage(c.getClassInfo().getPackage(), p)))
                .map(JadxNodes::describe).toList();
    }
    @Override public boolean hasOriginalClass(String name) { return session.classes().containsKey(name); }
}
