// JDI client launched inside the private PID and network namespaces.
import com.sun.jdi.*;
import com.sun.jdi.connect.ListeningConnector;
import com.sun.jdi.event.*;
import com.sun.jdi.request.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

public class Debug {
    private VirtualMachine vm;
    private Process child;
    private ThreadReference thread;
    private final Set<Integer> lines = new HashSet<>();
    private final List<ReferenceType> types = new ArrayList<>();
    private final BlockingQueue<String> commands = new ArrayBlockingQueue<>(2);
    private final AtomicInteger bytes = new AtomicInteger();
    private final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
    private Thread out, err;
    private boolean entered;
    private int turn;
    private int budget;

    public static void main(String[] args) throws Exception {
        new Debug().run();
    }

    private Thread drain(InputStream stream, ByteArrayOutputStream sink) {
        var reader = new Thread(() -> {
            try (stream) {
                byte[] buffer = new byte[4096];
                for (int n; (n = stream.read(buffer)) != -1;) {
                    if (bytes.addAndGet(n) > 65536) {
                        child.destroyForcibly();
                        break;
                    }
                    sink.write(buffer, 0, n);
                }
            } catch (IOException ignored) {
                // Closing the child also closes both pipes.
            }
        });
        reader.setDaemon(true);
        reader.start();
        return reader;
    }

    private void launch() throws Exception {
        ListeningConnector listener = Bootstrap.virtualMachineManager().listeningConnectors().stream()
                .filter(c -> c.transport().name().equals("dt_socket")).findFirst().orElseThrow();
        var args = listener.defaultArguments();
        args.get("localAddress").setValue("127.0.0.1");
        args.get("timeout").setValue("3000");
        String address = listener.startListening(args);
        try {
            child = new ProcessBuilder("/jdk/bin/java", "-Xmx96m", "-XX:+UseSerialGC", "-XX:ActiveProcessorCount=1",
                    "-XX:TieredStopAtLevel=1", "-XX:CICompilerCount=1",
                    "-Dfile.encoding=UTF-8", "-Duser.language=en", "-Duser.country=US",
                    "-agentlib:jdwp=transport=dt_socket,server=n,suspend=y,address=" + address,
                    "-cp", "/work", "solution").redirectInput(new File("/inputs/stdin")).start();
            out = drain(child.getInputStream(), stdout);
            err = drain(child.getErrorStream(), stderr);
            vm = listener.accept(args);
        } finally {
            listener.stopListening(args);
        }
        var prepare = vm.eventRequestManager().createClassPrepareRequest();
        excludeJdk(prepare::addClassExclusionFilter);
        prepare.enable();
        vm.eventRequestManager().createExceptionRequest(null, false, true).enable();
        Thread reader = new Thread(() -> {
            try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.US_ASCII))) {
                for (String line; (line = input.readLine()) != null;) commands.put(line);
            } catch (IOException | InterruptedException ignored) {
                // Lifetime is tied to the supervisor, including EOF.
            }
            Runtime.getRuntime().halt(1);
        });
        reader.setDaemon(true);
        reader.start();
    }

    private static void excludeJdk(java.util.function.Consumer<String> exclude) {
        for (String prefix : List.of("java.*", "javax.*", "jdk.*", "sun.*", "com.sun.*")) exclude.accept(prefix);
    }

    private static String json(Object obj) {
        if (obj instanceof Number) return obj.toString();
        if (obj instanceof Map<?, ?> map) {
            var result = new StringJoiner(",", "{", "}");
            map.forEach((key, value) -> result.add(json(key) + ":" + json(value)));
            return result.toString();
        }
        if (obj instanceof List<?> list) {
            var result = new StringJoiner(",", "[", "]");
            list.forEach(value -> result.add(json(value)));
            return result.toString();
        }
        var result = new StringBuilder("\"");
        for (char c : ((String) obj).toCharArray()) {
            if (c == '"' || c == '\\') result.append('\\');
            if (c < 32) result.append("\\u00").append(HexFormat.of().toHexDigits((byte)c));
            else result.append(c);
        }
        return result.append('"').toString();
    }

    private void emit(String event, List<?> frames) {
        System.out.println("@" + json(Map.of("event", event, "frames", frames, "turn", turn,
                "stdout", stdout.toString(StandardCharsets.UTF_8), "stderr", stderr.toString(StandardCharsets.UTF_8))));
    }

    private static String clip(String s) {
        return s.length() > 160 ? s.substring(0, 159) + "…" : s;
    }

    private Map<String, Object> node(String name, Value value, int depth) {
        budget--;
        var children = new ArrayList<Object>();
        String label = "null";
        if (value instanceof StringReference string) {
            label = clip(string.value());
        } else if (value instanceof ObjectReference object) {
            var type = object.referenceType();
            label = "#" + object.uniqueID();
            ArrayReference array = null;
            int count = 0;
            if (object instanceof ArrayReference a) {
                array = a;
                count = a.length();
            } else if (type.name().equals("java.util.ArrayList")) {
                array = (ArrayReference) object.getValue(type.fieldByName("elementData"));
                count = ((IntegerValue) object.getValue(type.fieldByName("size"))).value();
            } else if (Set.of("java.lang.Integer", "java.lang.Long", "java.lang.Double", "java.lang.Float",
                    "java.lang.Byte", "java.lang.Short", "java.lang.Boolean", "java.lang.Character").contains(type.name())) {
                label = object.getValue(type.fieldByName("value")).toString();
            }
            if (array != null) {
                label = "[" + count + "]";
                if (depth < 5 && budget > 0) {
                    var values = array.getValues(0, Math.min(16, Math.min(array.length(), count)));
                    for (int i = 0; i < values.size() && budget > 0; i++)
                        children.add(node("[" + i + "]", values.get(i), depth + 1));
                }
            } else if (depth < 5 && !type.name().startsWith("java.")) {
                for (Field field : type.visibleFields()) {
                    if (budget <= 0 || children.size() == 16) break;
                    if (!field.isStatic() && !field.isSynthetic())
                        children.add(node(field.name(), object.getValue(field), depth + 1));
                }
            }
        } else if (value != null) {
            label = value.toString(); // PrimitiveValue in this VM; no invokeMethod on the target.
        }
        return Map.of("name", clip(name), "type", value == null ? "null" : clip(value.type().name()),
                "value", label, "children", children);
    }

    private List<?> stack() throws Exception {
        budget = 300;
        var frames = new ArrayList<Object>();
        for (var frame : thread.frames(0, Math.min(thread.frameCount(), 64))) {
            var loc = frame.location();
            if (frames.size() >= 24) break;
            if (!types.contains(loc.declaringType()) || loc.lineNumber() < 1) continue;
            var locals = new ArrayList<Object>();
            var globals = new ArrayList<Object>();
            if (budget > 0 && frame.thisObject() != null) locals.add(node("this", frame.thisObject(), 0));
            for (var v : frame.visibleVariables()) {
                if (budget <= 0 || locals.size() == 32) break;
                locals.add(node(v.name(), frame.getValue(v), 0));
            }
            for (var f : loc.declaringType().visibleFields()) {
                if (budget <= 0 || globals.size() == 32) break;
                if (f.isStatic() && !f.isSynthetic()) globals.add(node(f.name(), f.declaringType().getValue(f), 0));
            }
            frames.add(Map.of("line", loc.lineNumber(), "name", clip(loc.method().name()),
                    "locals", locals, "globals", globals));
        }
        return frames;
    }

    private void install(ReferenceType type) throws AbsentInformationException {
        for (int line : lines) {
            for (var loc : type.locationsOfLine(line))
                vm.eventRequestManager().createBreakpointRequest(loc).enable();
        }
    }

    private void prepared(ReferenceType type) throws AbsentInformationException {
        try {
            if (!type.sourceName().equals("solution.java")) return;
        } catch (AbsentInformationException ignored) {
            return;
        }
        types.add(type);
        if (!entered && type.name().equals("solution")) {
            for (var method : type.methodsByName("main", "([Ljava/lang/String;)V")) {
                if (method.isPublic() && method.isStatic() && method.location() != null)
                    vm.eventRequestManager().createBreakpointRequest(method.location()).enable();
            }
        }
        install(type);
    }

    private void pause(String why) throws Exception {
        var manager = vm.eventRequestManager();
        manager.deleteEventRequests(new ArrayList<>(manager.stepRequests()));
        emit(why, stack());
        String command;
        do command = commands.take(); while (command.startsWith("pause"));
        String[] parts = command.split(" ");
        turn = Integer.parseInt(parts[1]);
        lines.clear();
        manager.deleteEventRequests(new ArrayList<>(manager.breakpointRequests()));
        for (int i = 2; i < parts.length; i++) lines.add(Integer.parseInt(parts[i]));
        for (var type : types) install(type);
        if (!parts[0].equals("continue")) {
            int mode = switch (parts[0]) {
                case "into" -> StepRequest.STEP_INTO;
                case "out" -> StepRequest.STEP_OUT;
                case "over" -> StepRequest.STEP_OVER;
                default -> throw new IllegalArgumentException();
            };
            var request = manager.createStepRequest(thread, StepRequest.STEP_LINE, mode);
            excludeJdk(request::addClassExclusionFilter);
            request.addCountFilter(1);
            request.enable();
        }
    }

    private void run() throws Exception {
        launch();
        try {
            while (true) {
                var events = vm.eventQueue().remove(40);
                if (events == null) {
                    if (commands.poll() != null && entered) {
                        vm.suspend();
                        pause("pause");
                        vm.resume();
                    }
                    continue;
                }
                String reason = null;
                for (var event : events) {
                    if (event instanceof ClassPrepareEvent e) prepared(e.referenceType());
                    else if (event instanceof LocatableEvent e) {
                        thread = e.thread();
                        if (event instanceof ExceptionEvent) reason = "exception";
                        else if (event instanceof StepEvent) reason = "step";
                        else if (event instanceof BreakpointEvent && reason == null)
                            reason = entered ? "breakpoint" : "entry";
                    }
                }
                if (reason != null) {
                    entered = true;
                    pause(reason);
                }
                events.resume();
            }
        } catch (VMDisconnectedException end) {
            int status = child.waitFor();
            out.join();
            err.join();
            emit(bytes.get() > 65536 ? "OUTPUT_LIMIT" : status == 0 ? "DONE" : "RUNTIME_ERROR", List.of());
        }
    }
}
