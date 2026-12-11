package mcai.extensions;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/** Immutable settings for one round, read once at countdown. */
record FireRingRules(int radius, int secondsPerBlock) {
    static final FireRingRules DEFAULT = new FireRingRules(150, 10);
    static final String FILE = ".mcai-hunger-game-settings.properties";
    private static final Pattern FORMAT = Pattern.compile("schemaVersion=1\\nradius=([0-9]+)\\nsecondsPerBlock=([0-9]+)\\n?");

    FireRingRules {
        if (radius < 1 || radius > 150 || secondsPerBlock < 1 || secondsPerBlock > 1500
            || radius * secondsPerBlock > 1500) throw new IllegalArgumentException("Invalid fire ring limits");
    }

    int durationSeconds() { return radius * secondsPerBlock; }

    int radiusAt(long elapsedSeconds) {
        return radius - (int) (Math.min(elapsedSeconds, durationSeconds()) / secondsPerBlock);
    }

    String durationText() {
        return String.format(Locale.ROOT, "%d:%02d", durationSeconds() / 60, durationSeconds() % 60);
    }

    static FireRingRules load(Path worldDirectory, Logger log) {
        Path file = worldDirectory.resolve(FILE);
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return DEFAULT;
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Not a regular file");
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = input.readNBytes(4097);
                if (bytes.length > 4096) throw new IOException("Settings file too large");
                var match = FORMAT.matcher(new String(bytes, StandardCharsets.UTF_8));
                if (!match.matches()) throw new IllegalArgumentException("Invalid settings format");
                return new FireRingRules(Integer.parseInt(match.group(1)), Integer.parseInt(match.group(2)));
            }
        } catch (IOException | IllegalArgumentException e) {
            log.warning("Hunger Game settings are unreadable or invalid; using the default fire ring for this round.");
            return DEFAULT;
        }
    }
}
