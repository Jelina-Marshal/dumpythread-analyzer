package com.dumpythread.analyzer.source;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.Trees;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

record JavaSource(CompilationUnitTree unit, SourcePositions positions, List<String> lines) {
    static JavaSource parse(String filename, String text) throws IOException {
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var file = new SimpleJavaFileObject(URI.create("string:///" + filename), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return text;
            }
        };
        var compiler = ToolProvider.getSystemJavaCompiler();
        try (var files = compiler.getStandardFileManager(diagnostics, null, null)) {
            var task = (JavacTask) compiler.getTask(null, files, diagnostics, List.of("-proc:none"), null, List.of(file));
            CompilationUnitTree unit = task.parse().iterator().next();
            if (diagnostics.getDiagnostics().stream().anyMatch(note -> note.getKind() == Diagnostic.Kind.ERROR)) {
                return null;
            }
            return new JavaSource(unit, Trees.instance(task).getSourcePositions(), text.lines().toList());
        }
    }

    boolean matches(StackSourceFrame frame) {
        String packageName = unit.getPackageName() == null ? "" : unit.getPackageName().toString();
        if (!packageName.equals(frame.packageName()) || frame.line() > lines.size()) return false;

        List<? extends Tree> members = unit.getTypeDecls();
        for (String type : frame.classes()) {
            ClassTree match = members.stream().filter(ClassTree.class::isInstance).map(ClassTree.class::cast)
                    .filter(tree -> tree.getSimpleName().contentEquals(type)).findFirst().orElse(null);
            if (match == null) return false;
            members = match.getMembers();
        }

        return members.stream().filter(MethodTree.class::isInstance).map(MethodTree.class::cast)
                .anyMatch(method -> method.getName().contentEquals(frame.method()) && containsLine(method, frame.line()));
    }

    private boolean containsLine(MethodTree method, int line) {
        if (method.getBody() == null) return false;
        long start = positions.getStartPosition(unit, method.getBody());
        long end = positions.getEndPosition(unit, method.getBody());
        return start >= 0 && end > start && line >= unit.getLineMap().getLineNumber(start)
                && line <= unit.getLineMap().getLineNumber(end - 1);
    }

    List<SourceLine> excerpt(int line) {
        List<SourceLine> excerpt = new ArrayList<>();
        for (int number = Math.max(1, line - 3); number <= Math.min(lines.size(), line + 3); number++) {
            excerpt.add(new SourceLine(number, lines.get(number - 1)));
        }
        return List.copyOf(excerpt);
    }

    public record SourceLine(int number, String text) {}
}
