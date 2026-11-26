package dev.slotsync;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Function;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

/** Bounded keyset browsing. Cursors select positions; SQL always enforces access. */
public final class Browse {
    private Browse() {}
    public static String text(String value) {
        if (value == null) return "";
        if (value.length() > 100 || value.chars().anyMatch(Character::isISOControl)) throw invalid();
        return value.trim();
    }
    public static void limit(int value) { if (value < 1 || value > 100) throw invalid(); }
    public static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid list filter or cursor");
    }
    private static String scope(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    public static String position(String cursor, String query) {
        if (cursor == null) return null;
        try {
            if (cursor.isEmpty() || cursor.length() > 512 || !cursor.matches("[A-Za-z0-9_-]+")) throw invalid();
            String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            String prefix = scope(query) + "\n";
            if (!decoded.startsWith(prefix)) throw invalid();
            return decoded.substring(prefix.length());
        } catch (IllegalArgumentException e) { throw invalid(); }
    }
    public static <T> ResponseEntity<List<T>> response(List<T> rows, int limit, String query, Function<T,String> key) {
        boolean more = rows.size() > limit;
        List<T> page = List.copyOf(rows.subList(0, Math.min(limit, rows.size())));
        var response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        if (more) response.header("X-Next-Cursor", Base64.getUrlEncoder().withoutPadding().encodeToString(
                (scope(query) + "\n" + key.apply(page.getLast())).getBytes(StandardCharsets.UTF_8)));
        return response.body(page);
    }
}
