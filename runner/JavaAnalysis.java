import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;

import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.*;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.ZipFile;
import java.util.regex.Pattern;

/** Analyze submitted source in memory with the Java 7 API. */
public class JavaAnalysis {
    private static final int SOURCE_BYTES = 4 * 65_536;
    private static final int OUTPUT_BYTES = 60_000;
    private static final int COMPLETIONS = 80;
    private static final int DIAGNOSTICS = 60;
    private static final int SIGNATURES = 12;
    private static final int REFERENCES = 80;
    private static final Set<String> OPERATIONS = Set.of("completion", "diagnostics", "hover", "signature", "codeaction");
    private static final Set<String> NAVIGATION = Set.of("definition", "declaration", "typeDefinition",
            "references", "documentHighlight", "documentSymbol", "judge");
    // Índice de nombres de las firmas de Java 7 del JDK aislado.
    private static volatile Map<String, List<String>> CLASS_INDEX;

    public static void main(String[] args) throws Exception {
        try (var out = new OutputStreamWriter(System.out, StandardCharsets.UTF_8);
             var navigation = new NavigationSession()) {
            if (args.length == 0) {
                serve(new BufferedInputStream(System.in), out, navigation);
            } else if (args.length == 2) {
                out.write(response(request(args[0], args[1], System.in.readNBytes(SOURCE_BYTES + 1), navigation)));
            } else {
                out.write("[]\n");
            }
        }
    }

    private static void serve(InputStream in, Writer out, NavigationSession navigation) throws Exception {
        while (true) {
            // Read only the header, then precisely the advertised UTF-8 bytes.
            var header = new StringBuilder();
            int next;
            while ((next = in.read()) != '\n') {
                if (next < ' ' || next > '~' || header.length() >= 224) return;
                header.append((char) next);
            }
            String[] fields = header.toString().split(" ", -1);
            if (fields.length != 3 && fields.length != 4) return;
            if (fields.length == 4 && !fields[0].equals("rename")) return;
            int length = integer(fields[2]);
            if (length < 0 || length > SOURCE_BYTES) return;
            byte[] bytes = in.readNBytes(length);
            if (bytes.length != length) return;
            String renameName = null;
            if (fields.length == 4) {
                try {
                    renameName = new String(HexFormat.of().parseHex(fields[3]), StandardCharsets.UTF_8);
                } catch (IllegalArgumentException ex) {
                    return;
                }
            }
            out.write(response(request(fields[0], fields[1], bytes, navigation, renameName)));
            out.flush();
        }
    }

    private static int integer(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private static Object request(String operation, String offsetText, byte[] bytes, NavigationSession navigation)
            throws Exception {
        return request(operation, offsetText, bytes, navigation, null);
    }

    private static Object request(String operation, String offsetText, byte[] bytes, NavigationSession navigation,
                                  String renameName) throws Exception {
        boolean refactoring = operation.equals("prepareRename") || operation.equals("rename");
        boolean navigates = NAVIGATION.contains(operation) || refactoring;
        if (bytes.length > SOURCE_BYTES || !navigates && !OPERATIONS.contains(operation)) return List.of();
        if (operation.equals("rename") && renameName == null || !operation.equals("rename") && renameName != null) {
            return List.of();
        }
        String source = new String(bytes, StandardCharsets.UTF_8);
        int offset = integer(offsetText);
        if (offset < 0 || offset > source.length()
                || offset < source.length() && Character.isLowSurrogate(source.charAt(offset))) return List.of();
        try {
            if (navigates) return navigation.query(operation, source, offset, renameName);
            navigation.close();
            return run(operation, new Source(source), offset);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            // javac can reject a recovered tree while it is being queried.
            navigation.close();
            if (operation.equals("prepareRename")) return row("editable", false, "reason", "El simbolo no admite renombrado seguro.");
            if (operation.equals("rename")) return row("name", renameName, "edits", List.of(), "reason", "El simbolo no admite renombrado seguro.");
            return operation.equals("signature") ? signatureHelp(List.of()) : List.of();
        }
    }

    private static Object run(String operation, Source source, int offset) throws Exception {
        var compiler = ToolProvider.getSystemJavaCompiler();
        try (var manager = compiler.getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8)) {
            if (operation.equals("completion")) {
                if (source.inLiteralOrComment(offset)) return List.of();
                return complete(compiler, manager, source, offset);
            }
            if (operation.equals("signature")) return signatureHelp(signatures(compiler, manager, source, offset));
            var analysis = new Analysis(compiler, manager, source.text, operation.equals("diagnostics"));
            if (operation.equals("diagnostics")) return analysis.diagnostics();
            if (operation.equals("codeaction")) return analysis.quickFixes(compiler, manager);
            if (analysis.unit == null) return List.of();
            Site selected = analysis.siteAt(offset);
            return selected != null && offset < selected.name.to && !analysis.ambiguousAt(selected.name)
                    ? List.of(describe(analysis, selected)) : List.of();
        }
    }

    private static final class NavigationSession implements AutoCloseable {
        private StandardJavaFileManager manager;
        private Analysis analysis;

        Object query(String operation, String source, int offset) throws Exception {
            return query(operation, source, offset, null);
        }

        Object query(String operation, String source, int offset, String renameName) throws Exception {
            if (operation.equals("judge")) {
                var compiler = ToolProvider.getSystemJavaCompiler();
                try (var freshManager = compiler.getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8)) {
                    var modern = new Analysis(compiler, freshManager, source, false, true);
                    return modern.unit == null ? List.of() : modern.judgeRestrictions();
                }
            }
            if (operation.equals("prepareRename") || operation.equals("rename")) {
                var compiler = ToolProvider.getSystemJavaCompiler();
                try (var freshManager = compiler.getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8)) {
                    var modern = new Analysis(compiler, freshManager, source, false, true);
                    if (modern.unit == null) {
                        return operation.equals("prepareRename")
                                ? row("editable", false, "reason", "El simbolo no admite renombrado seguro.")
                                : row("name", renameName, "edits", List.of(), "reason", "El simbolo no admite renombrado seguro.");
                    }
                    return operation.equals("prepareRename") ? modern.prepareRename(offset)
                            : modern.rename(offset, renameName);
                }
            }
            if (analysis == null || !analysis.source.text.equals(source)) {
                close();
                var compiler = ToolProvider.getSystemJavaCompiler();
                manager = compiler.getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8);
                analysis = new Analysis(compiler, manager, source);
            }
            if (analysis.unit == null) return List.of();
            if (operation.equals("documentSymbol")) return analysis.documentSymbols();
            Site selected = analysis.siteAt(offset);
            if (selected == null || analysis.ambiguousAt(selected.name)) return List.of();
            return switch (operation) {
                case "definition", "declaration" -> analysis.definition(selected.element);
                case "typeDefinition" -> analysis.typeDefinition(selected);
                case "references", "documentHighlight" -> analysis.references(selected.element,
                        operation.equals("documentHighlight"));
                default -> List.of();
            };
        }

        @Override public void close() throws IOException {
            analysis = null;
            if (manager != null) {
                try {
                    manager.close();
                } finally {
                    manager = null;
                }
            }
        }
    }

    private static final class Analysis {
        final Source source;
        final CompilationUnitTree unit;
        final Trees trees;
        final Types types;
        final Elements elements;
        final SourcePositions positions;
        final List<Diagnostic<? extends JavaFileObject>> messages = new ArrayList<>();
        final JavaCompiler compiler;
        final StandardJavaFileManager manager;
        final boolean modernRelease;

        Analysis(JavaCompiler compiler, StandardJavaFileManager manager, String text) throws Exception {
            this(compiler, manager, text, false, false);
        }

        Analysis(JavaCompiler compiler, StandardJavaFileManager manager, String text, boolean diagnostics) throws Exception {
            this(compiler, manager, text, diagnostics, false);
        }

        Analysis(JavaCompiler compiler, StandardJavaFileManager manager, String text, boolean diagnostics,
                 boolean modernRelease) throws Exception {
            this.compiler = compiler;
            this.manager = manager;
            this.modernRelease = modernRelease;
            source = new Source(text);
            String fileName = "solution.java";
            if (modernRelease) {
                for (int i = 0; i + 1 < source.tokens.size(); i++) {
                    if (!source.tokens.get(i).is("public")) continue;
                    int j = i + 1;
                    while (j < source.tokens.size() && Set.of("final", "abstract", "sealed", "non-sealed")
                            .contains(source.tokens.get(j).text)) j++;
                    if (j + 1 < source.tokens.size()
                            && Set.of("class", "interface", "enum", "record").contains(source.tokens.get(j).text)
                            && source.tokens.get(j + 1).kind == Kind.IDENTIFIER) {
                        fileName = source.tokens.get(j + 1).text + ".java";
                    }
                    break;
                }
            }
            var file = new SimpleJavaFileObject(URI.create("mem:///" + fileName), JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                    return text;
                }
            };
            var task = (JavacTask) compiler.getTask(Writer.nullWriter(), manager, diagnostic -> {
                if (messages.size() < DIAGNOSTICS && diagnostic.getSource() != null
                        && diagnostic.getKind() != Diagnostic.Kind.NOTE
                        && diagnostic.getKind() != Diagnostic.Kind.OTHER) messages.add(diagnostic);
            }, List.of("--release", modernRelease ? "17" : "7", "-proc:none", "-classpath", "/empty",
                    "-sourcepath", "/empty", diagnostics ? "-Xlint:unchecked,deprecation,-options" : "-Xlint:-options",
                    "-Xmaxerrs", Integer.toString(DIAGNOSTICS)),
                    null, List.of(file));
            var parsed = task.parse().iterator();
            unit = parsed.hasNext() ? parsed.next() : null;
            task.analyze();
            trees = Trees.instance(task);
            types = task.getTypes();
            elements = task.getElements();
            positions = trees.getSourcePositions();
        }

        int start(Tree tree) {
            return position(positions.getStartPosition(unit, tree));
        }

        int end(Tree tree) {
            return position(positions.getEndPosition(unit, tree));
        }

        int position(long offset) {
            return offset < 0 ? -1 : (int) Math.min(offset, source.text.length());
        }

        List<?> diagnostics() {
            var result = new LinkedHashSet<Map<String, Object>>();
            for (var message : messages) {
                int from = position(message.getStartPosition());
                if (from < 0) from = Math.max(0, position(message.getPosition()));
                int to = Math.max(from, position(message.getEndPosition()));
                // Some lexer errors report only one code unit of an astral character.
                if (from > 0 && from < source.text.length() && Character.isLowSurrogate(source.text.charAt(from))) from--;
                if (to > 0 && to < source.text.length() && Character.isLowSurrogate(source.text.charAt(to))) to++;
                String code = message.getCode();
                var diagnostic = row("from", from, "to", to, "code", code, "source", "javac",
                        "message", limitText(message.getMessage(Locale.ROOT), 900),
                        "severity", message.getKind() == Diagnostic.Kind.ERROR ? "error" : "warning");
                if ("compiler.err.premature.eof".equals(code)) diagnostic.put("context", "incomplete");
                result.add(diagnostic);
            }
            return new ArrayList<>(result);
        }

        private int[] rangeOf(Diagnostic<? extends JavaFileObject> message) {
            int from = position(message.getStartPosition());
            if (from < 0) from = Math.max(0, position(message.getPosition()));
            int to = Math.max(from, position(message.getEndPosition()));
            if (from > 0 && from < source.text.length() && Character.isLowSurrogate(source.text.charAt(from))) from--;
            if (to > 0 && to < source.text.length() && Character.isLowSurrogate(source.text.charAt(to))) to++;
            return new int[]{from, to};
        }

        List<?> quickFixes(JavaCompiler compiler, StandardJavaFileManager manager) throws Exception {
            var result = new LinkedHashSet<Map<String, Object>>();
            int validationBudget = 8;
            for (var message : messages) {
                if (message.getKind() != Diagnostic.Kind.ERROR) continue;
                try {
                    String code = message.getCode();
                    var range = rangeOf(message);
                    var diagnostic = row("from", range[0], "to", range[1], "code", code, "source", "javac",
                            "message", limitText(message.getMessage(Locale.ROOT), 900), "severity", "error");
                    if ("compiler.err.expected".equals(code)) {
                        expectedToken(message.getMessage(Locale.ROOT)).ifPresent(token -> {
                            if (token.length() == 1 && ";,.)]}:".contains(token)) {
                                result.add(action("Insertar '" + token + "'", true, diagnostic,
                                        List.of(edit(range[0], range[0], token))));
                            }
                        });
                        continue;
                    }
                    var candidates = new LinkedHashSet<Map<String, Object>>();
                    if (code != null && (code.equals("compiler.err.cant.resolve.location")
                            || code.equals("compiler.err.cant.resolve.location.args"))) {
                        unresolvedFixes(message, range, diagnostic, candidates);
                    } else if ("compiler.err.class.public.should.be.in.file".equals(code)) {
                        publicClassFixes(range, diagnostic, candidates);
                    } else if ("compiler.err.prob.found.req".equals(code)
                            && message.getMessage(Locale.ROOT).contains("unexpected return value")) {
                        returnTypeFixes(range, diagnostic, candidates);
                    } else if ("compiler.err.cant.apply.symbol".equals(code)
                            && message.getMessage(Locale.ROOT).contains("differ in length")) {
                        extraArgumentFixes(range, diagnostic, candidates);
                    }
                    for (var candidate : candidates) {
                        if (validationBudget-- <= 0) break;
                        if (validates(compiler, manager, message, candidate)) result.add(candidate);
                    }
                } catch (RuntimeException ignored) {
                    // Una recuperación de javac puede dejar árboles sin atribuir.
                }
            }
            return result.stream().limit(80).toList();
        }

        private record ErrorKey(String code, String message) {
            ErrorKey(Diagnostic<?> diagnostic) {
                this(diagnostic.getCode(), diagnostic.getMessage(Locale.ROOT));
            }
        }

        private boolean validates(JavaCompiler compiler, StandardJavaFileManager manager,
                Diagnostic<?> target, Map<String, Object> candidate) throws Exception {
            if (messages.size() >= DIAGNOSTICS) return false;
            var received = (List<?>) candidate.get("edits");
            if (received.isEmpty() || received.size() > 8) return false;
            var corrected = new StringBuilder(source.text);
            int previous = source.text.length() + 1;
            for (int i = received.size() - 1; i >= 0; i--) {
                var edit = (Map<?, ?>) received.get(i);
                int from = (Integer) edit.get("from"), to = (Integer) edit.get("to");
                if (from < 0 || from > to || from >= previous || to > previous || to > source.text.length()) return false;
                corrected.replace(from, to, (String) edit.get("insert"));
                previous = from;
            }
            var remaining = new HashMap<ErrorKey, Integer>();
            for (var diagnostic : messages) {
                if (diagnostic != target && diagnostic.getKind() == Diagnostic.Kind.ERROR) {
                    remaining.merge(new ErrorKey(diagnostic), 1, Integer::sum);
                }
            }
            var checked = new Analysis(compiler, manager, corrected.toString());
            if (checked.messages.size() >= DIAGNOSTICS) return false;
            for (var diagnostic : checked.messages) {
                if (diagnostic.getKind() != Diagnostic.Kind.ERROR) continue;
                var key = new ErrorKey(diagnostic);
                int count = remaining.getOrDefault(key, 0);
                if (count == 0) return false;
                remaining.put(key, count - 1);
            }
            return true;
        }

        private static Optional<String> expectedToken(String message) {
            var matcher = Pattern.compile("^'([^']+)'").matcher(message);
            return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
        }

        private Map<String, Object> action(String title, boolean preferred,
                Map<String, Object> diagnostic, List<Map<String, Object>> edits) {
            return row("title", title, "preferred", preferred, "diagnostic", diagnostic, "edits", edits);
        }

        private Map<String, Object> edit(int from, int to, String insert) {
            return row("from", from, "to", to, "insert", insert);
        }

        private record FoundPath(TreePath path) {
        }

        private void unresolvedFixes(Diagnostic<? extends JavaFileObject> message, int[] range,
                Map<String, Object> diagnostic, Set<Map<String, Object>> out) {
            String symbol = null;
            for (String line : message.getMessage(Locale.ROOT).split("\n")) {
                String trimmed = line.strip();
                if (trimmed.startsWith("symbol:")) symbol = trimmed.substring("symbol:".length()).strip();
            }
            if (symbol == null || range[1] > source.text.length()) return;
            String written = source.text.substring(range[0], range[1]);
            String simple = written.substring(written.lastIndexOf('.') + 1);
            if (symbol.startsWith("class ")) importFixes(simple, diagnostic, out);
            else if (symbol.startsWith("variable ")) renameFixes(simple, range, diagnostic, out, false);
            else if (symbol.startsWith("method ")) renameFixes(simple, range, diagnostic, out, true);
        }

        private void importFixes(String simple, Map<String, Object> diagnostic, Set<Map<String, Object>> out) {
            for (ImportTree statement : unit.getImports()) {
                String qualified = statement.getQualifiedIdentifier().toString();
                if (qualified.endsWith("." + simple) || qualified.endsWith(".*")) return;
            }
            int insertAt;
            var newline = source.text.contains("\r\n") ? "\r\n" : "\n";
            boolean afterPackage = false;
            if (!unit.getImports().isEmpty()) {
                insertAt = start(unit.getImports().get(0));
            } else if (unit.getPackage() != null) {
                insertAt = end(unit.getPackage());
                afterPackage = true;
            } else {
                insertAt = 0;
            }
            if (insertAt < 0 || insertAt > source.text.length()) return;
            String insertion = (afterPackage ? newline : "") ;
            int added = 0;
            for (String qualified : classIndex().getOrDefault(simple, List.of())) {
                if (qualified.startsWith("java.awt.") || qualified.startsWith("javax.swing.")
                        || qualified.startsWith("java.applet.")) continue;
                TypeElement type = elements.getTypeElement(qualified);
                if (type == null || !type.getModifiers().contains(Modifier.PUBLIC)
                        || !(type.getEnclosingElement() instanceof PackageElement)) continue;
                out.add(action("Importar " + qualified, added == 0, diagnostic,
                        List.of(edit(insertAt, insertAt, insertion + "import " + qualified + ";" + newline))));
                if (++added >= 4) return;
            }
        }

        private void renameFixes(String simple, int[] range, Map<String, Object> diagnostic,
                Set<Map<String, Object>> out, boolean method) {
            var found = new TreePath[1];
            new Scan() {
                @Override public Void visitIdentifier(IdentifierTree node, Void ignored) {
                    if (found[0] == null && !method && node.getName().contentEquals(simple)
                            && (position(positions.getEndPosition(unit, node)) == range[1]
                            || position(positions.getStartPosition(unit, node)) == range[0])) {
                        found[0] = getCurrentPath();
                    }
                    return super.visitIdentifier(node, ignored);
                }

                @Override public Void visitMemberSelect(MemberSelectTree node, Void ignored) {
                    int nameStart = range[1] - simple.length();
                    boolean atRange = end(node) == range[1]
                            || (nameStart >= range[0] && source.text.substring(nameStart, range[1]).equals(simple));
                    if (found[0] == null && method && node.getIdentifier().contentEquals(simple)
                            && atRange) {
                        found[0] = getCurrentPath();
                    }
                    return super.visitMemberSelect(node, ignored);
                }
            }.scan(unit, null);
            if (method && found[0] == null) return;
            var candidates = new TreeMap<String, Integer>();
            if (method) {
                var select = (MemberSelectTree) found[0].getLeaf();
                Element receiverElement = trees.getElement(new TreePath(found[0], select.getExpression()));
                TypeMirror receiver = receiverElement instanceof ExecutableElement executable
                        ? ((ExecutableType) executable.asType()).getReturnType()
                        : receiverElement == null ? null : receiverElement.asType();
                if (receiver == null || !(types.erasure(receiver) instanceof DeclaredType declared)
                        || !(declared.asElement() instanceof TypeElement owner)) return;
                for (Element member : elements.getAllMembers(owner)) {
                    if (member instanceof ExecutableElement executable
                            && executable.getKind() == ElementKind.METHOD) {
                        distance(candidates, executable.getSimpleName().toString(), simple);
                    }
                }
            } else {
                for (Scope scope = found[0] == null ? null : scope(found[0]); scope != null; scope = scope.getEnclosingScope()) {
                    for (Element element : scope.getLocalElements()) {
                        if (element.getKind() == ElementKind.LOCAL_VARIABLE || element.getKind() == ElementKind.PARAMETER) {
                            distance(candidates, element.getSimpleName().toString(), simple);
                        }
                    }
                }
            }
            if (!method && candidates.isEmpty()) {
                declareFixes(simple, range, diagnostic, out);
                return;
            }
            int editFrom = method ? range[1] - simple.length() : range[0];
            if (editFrom < range[0]) return;
            var ordered = candidates.entrySet().stream()
                    .sorted(Map.Entry.comparingByValue()).limit(3).toList();
            for (int i = 0; i < ordered.size(); i++) {
                var entry = ordered.get(i);
                out.add(action("Cambiar '" + simple + "' por '" + entry.getKey() + "'", i == 0, diagnostic,
                        List.of(edit(editFrom, range[1], entry.getKey()))));
            }
        }

        private void publicClassFixes(int[] range,
                Map<String, Object> diagnostic, Set<Map<String, Object>> out) {
            if (source.tokens.stream().anyMatch(token -> token.is("solution"))) return;
            for (var declaration : unit.getTypeDecls()) {
                if (!(declaration instanceof ClassTree node) || start(node) != range[0]
                        || !node.getModifiers().getFlags().contains(Modifier.PUBLIC)) continue;
                Element target = trees.getElement(new TreePath(new TreePath(unit), node));
                if (!(target instanceof TypeElement) || nameToken(node, target) == null) return;
                String name = node.getSimpleName().toString();
                var edits = new TreeMap<Integer, Map<String, Object>>();
                scanSites(site -> {
                    var symbol = site.element;
                    if (site.name.is(name) && (symbol.equals(target) || symbol.getKind() == ElementKind.CONSTRUCTOR
                            && symbol.getEnclosingElement().equals(target))) {
                        edits.put(site.name.from, edit(site.name.from, site.name.to, "solution"));
                    }
                });
                if (!edits.containsKey(nameToken(node, target).from)) return;
                out.add(action("Renombrar clase a 'solution'", true, diagnostic, new ArrayList<>(edits.values())));
                return;
            }
        }

        private void returnTypeFixes(int[] range, Map<String, Object> diagnostic, Set<Map<String, Object>> out) {
            var found = new TreePath[1];
            new Scan() {
                @Override public Void visitReturn(ReturnTree node, Void ignored) {
                    if (found[0] == null && node.getExpression() != null
                            && range[0] >= start(node) && range[1] <= end(node)) {
                        found[0] = getCurrentPath();
                    }
                    return super.visitReturn(node, ignored);
                }
            }.scan(unit, null);
            if (found[0] == null) return;
            TreePath methodPath = found[0];
            while (methodPath != null && !(methodPath.getLeaf() instanceof MethodTree)) {
                methodPath = methodPath.getParentPath();
            }
            if (methodPath == null) return;
            var method = (MethodTree) methodPath.getLeaf();
            if (method.getReturnType() == null || !method.getReturnType().toString().equals("void")
                    || method.getModifiers().getAnnotations().stream()
                             .anyMatch(a -> a.getAnnotationType().toString().endsWith("Override"))) return;
            if (!(trees.getElement(methodPath) instanceof ExecutableElement signature)
                    || !(signature.getEnclosingElement() instanceof TypeElement owner)
                    || !inheritedMethods(owner, signature.getSimpleName()).isEmpty()) return;
            var returns = new int[1];
            var typed = new boolean[1];
            new Scan() {
                @Override public Void visitReturn(ReturnTree node, Void ignored) {
                    for (TreePath path = getCurrentPath(); path != null; path = path.getParentPath()) {
                        if (path.getLeaf() == method) {
                            returns[0]++;
                            if (node.getExpression() != null) typed[0] = true;
                            break;
                        }
                    }
                    return super.visitReturn(node, ignored);
                }
            }.scan(unit, null);
            var leaf = (ReturnTree) found[0].getLeaf();
            if (returns[0] != 1 || !typed[0]) return;
            String type = inferredType(new TreePath(found[0], leaf.getExpression()));
            if (type == null) return;
            int from = position(positions.getStartPosition(unit, method.getReturnType()));
            if (from < 0) return;
            out.add(action("Cambiar el tipo de retorno a " + type, true, diagnostic,
                    List.of(edit(from, from + 4, type))));
        }

        private List<ExecutableElement> inheritedMethods(TypeElement owner, Name name) {
            var methods = new ArrayList<ExecutableElement>();
            for (var parent : types.directSupertypes(owner.asType())) {
                if (!(types.asElement(parent) instanceof TypeElement type)) continue;
                for (Element member : elements.getAllMembers(type)) {
                    if (member instanceof ExecutableElement method && member.getKind() == ElementKind.METHOD
                            && method.getSimpleName().contentEquals(name)) methods.add(method);
                }
            }
            return methods;
        }

        private void extraArgumentFixes(int[] range,
                Map<String, Object> diagnostic, Set<Map<String, Object>> out) {
            String name = source.text.substring(range[0], range[1]);
            var methods = new ArrayList<TreePath>();
            var calls = new ArrayList<TreePath>();
            new Scan() {
                @Override public Void visitMethod(MethodTree node, Void ignored) {
                    if (node.getName().contentEquals(name)) methods.add(getCurrentPath());
                    return super.visitMethod(node, ignored);
                }

                @Override public Void visitMethodInvocation(MethodInvocationTree node, Void ignored) {
                    String called = node.getMethodSelect() instanceof IdentifierTree identifier
                            ? identifier.getName().toString()
                            : node.getMethodSelect() instanceof MemberSelectTree select
                            ? select.getIdentifier().toString() : "";
                    if (called.equals(name) && start(node) <= range[0] && end(node) >= range[1]) {
                        calls.add(getCurrentPath());
                    }
                    return super.visitMethodInvocation(node, ignored);
                }
            }.scan(unit, null);
            if (methods.size() != 1 || calls.size() != 1) return;
            var method = (MethodTree) methods.get(0).getLeaf();
            var call = (MethodInvocationTree) calls.get(0).getLeaf();
            var callScope = scope(calls.get(0));
            if (!(call.getMethodSelect() instanceof IdentifierTree)
                    || !(trees.getElement(methods.get(0)) instanceof ExecutableElement signature)
                    || signature.isVarArgs()
                    || !(signature.getEnclosingElement() instanceof TypeElement owner)
                    || !inheritedMethods(owner, signature.getSimpleName()).isEmpty()
                    || callScope == null || !owner.equals(callScope.getEnclosingClass())) return;
            var parameters = method.getParameters();
            if (call.getArguments().size() <= parameters.size()) return;
            for (var argument : call.getArguments().subList(parameters.size(), call.getArguments().size())) {
                ExpressionTree expression = argument;
                while (expression instanceof ParenthesizedTree group) expression = group.getExpression();
                if (!(expression instanceof LiteralTree)) return;
            }
            for (int i = 0; i < parameters.size(); i++) {
                var actual = trees.getTypeMirror(new TreePath(calls.get(0), call.getArguments().get(i)));
                var formal = trees.getTypeMirror(new TreePath(methods.get(0), parameters.get(i).getType()));
                if (actual == null || formal == null || actual.getKind() == TypeKind.ERROR
                        || !types.isAssignable(actual, formal)) return;
            }
            var last = call.getArguments().get(call.getArguments().size() - 1);
            int from = parameters.isEmpty() ? start(call.getArguments().get(0))
                    : end(call.getArguments().get(parameters.size() - 1));
            int to = end(last);
            if (from < 0 || to < from || to > source.text.length()) return;
            String removed = source.text.substring(from, to);
            if (removed.contains("/*") || removed.contains("//")) return;
            out.add(action("Eliminar argumentos sobrantes", true, diagnostic, List.of(edit(from, to, ""))));
        }

        private String inferredType(TreePath path) {
            Tree leaf = path.getLeaf();
            if (leaf instanceof LiteralTree literal) {
                return switch (literal.getKind()) {
                    case INT_LITERAL -> "int";
                    case LONG_LITERAL -> "long";
                    case FLOAT_LITERAL -> "float";
                    case DOUBLE_LITERAL -> "double";
                    case BOOLEAN_LITERAL -> "boolean";
                    case CHAR_LITERAL -> "char";
                    case STRING_LITERAL -> "java.lang.String";
                    default -> null;
                };
            }
            if (leaf instanceof ParenthesizedTree parenthesized) {
                return inferredType(new TreePath(path, parenthesized.getExpression()));
            }
            Element element = trees.getElement(path);
            if (element instanceof VariableElement) return element.asType().toString();
            if (element instanceof ExecutableElement executable) {
                return ((ExecutableType) executable.asType()).getReturnType().toString();
            }
            TypeMirror mirror = trees.getTypeMirror(path);
            return mirror == null || mirror.getKind() == TypeKind.ERROR || mirror.getKind() == TypeKind.VOID
                    ? null : mirror.toString();
        }

        private void declareFixes(String simple, int[] range, Map<String, Object> diagnostic,
                Set<Map<String, Object>> out) {
            var found = new TreePath[1];
            new Scan() {
                @Override public Void visitAssignment(AssignmentTree node, Void ignored) {
                    if (found[0] == null && node.getVariable() instanceof IdentifierTree identifier
                            && identifier.getName().contentEquals(simple)
                            && range[0] >= start(node) && range[1] <= end(node)) {
                        found[0] = getCurrentPath();
                    }
                    return super.visitAssignment(node, ignored);
                }
            }.scan(unit, null);
            if (found[0] == null) return;
            var statement = found[0].getParentPath();
            if (!(statement.getLeaf() instanceof ExpressionStatementTree)
                    || !(statement.getParentPath().getLeaf() instanceof BlockTree)) return;
            var assignment = (AssignmentTree) found[0].getLeaf();
            var type = trees.getTypeMirror(new TreePath(found[0], assignment.getExpression()));
            if (type == null || type.getKind() == TypeKind.ERROR || type.getKind() == TypeKind.VOID
                    || type.getKind() == TypeKind.NULL) return;
            out.add(action("Declarar variable '" + simple + "' de tipo " + type, true, diagnostic,
                    List.of(edit(range[0], range[0], type + " "))));
        }

        private static void distance(Map<String, Integer> candidates, String name, String written) {
            if (name.equals(written)) return;
            int value = levenshtein(name, written);
            boolean similar = value <= 2 || (written.length() >= 3 && name.startsWith(written))
                    || (name.length() >= 3 && written.startsWith(name));
            if (similar) candidates.merge(name, value, Math::min);
        }

        private static int levenshtein(String a, String b) {
            var previous = new int[b.length() + 1];
            for (int j = 0; j <= b.length(); j++) previous[j] = j;
            for (int i = 1; i <= a.length(); i++) {
                int corner = previous[0];
                previous[0] = i;
                for (int j = 1; j <= b.length(); j++) {
                    int replace = previous[j];
                    previous[j] = Math.min(previous[j] + 1,
                            Math.min(previous[j - 1] + 1, corner + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1)));
                    corner = replace;
                }
            }
            return previous[b.length()];
        }

        Scope scope(TreePath path) {
            try {
                return trees.getScope(path);
            } catch (IllegalArgumentException ex) {
                // Parser recovery may keep a tree whose path was not attributed.
                return null;
            }
        }

        Site siteAt(int offset) {
            Token token = source.identifierAt(offset);
            if (token == null) return null;
            var matches = new ArrayList<Site>();
            scanSites(site -> {
                if (site.name.from == token.from && site.name.to == token.to
                        && accessibleReference(site.path, site.element)) matches.add(site);
            });
            return matches.stream().filter(site -> site.element.getKind() == ElementKind.CONSTRUCTOR)
                    .findFirst().orElseGet(() -> matches.isEmpty() ? null : matches.get(0));
        }

        boolean ambiguousAt(Token token) {
            return messages.stream().anyMatch(diagnostic -> diagnostic.getCode().equals("compiler.err.ref.ambiguous")
                    && diagnostic.getStartPosition() < token.to
                    && token.from < Math.max(diagnostic.getStartPosition() + 1, diagnostic.getEndPosition()));
        }

        List<?> definition(Element element) {
            TreePath path = trees.getPath(element);
            if (path == null || path.getCompilationUnit() != unit) return List.of();
            if (element.getKind() == ElementKind.CONSTRUCTOR && end(path.getLeaf()) < 0
                    && elements.getOrigin(element) == Elements.Origin.MANDATED) {
                return definition(element.getEnclosingElement());
            }
            Token name = nameToken(path.getLeaf(), element);
            return name == null ? List.of() : List.of(range(name));
        }

        List<?> typeDefinition(Site site) {
            TypeMirror type = trees.getTypeMirror(site.path);
            if (site.element.getKind() == ElementKind.CONSTRUCTOR) {
                type = site.element.getEnclosingElement().asType();
            } else if (type instanceof ExecutableType method) {
                type = method.getReturnType();
            }
            while (type instanceof ArrayType array) type = array.getComponentType();
            return type == null || type.getKind() == TypeKind.ERROR || types.asElement(type) == null
                    ? List.of() : definition(types.asElement(type));
        }

        List<?> references(Element element, boolean highlight) {
            var ranges = new TreeMap<Integer, Map<String, Object>>();
            scanSites(site -> {
                if (element.equals(site.element) && ranges.size() <= REFERENCES
                        && !ambiguousAt(site.name) && accessibleReference(site.path, element)) {
                    var item = range(site.name);
                    if (highlight) item.put("kind", "text");
                    ranges.putIfAbsent(site.name.from, item);
                }
            });
            return ranges.size() > REFERENCES ? List.of() : new ArrayList<>(ranges.values());
        }

        private record RenamePlan(Element element, Site site, String kind, String reason, List<Token> tokens) {}

        private String renameFailure;
        private boolean renameOverLimit;

        private boolean hasErrors() {
            return messages.stream().anyMatch(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR);
        }

        private static String renameKind(Element element) {
            return switch (element.getKind()) {
                case PARAMETER -> "parameter";
                case FIELD, ENUM_CONSTANT -> element.getKind() == ElementKind.ENUM_CONSTANT ? "enumConstant" : "field";
                case LOCAL_VARIABLE, RESOURCE_VARIABLE, BINDING_VARIABLE -> "variable";
                case METHOD -> "method";
                case CONSTRUCTOR -> "constructor";
                case CLASS, INTERFACE, ENUM, ANNOTATION_TYPE, RECORD -> "class";
                case TYPE_PARAMETER -> "typeParameter";
                default -> "unknown";
            };
        }

        private static boolean validJavaName(String name) {
            if (name == null || name.isEmpty() || name.codePoints().limit(65).count() > 64) return false;
            int first = name.codePointAt(0);
            if (!Character.isJavaIdentifierStart(first) || first == '_' || first == '$') return false;
            if (!name.codePoints().allMatch(Character::isJavaIdentifierPart)) return false;
            return !Set.of("abstract", "assert", "boolean", "break", "byte", "case", "catch", "char",
                    "class", "const", "continue", "default", "do", "double", "else", "enum", "exports",
                    "extends", "final", "finally", "float", "for", "goto", "if", "implements", "import",
                    "instanceof", "int", "interface", "long", "module", "native", "new", "open", "package",
                    "permits", "private", "protected", "public", "record", "requires", "return", "sealed",
                    "short", "static", "strictfp", "super", "switch", "synchronized", "this", "throw",
                    "throws", "to", "transient", "transitive", "try", "var", "void", "volatile", "while",
                    "with", "yield", "true", "false", "null", "_").contains(name);
        }

        private Map<String, Object> rejection(String name, List<?> edits, String reason) {
            return row("name", name, "edits", edits, "reason", reason);
        }

        private Site renameSiteAt(int offset) {
            Token token = source.identifierAt(offset);
            if (token == null) return null;
            var matches = new ArrayList<Site>();
            scanSites(site -> {
                if (site.name.from == token.from && site.name.to == token.to
                        && accessibleReference(site.path, site.element)) matches.add(site);
            });
            return matches.stream()
                    .filter(site -> site.element instanceof TypeElement type
                            && type.getSimpleName().contentEquals(token.text))
                    .findFirst().orElseGet(() -> siteAt(offset));
        }

        Object prepareRename(int offset) {
            Site selected = renameSiteAt(offset);
            if (selected == null) {
                return row("editable", false, "reason", "Coloca el cursor sobre un simbolo del documento.");
            }
            RenamePlan plan = renamePlan(selected);
            var result = row("name", selected.name.text, "from", selected.name.from,
                    "to", selected.name.to, "kind", renameKind(selected.element),
                    "editable", plan.reason() == null);
            if (plan.reason() != null) result.put("reason", plan.reason());
            return result;
        }

        Object rename(int offset, String newName) {
            if (!validJavaName(newName)) {
                return rejection(newName, List.of(), "El nombre no es un identificador Java valido.");
            }
            Site selected = renameSiteAt(offset);
            if (selected == null) return rejection(newName, List.of(), "Coloca el cursor sobre un simbolo del documento.");
            RenamePlan plan = renamePlan(selected);
            if (plan.reason() != null) return rejection(newName, List.of(), plan.reason());
            if (plan.tokens() == null) {
                return rejection(newName, List.of(), "No se pueden acreditar todas las referencias dentro del limite.");
            }
            String oldName = symbolName(selected.element);
            if (newName.equals(oldName)) {
                return rejection(newName, List.of(), "El nuevo nombre coincide con el actual.");
            }
            StringBuilder candidateText = new StringBuilder();
            int cursor = 0;
            var candidateExpected = new ArrayList<int[]>();
            Token declaration = plan.tokens().stream()
                    .filter(token -> token.from == plan.site().name.from && token.to == plan.site().name.to
                            ? plan.site().element.equals(selected.element) : false)
                    .findFirst().orElse(plan.tokens().stream()
                            .filter(token -> {
                                TreePath path = trees.getPath(selected.element);
                                Token declared = path == null ? null : nameToken(path.getLeaf(), selected.element);
                                return declared != null && token.from == declared.from && token.to == declared.to;
                            }).findFirst().orElse(null));
            if (declaration == null) {
                return rejection(newName, List.of(), "No se puede acreditar todas las referencias.");
            }
            int shift = 0;
            int candidateDeclaration = -1;
            for (Token token : plan.tokens()) {
                candidateText.append(source.text, cursor, token.from).append(newName);
                int from = token.from + shift;
                candidateExpected.add(new int[]{from, from + newName.length()});
                if (token == declaration) candidateDeclaration = from;
                shift += newName.length() - (token.to - token.from);
                cursor = token.to;
            }
            candidateText.append(source.text.substring(cursor));
            Analysis candidate;
            try {
                candidate = new Analysis(compiler, manager, candidateText.toString(), false, true);
            } catch (Exception ex) {
                return rejection(newName, List.of(), "No se puede acreditar todas las referencias.");
            }
            if (candidate.unit == null || candidate.hasErrors()) {
                return rejection(newName, List.of(), "El renombrado no se puede acreditar sin producir errores.");
            }
            Site candidateSite = candidate.renameSiteAt(candidateDeclaration);
            if (candidateSite == null) {
                return rejection(newName, List.of(), "El renombrado no se puede acreditar sin ambigüedad.");
            }
            RenamePlan candidatePlan = candidate.renamePlan(candidateSite);
            if (candidatePlan.reason() != null || candidatePlan.tokens() == null) {
                return rejection(newName, List.of(), "El nuevo nombre introduce una colision o captura.");
            }
            var actual = candidatePlan.tokens().stream().map(token -> new int[]{token.from, token.to}).toList();
            if (actual.size() != candidateExpected.size() || actual.stream().anyMatch(range ->
                    candidateExpected.stream().noneMatch(other -> other[0] == range[0] && other[1] == range[1]))) {
                return rejection(newName, List.of(), "El nuevo nombre introduce una colision o captura.");
            }
            var edits = plan.tokens().stream().map(token -> row("from", token.from, "to", token.to, "insert", newName)).toList();
            return row("name", newName, "edits", edits);
        }

        private RenamePlan renamePlan(Site selected) {
            Element element = selected.element;
            String kind = renameKind(element);
            String unsupported = "Este simbolo no admite un renombrado seguro.";
            if (element.getKind() == ElementKind.CONSTRUCTOR) {
                return new RenamePlan(element, selected, kind, "Renombra la clase para cambiar sus constructores.", null);
            }
            if (kind.equals("unknown") || !selected.name.is(symbolName(element))) {
                return new RenamePlan(element, selected, kind, unsupported, null);
            }
            for (Element owner = element.getEnclosingElement(); owner != null; owner = owner.getEnclosingElement()) {
                if (owner instanceof TypeElement type && type.getKind() == ElementKind.RECORD) {
                    return new RenamePlan(element, selected, kind, "Los componentes de un record no admiten renombrado seguro.", null);
                }
            }
            if (element instanceof TypeElement type && type.getKind() == ElementKind.RECORD) {
                return new RenamePlan(element, selected, kind, "Este tipo no admite renombrado seguro.", null);
            }
            TreePath declarationPath = trees.getPath(element);
            if (declarationPath == null || declarationPath.getCompilationUnit() != unit) {
                return new RenamePlan(element, selected, kind, "El simbolo esta declarado fuera de este documento.", null);
            }
            if (nameToken(declarationPath.getLeaf(), element) == null) {
                return new RenamePlan(element, selected, kind, unsupported, null);
            }
            if (ambiguousAt(selected.name) || hasErrors()) {
                return new RenamePlan(element, selected, kind,
                        ambiguousAt(selected.name) ? "El uso es ambiguo." : "Completa o corrige el codigo antes de renombrar.", null);
            }
            List<Token> tokens = renameTokens(element);
            if (tokens == null && renameOverLimit) {
                return new RenamePlan(element, selected, kind, null, null);
            }
            if (tokens == null || tokens.isEmpty()) {
                return new RenamePlan(element, selected, kind,
                        renameFailure != null ? renameFailure
                                : "No se pueden acreditar todas las referencias dentro del limite.", null);
            }
            return new RenamePlan(element, selected, kind, null, tokens);
        }

        private List<Token> renameTokens(Element target) {
            renameFailure = null;
            renameOverLimit = false;
            var group = equivalentElements(target);
            if (group == null) {
                renameFailure = "Este metodo forma parte de una jerarquia con declaraciones fuera del documento.";
                return null;
            }
            var ranges = new TreeMap<Integer, Token>();
            scanSites(site -> {
                if (!group.contains(site.element) || ambiguousAt(site.name)
                        || !site.name.is(symbolName(site.element))
                        || !accessibleReference(site.path, site.element)) return;
                ranges.putIfAbsent(site.name.from, site.name);
            });
            if (ranges.size() > REFERENCES) {
                renameFailure = "No se pueden acreditar todas las referencias dentro del limite.";
                renameOverLimit = true;
                return null;
            }
            for (Element element : group) {
                TreePath path = trees.getPath(element);
                if (path == null || path.getCompilationUnit() != unit) {
                    renameFailure = "Este metodo forma parte de una jerarquia con declaraciones fuera del documento.";
                    return null;
                }
                Token declared = nameToken(path.getLeaf(), element);
                if (declared == null || !ranges.containsKey(declared.from)) {
                    renameFailure = "No se puede acreditar todas las referencias.";
                    return null;
                }
            }
            return new ArrayList<>(ranges.values());
        }

        private Set<Element> equivalentElements(Element target) {
            var group = new LinkedHashSet<Element>();
            group.add(target);
            if (target.getKind() == ElementKind.METHOD && target instanceof ExecutableElement method) {
                var methods = new LinkedHashSet<Element>();
                scanSites(site -> {
                    if (site.element.getKind() == ElementKind.METHOD) methods.add(site.element);
                });
                methods.add(target);
                var pending = new ArrayDeque<Element>(group);
                while (!pending.isEmpty()) {
                    Element current = pending.pop();
                    for (Element other : methods) {
                        if (group.contains(other) || !(current instanceof ExecutableElement a
                                && other instanceof ExecutableElement b)) continue;
                        boolean related = a.getEnclosingElement() instanceof TypeElement ownerA
                                && elements.overrides(a, b, ownerA)
                                || b.getEnclosingElement() instanceof TypeElement ownerB
                                && elements.overrides(b, a, ownerB);
                        if (related && group.add(other)) pending.push(other);
                    }
                }
                for (Element member : group) {
                    if (!(member instanceof ExecutableElement executable)
                            || executable.getModifiers().contains(Modifier.PRIVATE)) continue;
                    if (executable.getEnclosingElement() instanceof TypeElement owner
                            && overridesExternal(executable, owner, group)) return null;
                }
            } else if (target instanceof TypeElement type) {
                scanSites(site -> {
                    if (site.element.getKind() == ElementKind.CONSTRUCTOR
                            && type.equals(site.element.getEnclosingElement())) group.add(site.element);
                });
            }
            return group;
        }

        private boolean overridesExternal(ExecutableElement method, TypeElement owner, Set<Element> group) {
            var pending = new ArrayDeque<TypeMirror>();
            var seen = new HashSet<Element>();
            pending.addAll(types.directSupertypes(owner.asType()));
            while (!pending.isEmpty()) {
                TypeMirror supertype = pending.pop();
                if (!(types.erasure(supertype) instanceof DeclaredType declared)
                        || !(declared.asElement() instanceof TypeElement supertypeElement)
                        || !seen.add(supertypeElement)) continue;
                for (Element member : supertypeElement.getEnclosedElements()) {
                    if (member instanceof ExecutableElement inherited
                            && !group.contains(inherited)
                            && member.getKind() == ElementKind.METHOD
                            && elements.overrides(method, inherited, owner)) return true;
                }
                pending.addAll(types.directSupertypes(declared));
            }
            return false;
        }

        private static String enclosingTypeName(Element element) {
            for (Element owner = element instanceof TypeElement ? element : element.getEnclosingElement();
                 owner != null; owner = owner.getEnclosingElement()) {
                if (owner instanceof TypeElement type) return type.getQualifiedName().toString();
            }
            return "";
        }

        private static boolean pureTypeContext(Site site) {
            TreePath path = site.path;
            while (path.getParentPath() != null) {
                TreePath parent = path.getParentPath();
                Tree leaf = parent.getLeaf();
                if (leaf instanceof VariableTree variable && variable.getType() == path.getLeaf()) return true;
                if (leaf instanceof MethodTree method && method.getReturnType() == path.getLeaf()) return true;
                path = parent;
            }
            return false;
        }

        private static boolean validMainSignature(ExecutableElement method) {
            if (!method.getModifiers().contains(Modifier.PUBLIC)
                    || !method.getModifiers().contains(Modifier.STATIC)
                    || method.getReturnType().getKind() != TypeKind.VOID
                    || method.getParameters().size() != 1) return false;
            var parameter = method.getParameters().get(0);
            return parameter.asType() instanceof ArrayType array
                    && array.getComponentType().getKind() == TypeKind.DECLARED
                    && array.getComponentType().toString().equals("java.lang.String");
        }

        List<?> judgeRestrictions() {
            if (unit == null || hasErrors()) return List.of();
            var allSites = new ArrayList<Site>();
            scanSites(allSites::add);
            var findings = new TreeMap<String, Map<String, Object>>();
            java.util.function.BiConsumer<Token, String[]> add = (token, data) -> findings.putIfAbsent(
                    token.from + "|" + data[0], row("from", token.from, "to", token.to,
                            "severity", "error", "source", "aceptaelreto", "profile", "aceptaelreto-public-v1",
                            "rule", data[0], "category", "incompatible", "url", data[1], "message", data[2]));
            String faqRestrictions = "https://aceptaelreto.com/doc/faq.php#restricciones";
            String faqLibraries = "https://aceptaelreto.com/doc/faq.php#bibliotecas";
            var fileTypes = Set.of("java.io.File", "java.io.FileInputStream", "java.io.FileOutputStream",
                    "java.io.RandomAccessFile");
            var networkTypes = Set.of("java.net.Socket", "java.net.ServerSocket", "java.net.DatagramSocket",
                    "java.net.DatagramPacket");
            for (Site site : allSites) {
                Element element = site.element;
                String enclosing = enclosingTypeName(element);
                String simple = symbolName(element);
                boolean pure = pureTypeContext(site);
                boolean inImport = false;
                boolean delegation = site.name.is("this") || site.name.is("super");
                for (TreePath parent = site.path.getParentPath(); parent != null; parent = parent.getParentPath()) {
                    if (parent.getLeaf() instanceof ImportTree) { inImport = true; break; }
                }
                if (inImport || delegation) continue;
                boolean streamFd = element.getKind() == ElementKind.METHOD && simple.equals("getFD")
                        && Set.of("java.io.FileInputStream", "java.io.FileOutputStream").contains(enclosing);
                if (enclosing.equals("java.awt") || enclosing.startsWith("java.awt.")
                        || enclosing.equals("javax.swing") || enclosing.startsWith("javax.swing.")) {
                    add.accept(site.name, new String[]{"JUDGE-JAVA-GUI", faqLibraries,
                            "java.awt y javax.swing no estan permitidos por el juez (sin interfaz grafica)."});
                }
                if (enclosing.equals("java.lang.Thread")) {
                    add.accept(site.name, new String[]{"JUDGE-JAVA-THREAD", faqLibraries,
                            "java.lang.Thread y las hebras no estan permitidos por el juez."});
                }
                if (!pure && element.getKind() == ElementKind.CONSTRUCTOR && fileTypes.contains(enclosing)) {
                    add.accept(site.name, new String[]{"JUDGE-JAVA-FILE", faqRestrictions,
                            "El acceso a ficheros esta prohibido por el juez; usa la entrada y salida estandar."});
                }
                if (!pure && !streamFd && element.getKind() == ElementKind.METHOD
                        && (fileTypes.contains(enclosing) || enclosing.startsWith("java.nio.file."))) {
                    add.accept(site.name, new String[]{"JUDGE-JAVA-FILE", faqRestrictions,
                            "El acceso a ficheros esta prohibido por el juez; usa la entrada y salida estandar."});
                }
                if (!pure && element.getKind() == ElementKind.CONSTRUCTOR && networkTypes.contains(enclosing)) {
                    add.accept(site.name, new String[]{"JUDGE-JAVA-NETWORK", faqRestrictions,
                            "El acceso a la red esta prohibido por el juez."});
                }
                if (!pure && element.getKind() == ElementKind.METHOD
                        && ((enclosing.equals("java.net.URL") && (simple.equals("openConnection") || simple.equals("openStream")))
                        || (enclosing.equals("java.net.URLConnection")
                            && Set.of("connect", "getInputStream", "getOutputStream").contains(simple))
                        || (enclosing.equals("java.net.InetAddress")
                            && (simple.startsWith("getBy") || simple.equals("getLocalHost"))))) {
                    add.accept(site.name, new String[]{"JUDGE-JAVA-NETWORK", faqRestrictions,
                            "El acceso a la red esta prohibido por el juez."});
                }
                if (!pure && (enclosing.equals("java.lang.ProcessBuilder") || enclosing.equals("java.lang.Process")
                        || enclosing.equals("java.lang.Runtime") && simple.equals("exec"))) {
                    add.accept(site.name, new String[]{"JUDGE-JAVA-PROCESS", faqRestrictions,
                            "Ejecutar otros procesos esta prohibido por el juez."});
                }
                if (!pure && element.getKind() == ElementKind.METHOD && simple.equals("getFD")
                        && Set.of("java.io.FileInputStream", "java.io.FileOutputStream").contains(enclosing)) {
                    add.accept(site.name, new String[]{"JUDGE-JAVA-STREAM-FD", faqRestrictions,
                            "No uses los descriptores de fichero asociados a System.in y System.out."});
                }
            }
            boolean hasValidEntry = false;
            var invalidClassSites = new ArrayList<Site>();
            var invalidMainSites = new ArrayList<Site>();
            var classSites = allSites.stream()
                    .filter(site -> site.path.getLeaf() instanceof ClassTree && site.element instanceof TypeElement)
                    .toList();
            for (Site classSite : classSites) {
                var type = (TypeElement) classSite.element;
                var mains = type.getEnclosedElements().stream()
                        .filter(member -> member.getKind() == ElementKind.METHOD && member.getSimpleName().contentEquals("main"))
                        .filter(ExecutableElement.class::isInstance).map(ExecutableElement.class::cast).toList();
                var valid = mains.stream().filter(JavaAnalysis.Analysis::validMainSignature).toList();
                boolean ascii = type.getQualifiedName().codePoints().allMatch(cp -> cp < 128);
                if (!valid.isEmpty() && type.getModifiers().contains(Modifier.PUBLIC) && ascii) {
                    hasValidEntry = true;
                } else if (!valid.isEmpty()) {
                    invalidClassSites.add(classSite);
                } else {
                    for (ExecutableElement main : mains) {
                        allSites.stream()
                                .filter(site -> site.element.equals(main)
                                        && site.path.getLeaf() instanceof MethodTree)
                                .findFirst().ifPresent(invalidMainSites::add);
                    }
                }
            }
            if (!hasValidEntry) {
                String[] entryData = {"JUDGE-JAVA-ENTRY", "https://aceptaelreto.com/doc/verdicts.php#CE",
                        "La clase de entrada debe ser publica, sin tildes, con main publico, estatico y String[]."};
                if (!invalidClassSites.isEmpty()) invalidClassSites.forEach(site -> add.accept(site.name, entryData));
                else if (!invalidMainSites.isEmpty()) invalidMainSites.forEach(site -> add.accept(site.name, entryData));
                else if (!classSites.isEmpty()) add.accept(classSites.get(0).name, entryData);
                else if (!allSites.isEmpty()) add.accept(allSites.get(0).name, entryData);
            }
            if (findings.size() > REFERENCES) return List.of();
            return new ArrayList<>(findings.values());
        }

        List<?> documentSymbols() {
            var result = new ArrayList<Map<String, Object>>();
            var parents = new IdentityHashMap<Tree, Integer>();
            scanSites(site -> {
                var leaf = site.path.getLeaf();
                if (result.size() >= REFERENCES || !(leaf instanceof ClassTree
                        || leaf instanceof MethodTree || leaf instanceof VariableTree)) return;
                int kind = switch (site.element.getKind()) {
                    case CLASS -> 5;
                    case INTERFACE, ANNOTATION_TYPE -> 11;
                    case ENUM -> 10;
                    case ENUM_CONSTANT -> 22;
                    case METHOD -> 6;
                    case CONSTRUCTOR -> 9;
                    case FIELD -> 8;
                    default -> 0;
                };
                int from = start(leaf), to = end(leaf);
                if (kind == 0 || from < 0 || from > site.name.from || to < site.name.to) return;
                var item = range(site.name);
                item.put("start", from);
                item.put("end", to);
                item.put("name", symbolName(site.element));
                item.put("kind", kind);
                for (var path = site.path.getParentPath(); path != null; path = path.getParentPath()) {
                    Integer parent = parents.get(path.getLeaf());
                    if (parent == null) continue;
                    item.put("parent", parent);
                    break;
                }
                parents.put(leaf, site.name.from);
                result.add(item);
            });
            return result;
        }

        void scanSites(java.util.function.Consumer<Site> collect) {
            new Scan() {
                @Override public Void scan(Tree tree, Void ignored) {
                    if (tree != null && switch (tree.getKind()) {
                        case IDENTIFIER, MEMBER_SELECT, MEMBER_REFERENCE, NEW_CLASS, CLASS, ENUM, INTERFACE,
                                ANNOTATION_TYPE, METHOD, VARIABLE, TYPE_PARAMETER -> true;
                        default -> false;
                    }) {
                        TreePath path = new TreePath(getCurrentPath(), tree);
                        Element element = trees.getElement(path);
                        if (isSymbol(element)) {
                            Token token = nameToken(tree, element);
                            if (token != null) collect.accept(new Site(path, element, token));
                        }
                    }
                    return super.scan(tree, ignored);
                }
            }.scan(unit, null);
        }

        boolean accessibleReference(TreePath path, Element element) {
            Tree tree = path.getLeaf();
            if (tree instanceof ClassTree || tree instanceof MethodTree || tree instanceof VariableTree
                    || tree instanceof TypeParameterTree) return true;
            Scope scope = scope(path);
            if (scope == null) return false;
            if (element instanceof TypeElement type) return trees.isAccessible(scope, type);
            Tree qualifier = null;
            if (tree instanceof MemberSelectTree select) qualifier = select.getExpression();
            if (tree instanceof MemberReferenceTree reference) qualifier = reference.getQualifierExpression();
            if (tree instanceof NewClassTree constructor) qualifier = constructor.getIdentifier();
            if (qualifier != null) {
                var receiver = new TreePath(path, qualifier);
                TypeMirror actual = trees.getTypeMirror(receiver);
                if (actual instanceof ArrayType) return true;
                if (actual == null) return false;
                TypeMirror erased = types.erasure(actual);
                return erased instanceof DeclaredType type && trees.isAccessible(scope, element, type);
            }
            if (element.getEnclosingElement() instanceof TypeElement owner) {
                TypeElement current = scope.getEnclosingClass();
                TypeMirror receiver = current != null && types.isSubtype(types.erasure(current.asType()),
                        types.erasure(owner.asType())) ? current.asType() : owner.asType();
                return trees.isAccessible(scope, element, (DeclaredType) receiver);
            }
            return true;
        }

        Token nameToken(Tree tree, Element element) {
            int from = start(tree);
            int to = end(tree);
            if (from < 0 || to < from) return null;
            String name = symbolName(element);
            if (tree instanceof IdentifierTree || tree instanceof MemberSelectTree
                    || tree instanceof MemberReferenceTree) {
                Token token = source.before(to);
                boolean delegation = element.getKind() == ElementKind.CONSTRUCTOR && token != null
                        && (token.is("this") || token.is("super"));
                return token != null && token.from >= from && (token.is(name) || delegation) ? token : null;
            }
            if (tree instanceof NewClassTree constructor) {
                Tree identifier = constructor.getIdentifier();
                if (identifier instanceof ParameterizedTypeTree parameterized) identifier = parameterized.getType();
                return nameToken(identifier, element);
            }
            if (tree instanceof VariableTree variable) {
                if (element.getKind() == ElementKind.ENUM_CONSTANT) {
                    for (int i = source.atOrAfter(from); i < source.tokens.size(); i++) {
                        Token token = source.tokens.get(i);
                        if (token.from >= to) break;
                        if (token.is(name)) return token;
                        if (token.is("(") || token.is(",") || token.is("{") || token.is(";") || token.is("=")) break;
                    }
                    return null;
                }
                if (variable.getType() != null) {
                    // Postfix array brackets can make the type's end extend past the name.
                    from = Math.max(from, start(variable.getType()));
                }
                if (variable.getInitializer() != null) to = start(variable.getInitializer());
                Token last = null;
                for (int i = source.atOrAfter(from); i < source.tokens.size(); i++) {
                    Token token = source.tokens.get(i);
                    if (token.from >= to) break;
                    if (token.is(name)) last = token;
                }
                return last;
            }
            if (tree instanceof MethodTree method) {
                if (method.getReturnType() != null) from = Math.max(from, start(method.getReturnType()));
                if (method.getBody() != null) to = start(method.getBody());
                if (!method.getParameters().isEmpty()) to = Math.min(to, start(method.getParameters().get(0)));
                Token last = null;
                for (int i = source.atOrAfter(from); i + 1 < source.tokens.size(); i++) {
                    Token token = source.tokens.get(i);
                    if (token.from >= to) break;
                    if (token.is(name) && source.tokens.get(i + 1).is("(")) last = token;
                }
                return last;
            }
            // Class declarations: skip names in annotations and in extends/implements clauses.
            boolean declaration = tree instanceof TypeParameterTree;
            for (int i = source.atOrAfter(from); i < source.tokens.size(); i++) {
                Token token = source.tokens.get(i);
                if (token.from >= to || token.is("{")) break;
                if (declaration && token.is(name)) return token;
                declaration = token.is("class") || token.is("interface") || token.is("enum");
            }
            return null;
        }
    }

    private static boolean isSymbol(Element element) {
        return element != null && element.getKind() != ElementKind.PACKAGE
                && element.getKind() != ElementKind.MODULE && element.asType().getKind() != TypeKind.ERROR
                && !symbolName(element).startsWith("<");
    }

    private record Site(TreePath path, Element element, Token name) {}

    private static Map<String, Object> range(Token token) {
        return row("from", token.from, "to", token.to);
    }

    private static String symbolName(Element element) {
        if (element.getKind() == ElementKind.CONSTRUCTOR) {
            return element.getEnclosingElement().getSimpleName().toString();
        }
        return element.getSimpleName().toString();
    }

    private static Map<String, Object> describe(Analysis analysis, Site site) {
        Element element = site.element;
        String name = symbolName(element);
        TypeMirror type = analysis.trees.getTypeMirror(site.path);
        TreePath parent = site.path.getParentPath();
        if (parent != null && parent.getLeaf() instanceof ParameterizedTypeTree parameterized
                && parameterized.getType() == site.path.getLeaf()) {
            type = analysis.trees.getTypeMirror(parent);
        }
        if (type == null || type.getKind() == TypeKind.ERROR) type = element.asType();
        boolean local = analysis.trees.getPath(element) != null;
        var result = row("name", name, "kind", element.getKind().name().toLowerCase(Locale.ROOT).replace('_', '-'),
                         "engine", "javac", "origin", local ? "source" : "java-api",
                         "from", site.name.from, "to", site.name.to);
        String scope = owner(element);
        if (scope.isEmpty() && element.getEnclosingElement() instanceof ExecutableElement method) {
            scope = owner(method) + "#" + method;
            scope = limitText(scope, 240);
        }
        if (!scope.isEmpty()) result.put("scope", scope);
        var declaration = new StringBuilder();
        for (Modifier modifier : element.getModifiers()) declaration.append(modifier).append(' ');
        if (element instanceof TypeElement) {
            declaration.append(switch (element.getKind()) {
                case ANNOTATION_TYPE -> "@interface ";
                case INTERFACE -> "interface ";
                case ENUM -> "enum ";
                default -> "class ";
            }).append(element.asType());
        } else if (element instanceof ExecutableElement method) {
            var executable = type instanceof ExecutableType actual ? actual : (ExecutableType) method.asType();
            if (method.getKind() == ElementKind.CONSTRUCTOR && type instanceof DeclaredType constructed) {
                executable = (ExecutableType) analysis.types.asMemberOf(constructed, method);
                result.put("type", limitText(type.toString(), 600));
            }
            if (!executable.getTypeVariables().isEmpty()) {
                var variables = new StringJoiner(", ", "<", "> ");
                for (TypeVariable variable : executable.getTypeVariables()) {
                    String bound = variable.getUpperBound().toString();
                    variables.add(variable + (bound.equals("java.lang.Object") ? "" : " extends " + bound));
                }
                declaration.append(variables);
            }
            if (method.getKind() != ElementKind.CONSTRUCTOR) {
                String returns = executable.getReturnType().toString();
                declaration.append(returns).append(' ');
                result.put("returnType", limitText(returns, 600));
            }
            var parameters = new StringJoiner(", ", name + "(", ")");
            for (int i = 0; i < method.getParameters().size(); i++) {
                String parameterType = executable.getParameterTypes().get(i).toString();
                if (method.isVarArgs() && i == method.getParameters().size() - 1 && parameterType.endsWith("[]")) {
                    parameterType = parameterType.substring(0, parameterType.length() - 2) + "...";
                }
                parameters.add(local ? parameterType + " " + method.getParameters().get(i).getSimpleName() : parameterType);
            }
            declaration.append(parameters);
        } else if (element instanceof TypeParameterElement parameter) {
            declaration.append(name);
            var bounds = parameter.getBounds().stream().map(Object::toString)
                    .filter(bound -> !bound.equals("java.lang.Object")).toList();
            if (!bounds.isEmpty()) declaration.append(" extends ").append(String.join(" & ", bounds));
        } else {
            declaration.append(type).append(' ').append(name);
            if (element instanceof VariableElement variable && variable.getConstantValue() != null) {
                String value = analysis.elements.getConstantExpression(variable.getConstantValue());
                result.put("value", limitText(value, 600));
                declaration.append(" = ").append(value);
            }
        }
        if (!(element instanceof ExecutableElement)) result.put("type", limitText(type.toString(), 600));
        result.put("declaration", limitText(declaration.toString(), 1599));
        String doc = analysis.elements.getDocComment(element);
        if (doc != null && !doc.isBlank()) result.put("documentation", limitText(doc.strip(), 2399));
        return result;
    }

    private static String documentation(Analysis analysis, Element element) {
        String doc = analysis.elements.getDocComment(element);
        return doc == null || doc.isBlank() ? null : limitText(doc.strip(), 400);
    }

    private static String label(Element element, TypeMirror type, String name) {
        if (element instanceof ExecutableElement method) {
            ExecutableType signature = type instanceof ExecutableType executable
                    ? executable : (ExecutableType) method.asType();
            var parameters = new StringJoiner(", ", name + "(", ")");
            for (int i = 0; i < method.getParameters().size(); i++) {
                String parameterType = signature.getParameterTypes().get(i).toString();
                if (method.isVarArgs() && i == method.getParameters().size() - 1
                        && parameterType.endsWith("[]")) {
                    parameterType = parameterType.substring(0, parameterType.length() - 2) + "...";
                }
                parameters.add(parameterType + " " + method.getParameters().get(i).getSimpleName());
            }
            String declaration = parameters.toString();
            if (element.getKind() != ElementKind.CONSTRUCTOR) declaration += " : " + signature.getReturnType();
            return limitText(declaration, 420);
        }
        if (element instanceof TypeElement named) {
            return limitText(named.asType().toString(), 300);
        }
        TypeMirror shown = type == null || type.getKind() == TypeKind.ERROR ? element.asType() : type;
        return limitText(name + " : " + shown, 300);
    }

    private static String owner(Element element) {
        Element parent = element.getEnclosingElement();
        return parent instanceof QualifiedNameable named ? limitText(named.getQualifiedName().toString(), 240) : "";
    }

    private record Candidate(Element element, TypeMirror type, int tier) {}

    /** Prefijo literal, prefijo sin distinción de caso, iniciales CamelCase, subsecuencia. */
    private static int matchTier(String name, String prefix) {
        if (prefix.isEmpty() || name.startsWith(prefix)) return 0;
        if (name.regionMatches(true, 0, prefix, 0, prefix.length())) return 1;
        if (prefix.length() < 2) return -1;
        int initials = 0;
        for (int i = 0; i < name.length() && initials < prefix.length(); i++) {
            char current = name.charAt(i);
            if ((i == 0 || current == '_' || name.charAt(i - 1) == '_' || Character.isUpperCase(current))
                    && Character.toLowerCase(current) == Character.toLowerCase(prefix.charAt(initials))) initials++;
        }
        if (initials == prefix.length()) return 2;
        int matched = 0;
        for (int i = 0; i < name.length() && matched < prefix.length(); i++) {
            if (Character.toLowerCase(name.charAt(i)) == Character.toLowerCase(prefix.charAt(matched))) matched++;
        }
        return matched == prefix.length() ? 3 : -1;
    }

    private static final class Candidates {
        final Analysis analysis;
        final Scope scope;
        final String prefix;
        final Map<String, List<Candidate>> names = new LinkedHashMap<>();
        final Set<String> ambiguousTypes = new HashSet<>();

        Candidates(Analysis analysis, Scope scope, String prefix) {
            this.analysis = analysis;
            this.scope = scope;
            this.prefix = prefix;
        }

        void add(Element element, TypeMirror type, Set<String> hidden) {
            if (!isSymbol(element)) return;
            String name = symbolName(element);
            int tier = matchTier(name, prefix);
            if (tier < 0 || hidden.contains(namespace(element) + name)) return;
            String key = namespace(element) + name;
            var overloads = names.computeIfAbsent(key, ignored -> new ArrayList<>());
            if (!(element instanceof ExecutableElement) && !overloads.isEmpty()) return;
            if (overloads.size() < COMPLETIONS
                    && overloads.stream().noneMatch(candidate -> candidate.element.equals(element))) {
                overloads.add(new Candidate(element, type, tier));
            }
        }

        void members(TypeMirror type, boolean staticOnly, boolean allowStatic, boolean allowInstance,
                     Set<String> hidden) {
            if (type instanceof TypeVariable variable) {
                members(variable.getUpperBound(), staticOnly, allowStatic, allowInstance, hidden);
            } else if (type instanceof IntersectionType intersection) {
                for (TypeMirror bound : intersection.getBounds()) {
                    members(bound, staticOnly, allowStatic, allowInstance, hidden);
                }
            } else if (type instanceof DeclaredType declared && type.getKind() == TypeKind.DECLARED
                    && declared.asElement() instanceof TypeElement owner) {
                for (Element member : analysis.elements.getAllMembers(owner)) {
                    if (!isSymbol(member) || matchTier(symbolName(member), prefix) < 0
                            || member.getKind() == ElementKind.CONSTRUCTOR) continue;
                    boolean nested = member instanceof TypeElement;
                    boolean isStatic = member.getModifiers().contains(Modifier.STATIC);
                    if (nested ? !allowStatic : isStatic ? !allowStatic : staticOnly || !allowInstance) continue;
                    if (analysis.trees.isAccessible(scope, member, declared)) {
                        add(member, analysis.types.asMemberOf(declared, member), hidden);
                    }
                }
            }
        }

        void lexical(TreePath path) {
            var hidden = new HashSet<String>();
            var visited = new HashSet<TypeElement>();
            boolean staticContext = false;
            boolean outer = false;
            for (TreePath cursor = path; cursor != null; cursor = cursor.getParentPath()) {
                Tree tree = cursor.getLeaf();
                if (tree instanceof BlockTree block && block.isStatic()
                        || tree instanceof MethodTree method && method.getModifiers().getFlags().contains(Modifier.STATIC)
                        || tree instanceof VariableTree variable
                        && variable.getModifiers().getFlags().contains(Modifier.STATIC)) {
                    staticContext = true;
                }
                if (tree instanceof ClassTree && analysis.trees.getElement(cursor) instanceof TypeElement owner) {
                    // Locals, type parameters and classes from javac's lexical scopes take priority.
                    for (Scope frame = scope; frame != null; frame = frame.getEnclosingScope()) {
                        TypeElement enclosing = frame.getEnclosingClass();
                        // getScope can reattribute a local class and return new javac symbols.
                        if (enclosing == null || owner.getNestingKind() != enclosing.getNestingKind()
                                || !owner.getQualifiedName().contentEquals(enclosing.getQualifiedName())) continue;
                        for (Element element : frame.getLocalElements()) {
                            String name = symbolName(element);
                            if (name.equals("this") || name.equals("super")) {
                                if (!staticContext) add(element, element.asType(), hidden);
                            } else if (element.getKind() != ElementKind.FIELD
                                    && element.getKind() != ElementKind.ENUM_CONSTANT
                                    && element.getKind() != ElementKind.METHOD
                                    && !(element instanceof TypeElement type
                                    && type.getNestingKind() == NestingKind.MEMBER)) {
                                if (!outer || !(element instanceof VariableElement)
                                        || element.getModifiers().contains(Modifier.FINAL)) {
                                    add(element, element.asType(), hidden);
                                }
                            }
                        }
                        hidden.addAll(names.keySet());
                    }
                    if (visited.add(owner)) members(owner.asType(), staticContext, true, !staticContext, hidden);
                    hidden.addAll(names.keySet());
                    staticContext = owner.getModifiers().contains(Modifier.STATIC);
                    outer = true;
                }
            }
            // Remaining scopes contain package types, imports (including static) and java.lang.
            for (Scope frame = scope; frame != null; frame = frame.getEnclosingScope()) {
                if (frame.getEnclosingClass() != null) continue;
                for (Element element : frame.getLocalElements()) {
                    if (element instanceof TypeElement && symbolName(element).startsWith(prefix)) {
                        String name = symbolName(element);
                        String key = "type:" + name;
                        var already = names.get(key);
                        if (!hidden.contains(key) && already != null && !already.get(0).element.equals(element)) {
                            names.remove(key);
                            hidden.add(key);
                            ambiguousTypes.add(name);
                            continue;
                        }
                    }
                    add(element, element.asType(), hidden);
                }
                hidden.addAll(names.keySet());
            }
        }
    }

    private static String namespace(Element element) {
        if (element instanceof TypeElement || element instanceof TypeParameterElement) return "type:";
        if (element instanceof ExecutableElement) return "call:";
        return "value:";
    }

    private static List<?> complete(JavaCompiler compiler, StandardJavaFileManager manager,
                                    Source source, int offset) throws Exception {
        Token current = source.identifierAt(offset);
        int from = current == null ? offset : current.from;
        int to = current == null ? offset : current.to;
        if (source.text.substring(0, from).stripTrailing().endsWith("::")) return List.of();
        String prefix = source.text.substring(from, offset);
        String marker = "__algoraCursor";
        while (source.text.contains(marker)) marker += "_";
        Token previous = source.before(from);
        Token next = source.after(to);
        boolean member = previous != null && previous.is(".");
        String tail = next == null || next.is("}") ? ";" : "";
        var analysis = new Analysis(compiler, manager, source.replace(from, to, marker + tail));
        TreePath path = markerPath(analysis, marker, from, member);
        if (path == null || analysis.scope(path) == null) {
            String invocation = next != null && next.is("(") ? "" : "()";
            analysis = new Analysis(compiler, manager, source.replace(from, to, marker + invocation + tail));
            path = markerPath(analysis, marker, from, member);
        }
        if (path == null) return List.of();
        Scope scope = analysis.scope(path);
        if (scope == null) return List.of();
        var candidates = new Candidates(analysis, scope, prefix);
        TypeMirror array = null;
        if (path.getLeaf() instanceof MemberSelectTree select) {
            TreePath receiver = new TreePath(path, select.getExpression());
            TypeMirror type = analysis.trees.getTypeMirror(receiver);
            Element qualifier = analysis.trees.getElement(receiver);
            boolean staticOnly = qualifier instanceof TypeElement;
            if (qualifier instanceof PackageElement pack) {
                for (Element element : pack.getEnclosedElements()) {
                    if (element instanceof TypeElement named && analysis.trees.isAccessible(scope, named)) {
                        candidates.add(named, named.asType(), Set.of());
                    }
                }
            } else if (type instanceof ArrayType) {
                array = type;
                TypeElement object = analysis.elements.getTypeElement("java.lang.Object");
                candidates.members(object.asType(), false, false, true, Set.of());
                candidates.names.remove("call:clone");
            } else if (type == null || type.getKind() == TypeKind.ERROR) {
                // `java.nio.file.Fi` — javac atribuye el paquete como clase de error.
                String receiverText = source.text.substring(analysis.start(select.getExpression()),
                        analysis.end(select.getExpression()));
                PackageElement pack = analysis.elements.getPackageElement(receiverText);
                if (pack != null) {
                    for (Element element : pack.getEnclosedElements()) {
                        if (element instanceof TypeElement named && analysis.trees.isAccessible(scope, named)) {
                            candidates.add(named, named.asType(), Set.of());
                        }
                    }
                }
            } else {
                candidates.members(type, staticOnly, staticOnly, !staticOnly, Set.of());
            }
        } else {
            candidates.lexical(path);
        }
        var results = new ArrayList<Map<String, Object>>();
        if (array != null) {
            if ("length".startsWith(prefix)) results.add(completion("length", "int", "property", from, to));
            if ("clone".startsWith(prefix)) results.add(completion("clone", "clone() : " + array, "method", from, to));
        }
        // Ranking: tier de coincidencia, compatibilidad con el tipo esperado
        // (retorno/asignación/argumento) y longitud del nombre. Las sobrecargas
        // de un mismo nombre conservan su orden relativo (sort estable).
        TypeMirror expected = expectedType(analysis, path);
        Analysis resolved = analysis;
        boolean constructing = constructorName(path);
        var ranked = candidates.names.values().stream().flatMap(Collection::stream)
                .sorted(Comparator.comparingInt(Candidate::tier)
                        .thenComparing(candidate -> !compatible(resolved, candidate, expected))
                        .thenComparingInt(candidate -> symbolName(candidate.element()).length())
                        .thenComparing(candidate -> symbolName(candidate.element())))
                .limit(COMPLETIONS - results.size()).toList();
        for (Candidate candidate : ranked) {
            if (results.size() >= COMPLETIONS) break;
            Element element = candidate.element;
            String name = symbolName(element);
            if (constructing && element instanceof TypeElement named && named.asType() instanceof DeclaredType declared
                    && named.getKind() == ElementKind.CLASS && !named.getModifiers().contains(Modifier.ABSTRACT)) {
                int previousSize = results.size();
                for (Element enclosed : named.getEnclosedElements()) {
                    if (enclosed.getKind() != ElementKind.CONSTRUCTOR
                            || !analysis.trees.isAccessible(scope, enclosed, declared)) continue;
                    results.add(describeCompletion(analysis, enclosed, analysis.types.asMemberOf(declared, enclosed),
                            name, from, to));
                    if (results.size() >= COMPLETIONS) break;
                }
                if (results.size() != previousSize) continue;
            }
            results.add(describeCompletion(analysis, element, candidate.type, name, from, to));
        }
        if (!member && !insideImport(path) && prefix.length() >= 2 && Character.isUpperCase(prefix.codePointAt(0))) {
            var imports = new ArrayList<Map<String, Object>>();
            addImports(candidates, source, from, to, imports);
            results.addAll(imports);
            results.sort(Comparator.comparingInt(result -> matchTier((String) result.get("label"), prefix)));
        }
        if (results.size() > COMPLETIONS) results.subList(COMPLETIONS, results.size()).clear();
        return results;
    }

    private static boolean constructorName(TreePath path) {
        Tree node = path.getLeaf();
        for (TreePath cursor = path.getParentPath(); cursor != null; cursor = cursor.getParentPath()) {
            Tree parent = cursor.getLeaf();
            if (parent instanceof NewClassTree creation) return creation.getIdentifier() == node;
            if (!(parent instanceof ParameterizedTypeTree generic) || generic.getType() != node) return false;
            node = parent;
        }
        return false;
    }

    private static Map<String, Object> describeCompletion(Analysis analysis, Element element, TypeMirror type,
                                                          String name, int from, int to) {
        var result = completion(name, label(element, type, name), completionKind(element), from, to);
        String origin = owner(element);
        if (!origin.isBlank()) result.put("origin", origin);
        if (element instanceof ExecutableElement method && !method.isVarArgs()) {
            result.put("parameters", method.getParameters().stream()
                    .map(parameter -> parameter.getSimpleName().toString()).toList());
        }
        String doc = documentation(analysis, element);
        if (doc != null) result.put("info", doc);
        return result;
    }

    private static boolean compatible(Analysis analysis, Candidate candidate, TypeMirror expected) {
        if (expected == null || expected.getKind() == TypeKind.ERROR) return false;
        try {
            TypeMirror produced = candidate.type();
            if (produced instanceof ExecutableType executable) produced = executable.getReturnType();
            if (produced == null || produced.getKind() == TypeKind.ERROR) return false;
            return analysis.types.isAssignable(produced, expected);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static TypeMirror expectedType(Analysis analysis, TreePath path) {
        try {
            for (TreePath cursor = path.getParentPath(); cursor != null; cursor = cursor.getParentPath()) {
                Tree leaf = cursor.getLeaf();
                if (leaf instanceof VariableTree) {
                    Element element = analysis.trees.getElement(cursor);
                    if (element != null) return element.asType();
                } else if (leaf instanceof AssignmentTree assignment) {
                    TypeMirror type = analysis.trees.getTypeMirror(new TreePath(cursor, assignment.getVariable()));
                    if (type != null) return type;
                } else if (leaf instanceof ReturnTree) {
                    for (TreePath up = cursor.getParentPath(); up != null; up = up.getParentPath()) {
                        if (up.getLeaf() instanceof MethodTree || up.getLeaf() instanceof LambdaExpressionTree) {
                            Element element = analysis.trees.getElement(up);
                            if (element instanceof ExecutableElement executable
                                    && executable.asType() instanceof ExecutableType type) {
                                return type.getReturnType();
                            }
                            return null;
                        }
                    }
                } else if (leaf instanceof MethodInvocationTree invocation) {
                    // Contexto inmediato no resuelto: no ascender a un retorno/asignación exterior.
                    Tree child = childOnPath(path, cursor);
                    if (invocation.getMethodSelect() == child) continue;
                    int index = invocation.getArguments().indexOf(child);
                    Element element = analysis.trees.getElement(cursor);
                    if (index >= 0 && element instanceof ExecutableElement executable
                            && executable.asType() instanceof ExecutableType type
                            && index < type.getParameterTypes().size()) {
                        return type.getParameterTypes().get(index);
                    }
                    return null;
                } else if (leaf instanceof NewClassTree creation) {
                    Tree child = childOnPath(path, cursor);
                    int index = creation.getArguments().indexOf(child);
                    Element element = analysis.trees.getElement(cursor);
                    if (index >= 0 && element instanceof ExecutableElement executable
                            && executable.asType() instanceof ExecutableType type
                            && index < type.getParameterTypes().size()) {
                        return type.getParameterTypes().get(index);
                    }
                    return null;
                } else if (leaf instanceof IfTree branch && branch.getCondition() == childOnPath(path, cursor)
                        || leaf instanceof WhileLoopTree loop && loop.getCondition() == childOnPath(path, cursor)
                        || leaf instanceof ConditionalExpressionTree ternary && ternary.getCondition() == childOnPath(path, cursor)) {
                    return analysis.types.getPrimitiveType(TypeKind.BOOLEAN);
                } else if (!(leaf instanceof ParenthesizedTree || leaf instanceof ConditionalExpressionTree)) {
                    return null;
                }
            }
        } catch (IllegalArgumentException ignored) {
            return null;
        }
        return null;
    }

    private static Tree childOnPath(TreePath path, TreePath ancestor) {
        TreePath cursor = path;
        while (cursor != null && cursor.getParentPath() != ancestor) cursor = cursor.getParentPath();
        return cursor == null ? path.getLeaf() : cursor.getLeaf();
    }

    private static TreePath markerPath(Analysis analysis, String marker, int from, boolean member) {
        if (analysis.unit == null) return null;
        var matches = new ArrayList<TreePath>();
        new Scan() {
            @Override public Void visitIdentifier(IdentifierTree node, Void ignored) {
                if (!member && node.getName().contentEquals(marker) && analysis.start(node) == from) {
                    matches.add(getCurrentPath());
                }
                return super.visitIdentifier(node, ignored);
            }

            @Override public Void visitMemberSelect(MemberSelectTree node, Void ignored) {
                if (member && node.getIdentifier().contentEquals(marker) && analysis.end(node) == from + marker.length()) {
                    matches.add(getCurrentPath());
                }
                return super.visitMemberSelect(node, ignored);
            }

        }.scan(analysis.unit, null);
        return matches.isEmpty() ? null : matches.get(0);
    }

    private static boolean insideImport(TreePath path) {
        for (; path != null; path = path.getParentPath()) {
            if (path.getLeaf() instanceof ImportTree || path.getLeaf() instanceof PackageTree) return true;
        }
        return false;
    }

    private static void addImports(Candidates candidates, Source original, int from, int to,
                                   List<Map<String, Object>> results) {
        Analysis analysis = candidates.analysis;
        int insertAt = 0;
        boolean afterPackage = false;
        if (!analysis.unit.getImports().isEmpty()) {
            insertAt = analysis.start(analysis.unit.getImports().get(0));
        } else if (analysis.unit.getPackage() != null) {
            insertAt = analysis.end(analysis.unit.getPackage());
            afterPackage = true;
        }
        if (insertAt < 0 || insertAt >= from || insertAt > original.text.length()) return;
        var typesByName = new TreeMap<String, List<TypeElement>>();
        if (results.size() >= COMPLETIONS) return;
        for (var entry : classIndex().entrySet()) {
            String name = entry.getKey();
            if (!name.startsWith(candidates.prefix) || candidates.names.containsKey("type:" + name)) continue;
            for (String qualified : entry.getValue()) {
                TypeElement type = analysis.elements.getTypeElement(qualified);
                if (type == null || !isSymbol(type)) continue;  // Fuera del perfil --release 7.
                if (type.getModifiers().contains(Modifier.PUBLIC) && type.getEnclosingElement() instanceof PackageElement
                        && analysis.trees.isAccessible(candidates.scope, type)) {
                    typesByName.computeIfAbsent(name, ignored -> new ArrayList<>()).add(type);
                }
            }
        }
        Set<String> taken = new HashSet<>();
        for (ImportTree statement : analysis.unit.getImports()) {
            String qualified = statement.getQualifiedIdentifier().toString();
            taken.add(qualified.substring(qualified.lastIndexOf('.') + 1));
            if (statement.isStatic() && qualified.endsWith(".*")) return;
            if (qualified.endsWith(".*")) {
                PackageElement pack = analysis.elements.getPackageElement(qualified.substring(0, qualified.length() - 2));
                if (pack == null) return; // Cannot rule out a competing on-demand type import.
                for (Element element : pack.getEnclosedElements()) taken.add(symbolName(element));
            }
        }
        for (var entry : typesByName.entrySet()) {
            String name = entry.getKey();
            if (taken.contains(name) || candidates.ambiguousTypes.contains(name) || entry.getValue().size() != 1) continue;
            TypeElement type = entry.getValue().get(0);
            String qualified = type.getQualifiedName().toString();
            var result = completion(name, qualified, completionKind(type), from, to);
            String newline = original.text.contains("\r\n") ? "\r\n" : "\n";
            result.put("additional", List.of(row("from", insertAt, "to", insertAt,
                    "insert", (afterPackage ? newline : "") + "import " + qualified + ";" + newline)));
            results.add(result);
            if (results.size() >= COMPLETIONS) return;
        }
    }

    /** Lee solo nombres; javac confirma los tipos usando --release 7 antes de sugerirlos. */
    private static Map<String, List<String>> classIndex() {
        var index = CLASS_INDEX;
        if (index != null) return index;
        synchronized (JavaAnalysis.class) {
            if (CLASS_INDEX != null) return CLASS_INDEX;
            var built = new TreeMap<String, List<String>>();
            try (var symbols = new ZipFile(Path.of(System.getProperty("java.home"), "lib", "ct.sym").toFile())) {
                var entries = symbols.entries();
                while (entries.hasMoreElements()) {
                    String[] path = entries.nextElement().getName().split("/", 3);
                    if (path.length != 3 || !path[0].contains("7") || !path[2].endsWith(".sig")
                            || !path[2].contains("/") || path[2].contains("$") || path[2].endsWith("-info.sig")) continue;
                    String binary = path[2].substring(0, path[2].length() - 4).replace('/', '.');
                    String simple = binary.substring(binary.lastIndexOf('.') + 1);
                    var names = built.computeIfAbsent(simple, ignored -> new ArrayList<>());
                    if (!names.contains(binary)) names.add(binary);
                }
            } catch (IOException ignored) {
                return Map.of();
            }
            built.values().forEach(java.util.Collections::sort);
            CLASS_INDEX = built;
            return built;
        }
    }

    private static Map<String, Object> completion(String name, String detail, String kind, int from, int to) {
        return row("label", name, "detail", detail, "type", kind, "from", from, "to", to, "insert", name);
    }

    private static String completionKind(Element element) {
        return switch (element.getKind()) {
            case CLASS, ENUM, INTERFACE, ANNOTATION_TYPE, TYPE_PARAMETER -> "class";
            case METHOD, CONSTRUCTOR -> "method";
            case FIELD, ENUM_CONSTANT -> "property";
            default -> "variable";
        };
    }

    private record Call(int open, int name, int active, boolean closed, boolean emptyArgument) {}

    private static Map<String, Object> signatureHelp(List<Map<String, Object>> signatures) {
        return signatures.isEmpty() ? row("signatures", signatures)
                : row("signatures", signatures, "activeSignature", 0,
                      "activeParameter", signatures.get(0).get("activeParameter"));
    }

    private static List<Map<String, Object>> signatures(JavaCompiler compiler, StandardJavaFileManager manager,
                                      Source source, int offset) throws Exception {
        Call call = source.callAt(offset);
        if (call == null) return List.of();
        Analysis analysis = new Analysis(compiler, manager, source.text);
        TreePath path = invocationAt(analysis, call);
        if ((path == null || !call.closed || call.emptyArgument && call.active > 0)
                && !source.inLiteralOrComment(offset)) {
            String repair = call.emptyArgument ? "null" : "";
            if (!call.closed) {
                repair += ")";
                Token next = source.after(offset);
                if (next == null || next.is("}")) repair += ";";
            }
            Analysis repaired = new Analysis(compiler, manager, source.replace(offset, offset, repair));
            TreePath recovered = invocationAt(repaired, call);
            if (recovered != null) {
                analysis = repaired;
                path = recovered;
            }
        }
        if (path == null) return List.of();
        return signatureResults(analysis, path, call, source.tokens.get(call.name).text, offset);
    }

    private static TreePath invocationAt(Analysis analysis, Call call) {
        if (analysis.unit == null) return null;
        var paths = new ArrayList<TreePath>();
        new Scan() {
            void match(Tree selector) {
                int end = analysis.end(selector);
                if (end < 0) return;
                Token next = analysis.source.after(end);
                if (next != null && next.from == call.open) paths.add(getCurrentPath());
            }

            @Override public Void visitMethodInvocation(MethodInvocationTree tree, Void ignored) {
                match(tree.getMethodSelect());
                return super.visitMethodInvocation(tree, ignored);
            }

            @Override public Void visitNewClass(NewClassTree tree, Void ignored) {
                match(tree.getIdentifier());
                return super.visitNewClass(tree, ignored);
            }
        }.scan(analysis.unit, null);
        return paths.isEmpty() ? null : paths.get(0);
    }

    private static List<Map<String, Object>> signatureResults(Analysis analysis, TreePath path, Call call,
                                                               String name, int offset) {
        Scope scope = analysis.scope(path);
        if (scope == null) return List.of();
        var candidates = new Candidates(analysis, scope, name);
        Element resolved = analysis.trees.getElement(path);
        TypeMirror resolvedType = null;
        List<? extends ExpressionTree> arguments;
        TypeMirror constructed = null;
        if (path.getLeaf() instanceof NewClassTree constructor) {
            constructed = analysis.trees.getTypeMirror(new TreePath(path, constructor.getIdentifier()));
            arguments = constructor.getArguments();
        } else {
            MethodInvocationTree invocation = (MethodInvocationTree) path.getLeaf();
            arguments = invocation.getArguments();
            ExpressionTree selector = invocation.getMethodSelect();
            TreePath selectPath = new TreePath(path, selector);
            resolvedType = analysis.trees.getTypeMirror(selectPath);
            if (selector instanceof MemberSelectTree select) {
                TreePath receiver = new TreePath(selectPath, select.getExpression());
                TypeMirror receiverType = analysis.trees.getTypeMirror(receiver);
                if (receiverType instanceof ArrayType && name.equals("clone") && call.active == 0) {
                    return List.of(row("label", "clone() : " + receiverType, "name", "clone",
                                       "returnType", receiverType.toString(), "parameters", List.of()));
                }
                if (receiverType instanceof ArrayType) {
                    receiverType = analysis.elements.getTypeElement("java.lang.Object").asType();
                }
                boolean qualifierIsType = analysis.trees.getElement(receiver) instanceof TypeElement;
                candidates.members(receiverType, qualifierIsType, true, !qualifierIsType, Set.of());
            } else if (scope.getEnclosingClass() != null && (name.equals("this") || name.equals("super"))) {
                TypeElement current = scope.getEnclosingClass();
                constructed = name.equals("this") ? current.asType() : current.getSuperclass();
            } else {
                candidates.lexical(path);
            }
        }

        var overloads = new ArrayList<Candidate>();
        if (constructed instanceof DeclaredType type && type.asElement() instanceof TypeElement owner) {
            for (Element member : owner.getEnclosedElements()) {
                if (member.getKind() == ElementKind.CONSTRUCTOR
                        && (name.equals("super") && member.getModifiers().contains(Modifier.PROTECTED)
                        || analysis.trees.isAccessible(scope, member, type))) {
                    overloads.add(new Candidate(member, analysis.types.asMemberOf(type, member), 0));
                }
            }
        } else {
            overloads.addAll(candidates.names.getOrDefault("call:" + name, List.of()));
        }
        int activeArgument = 0;
        for (int i = 1; i < arguments.size(); i++) {
            int previousEnd = analysis.end(arguments.get(i - 1));
            if (previousEnd < 0) break;
            Token comma = analysis.source.after(previousEnd);
            if (comma == null || !comma.is(",") || comma.from >= offset) break;
            activeArgument = i;
        }
        if (arguments.isEmpty() || analysis.end(arguments.get(activeArgument)) < 0
                || call.emptyArgument && activeArgument == arguments.size() - 1) activeArgument = call.active;
        var ranked = new ArrayList<Ranked>();
        for (Candidate candidate : overloads) {
            var method = (ExecutableElement) candidate.element;
            TypeMirror shown = call.closed && !call.emptyArgument && method.equals(resolved)
                    && resolvedType instanceof ExecutableType ? resolvedType : candidate.type;
            var signature = (ExecutableType) shown;
            int size = signature.getParameterTypes().size();
            if (activeArgument >= size && !method.isVarArgs()
                    && !(size == 0 && activeArgument == 0 && call.emptyArgument)) {
                continue;
            }
            int active = method.isVarArgs() ? Math.min(activeArgument, size - 1) : activeArgument;
            int score = score(analysis, path, signature, method.isVarArgs(), arguments, activeArgument);
            if (score < 0) continue;
            if (call.closed && method.equals(resolved) && !call.emptyArgument) score += 1_000;
            var result = signatureEntry(analysis, method, signature, active);
            if (result != null) ranked.add(new Ranked(score, result));
        }
        ranked.sort(Comparator.comparingInt(Ranked::score).reversed());
        return ranked.stream().limit(SIGNATURES).map(Ranked::result).toList();
    }

    private record Ranked(int score, Map<String, Object> result) {}

    private static Map<String, Object> signatureEntry(Analysis analysis, ExecutableElement method,
                                                       ExecutableType signature, int active) {
        String name = symbolName(method);
        var text = new StringBuilder(name).append('(');
        var parameters = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < method.getParameters().size(); i++) {
            if (i > 0) text.append(", ");
            String type = signature.getParameterTypes().get(i).toString();
            boolean variadic = method.isVarArgs() && i == method.getParameters().size() - 1;
            if (variadic && type.endsWith("[]")) type = type.substring(0, type.length() - 2) + "...";
            String parameterName = method.getParameters().get(i).getSimpleName().toString();
            int from = text.length();
            text.append(type).append(' ').append(parameterName);
            parameters.add(row("name", parameterName, "type", type, "from", from, "to", text.length(),
                               "variadic", variadic));
            if (text.length() > 900) return null;
        }
        text.append(')');
        var result = row("name", name, "detail", owner(method), "parameters", parameters);
        if (method.getKind() != ElementKind.CONSTRUCTOR) {
            String returns = signature.getReturnType().toString();
            text.append(" : ").append(returns);
            result.put("returnType", returns);
        }
        if (text.length() > 900) return null;
        result.put("label", text.toString());
        if (!parameters.isEmpty()) result.put("activeParameter", active);
        String doc = documentation(analysis, method);
        if (doc != null) result.put("documentation", doc);
        return result;
    }

    private static int score(Analysis analysis, TreePath path, ExecutableType signature, boolean varargs,
                             List<? extends ExpressionTree> arguments, int active) {
        var parameters = signature.getParameterTypes();
        int score = varargs ? 0 : 1;
        // Only preceding arguments constrain overloads while the current argument is being typed.
        for (int i = 0; i < Math.min(arguments.size(), active); i++) {
            TypeMirror actual = analysis.trees.getTypeMirror(new TreePath(path, arguments.get(i)));
            if (actual == null || actual.getKind() == TypeKind.ERROR) continue;
            TypeMirror expected = parameters.get(Math.min(i, parameters.size() - 1));
            if (analysis.types.isSameType(actual, expected)) {
                score += 4;
            } else if (analysis.types.isAssignable(actual, expected)) {
                score += 2;
            } else if (varargs && i >= parameters.size() - 1 && expected instanceof ArrayType rest
                    && analysis.types.isAssignable(actual, rest.getComponentType())) {
                score++;
            } else if (signature.getTypeVariables().isEmpty()) {
                return -1;
            }
        }
        return score;
    }

    private static class Scan extends TreePathScanner<Void, Void> {
        @Override public Void visitErroneous(ErroneousTree tree, Void ignored) {
            return scan(tree.getErrorTrees(), ignored);
        }
    }

    private enum Kind { IDENTIFIER, LITERAL, COMMENT, OTHER }

    private record Token(int from, int to, String text, Kind kind) {
        boolean is(String value) {
            return text.equals(value);
        }
    }

    // Offsets are indices into a Java String, including for astral Unicode characters.
    private static final class Source {
        final String text;
        final List<Token> tokens = new ArrayList<>();
        final List<Token> comments = new ArrayList<>();

        Source(String text) {
            this.text = text;
            for (int from = 0; from < text.length();) {
                int code = text.codePointAt(from);
                int to = from + Character.charCount(code);
                Kind kind = Kind.OTHER;
                if (Character.isWhitespace(code)) {
                    from = to;
                    continue;
                }
                if (text.startsWith("//", from) || text.startsWith("/*", from)) {
                    to = commentEnd(from);
                    comments.add(new Token(from, to, "", Kind.COMMENT));
                    from = to;
                    continue;
                }
                if (code == '"' || code == '\'') {
                    to = literalEnd(to, code);
                    kind = Kind.LITERAL;
                } else if (Character.isJavaIdentifierStart(code)) {
                    while (to < text.length() && Character.isJavaIdentifierPart(text.codePointAt(to))) {
                        to += Character.charCount(text.codePointAt(to));
                    }
                    kind = Kind.IDENTIFIER;
                } else if (Character.isDigit(code)) {
                    // Do not mistake a decimal point in a numeric literal for member access.
                    while (to < text.length() && (Character.isDigit(text.charAt(to)) || text.charAt(to) == '.')) to++;
                }
                tokens.add(new Token(from, to, kind == Kind.LITERAL ? "" : text.substring(from, to), kind));
                from = to;
            }
        }

        int commentEnd(int from) {
            if (text.startsWith("/*", from)) {
                int end = text.indexOf("*/", from + 2);
                return end < 0 ? text.length() : end + 2;
            }
            int to = from + 2;
            while (to < text.length() && text.charAt(to) != '\n' && text.charAt(to) != '\r') to++;
            return to;
        }

        int literalEnd(int from, int quote) {
            for (int i = from; i < text.length(); i++) {
                char ch = text.charAt(i);
                if (ch == '\r' || ch == '\n') return i;
                if (ch == quote) return i + 1;
                if (ch == '\\' && i + 1 < text.length()
                        && text.charAt(i + 1) != '\r' && text.charAt(i + 1) != '\n') i++;
            }
            return text.length();
        }

        String replace(int from, int to, String replacement) {
            return text.substring(0, from) + replacement + text.substring(to);
        }

        int atOrAfter(int index) {
            int low = 0;
            int high = tokens.size();
            while (low < high) {
                int mid = (low + high) / 2;
                if (tokens.get(mid).from < index) low = mid + 1;
                else high = mid;
            }
            return low;
        }

        Token before(int index) {
            int previous = atOrAfter(index) - 1;
            return previous < 0 ? null : tokens.get(previous);
        }

        Token after(int index) {
            int next = atOrAfter(index);
            return next == tokens.size() ? null : tokens.get(next);
        }

        Token identifierAt(int index) {
            Token right = after(index);
            if (right != null && right.from == index && right.kind == Kind.IDENTIFIER) return right;
            Token left = before(index);
            return left != null && left.kind == Kind.IDENTIFIER && left.to >= index ? left : null;
        }

        boolean inLiteralOrComment(int index) {
            Token left = before(index);
            if (left != null && left.kind == Kind.LITERAL && index <= left.to) return true;
            for (Token comment : comments) {
                if (comment.from < index && index <= comment.to) return true;
            }
            return false;
        }

        Call callAt(int offset) {
            int nested = 0;
            int active = 0;
            int afterSeparator = offset;
            for (int i = atOrAfter(offset) - 1; i >= 0; i--) {
                Token token = tokens.get(i);
                if (token.is(")") || token.is("]") || token.is("}")) {
                    nested++;
                } else if (token.is("(") || token.is("[") || token.is("{")) {
                    if (nested > 0) {
                        nested--;
                    } else {
                        if (token.is("{") && (i == 0 || !Set.of("]", "{", ",").contains(tokens.get(i - 1).text))) {
                            return null;
                        }
                        if (token.is("(") && i > 0 && couldBeCall(i - 1)) {
                            int nextIndex = atOrAfter(offset);
                            boolean empty = nextIndex == (active == 0 ? i + 1 : afterSeparator)
                                    && (nextIndex == tokens.size()
                                    || Set.of(")", ",", ";", "}").contains(tokens.get(nextIndex).text));
                            return new Call(token.from, i - 1, active, isClosed(i), empty);
                        }
                        active = 0;
                    }
                } else if (nested == 0) {
                    if (token.is(";")) return null;
                    if (token.is(",")) {
                        if (active == 0) afterSeparator = i + 1;
                        active++;
                    }
                }
            }
            return null;
        }

        boolean couldBeCall(int index) {
            Token token = tokens.get(index);
            return token.is(">") || token.kind == Kind.IDENTIFIER
                    && !Set.of("if", "for", "while", "switch", "catch", "synchronized", "return", "throw").contains(token.text);
        }

        boolean isClosed(int open) {
            int level = 0;
            for (int i = open + 1; i < tokens.size(); i++) {
                Token token = tokens.get(i);
                if (token.is("(") || token.is("[") || token.is("{")) level++;
                else if (token.is(")") || token.is("]") || token.is("}")) {
                    if (level == 0) return token.is(")");
                    level--;
                } else if (level == 0 && token.is(";")) return false;
            }
            return false;
        }
    }

    private static String limitText(String value, int limit) {
        if (value.length() <= limit) return value;
        if (Character.isHighSurrogate(value.charAt(limit - 1))) limit--;
        return value.substring(0, limit) + "…";
    }

    private static Map<String, Object> row(Object... pairs) {
        var result = new LinkedHashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) result.put((String) pairs[i], pairs[i + 1]);
        return result;
    }

    private static String response(Object payload) {
        if (!(payload instanceof List<?> rows)) {
            var result = new StringBuilder();
            json(result, payload);
            return (result.toString().getBytes(StandardCharsets.UTF_8).length <= OUTPUT_BYTES
                    ? result.toString() : "{\"signatures\":[]}") + "\n";
        }
        var result = new StringBuilder("[");
        int bytes = 2;
        for (Object row : rows) {
            var item = new StringBuilder();
            json(item, row);
            int size = item.toString().getBytes(StandardCharsets.UTF_8).length + 1;
            if (bytes + size > OUTPUT_BYTES) break;
            if (bytes > 2) result.append(',');
            result.append(item);
            bytes += size;
        }
        return result.append("]\n").toString();
    }

    private static void json(StringBuilder out, Object value) {
        if (value instanceof Map<?, ?> map) {
            var entries = map.entrySet().iterator();
            out.append('{');
            while (entries.hasNext()) {
                var entry = entries.next();
                json(out, entry.getKey());
                out.append(':');
                json(out, entry.getValue());
                if (entries.hasNext()) out.append(',');
            }
            out.append('}');
        } else if (value instanceof List<?> list) {
            var items = list.iterator();
            out.append('[');
            while (items.hasNext()) {
                json(out, items.next());
                if (items.hasNext()) out.append(',');
            }
            out.append(']');
        } else if (value instanceof String text) {
            out.append('"');
            for (int i = 0; i < text.length(); i++) {
                char ch = text.charAt(i);
                switch (ch) {
                    case '"' -> out.append("\\\"");
                    case '\\' -> out.append("\\\\");
                    case '\n' -> out.append("\\n");
                    case '\r' -> out.append("\\r");
                    case '\t' -> out.append("\\t");
                    default -> {
                        if (ch < 32) out.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
                        else out.append(ch);
                    }
                }
            }
            out.append('"');
        } else {
            out.append(value);
        }
    }
}
