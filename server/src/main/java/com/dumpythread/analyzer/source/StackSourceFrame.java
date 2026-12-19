package com.dumpythread.analyzer.source;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

record StackSourceFrame(String packageName, List<String> classes, String method, String filename, int line) {
    private static final String IDENTIFIER = "[A-Za-z_][A-Za-z0-9_]*";
    private static final Pattern FRAME = Pattern.compile(
            "((?:" + IDENTIFIER + "\\.)*)((?:" + IDENTIFIER + ")(?:\\$" + IDENTIFIER + ")*)\\.("
                    + IDENTIFIER + "|<init>)\\((" + IDENTIFIER + "\\.java):(\\d{1,9})\\)");

    static Optional<StackSourceFrame> parse(String text) {
        if (text.length() > 1024) return Optional.empty();
        int arguments = text.indexOf('(');
        if (arguments < 0) return Optional.empty();
        String frame = text.substring(text.lastIndexOf('/', arguments) + 1);
        var match = FRAME.matcher(frame);
        if (!match.matches()) return Optional.empty();

        List<String> classes = List.of(match.group(2).split("\\$"));
        String filename = match.group(4);
        int line = Integer.parseInt(match.group(5));
        if (!filename.equals(classes.getFirst() + ".java") || line < 1) return Optional.empty();

        String packagePrefix = match.group(1);
        String packageName = packagePrefix.isEmpty() ? "" : packagePrefix.substring(0, packagePrefix.length() - 1);
        return Optional.of(new StackSourceFrame(packageName, classes, match.group(3), filename, line));
    }

    String relativePath() {
        return packageName.isEmpty() ? filename : packageName.replace('.', '/') + "/" + filename;
    }
}
