package com.dumpythread.analyzer.source;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class RepositorySource {
    private static final int MAX_SOURCE_BYTES = 128 * 1024;
    private static final int TIMEOUT_MILLIS = 2500;
    private static final Pattern REPOSITORY = Pattern.compile(
            "[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9_][A-Za-z0-9_.-]{0,99}");
    private static final Pattern COMMIT = Pattern.compile("[a-fA-F0-9]{40}");
    private static final Pattern SOURCE_ROOT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9_.-]*(?:/[A-Za-z0-9_-][A-Za-z0-9_.-]*)*");

    record Selection(boolean sample, String repository, String commit, String root) {
        static Selection create(boolean sample, String repository, String commit, String root) {
            if (sample) return new Selection(true, "", "", "");
            if (!REPOSITORY.matcher(repository).matches() || !COMMIT.matcher(commit).matches()
                    || root.length() > 160 || (!root.isEmpty() && !SOURCE_ROOT.matcher(root).matches())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Enter a public GitHub repository as owner/name, the full deployed commit SHA, and a relative Java source root.");
            }
            return new Selection(false, repository, commit, root);
        }

        String path(StackSourceFrame frame) {
            return root.isEmpty() ? frame.relativePath() : root + "/" + frame.relativePath();
        }

        String label() {
            return sample ? "Bundled Sample Source" : repository + " @ " + commit;
        }

        String lineUrl(String path, int line) {
            return sample ? null : "https://github.com/" + repository + "/blob/" + commit + "/" + path + "#L" + line;
        }
    }

    Optional<String> read(Selection selection, String path) throws IOException {
        if (selection.sample()) {
            try (var input = RepositorySource.class.getResourceAsStream("/sample-source/" + path)) {
                return input == null ? Optional.empty() : decode(input.readNBytes(MAX_SOURCE_BYTES + 1));
            }
        }
        var uri = URI.create("https://raw.githubusercontent.com/" + selection.repository() + "/"
                + selection.commit() + "/" + path);
        var connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setConnectTimeout(TIMEOUT_MILLIS);
        connection.setReadTimeout(TIMEOUT_MILLIS);
        connection.setInstanceFollowRedirects(false);
        try {
            int status = connection.getResponseCode();
            if (status == 404) return Optional.empty();
            if (status != 200) throw new IOException("Source host returned an unexpected status.");
            try (var input = connection.getInputStream()) {
                return decode(input.readNBytes(MAX_SOURCE_BYTES + 1));
            }
        } finally {
            connection.disconnect();
        }
    }

    private static Optional<String> decode(byte[] bytes) {
        return bytes.length > MAX_SOURCE_BYTES ? Optional.empty() : Optional.of(new String(bytes, StandardCharsets.UTF_8));
    }
}
