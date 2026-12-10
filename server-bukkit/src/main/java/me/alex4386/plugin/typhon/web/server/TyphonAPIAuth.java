package me.alex4386.plugin.typhon.web.server;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class TyphonAPIAuth {
    private final Set<String> tokens = new HashSet<>();
    /** Permission nodes of a configured token or user; one that is not here holds all of typhon.*. */
    private final Map<String, Set<String>> tokenPermissions = new ConcurrentHashMap<>(), userPermissions = new ConcurrentHashMap<>();
    private final List<String[]> basicCredentials = new ArrayList<>();
    private final Map<String, Long> tempTokens = new ConcurrentHashMap<>();
    private boolean issueTempTokenEnabled = true;
    private boolean allowAnonymous = false;

    public void setIssueTempTokenEnabled(boolean enabled) {
        this.issueTempTokenEnabled = enabled;
    }

    public boolean isIssueTempTokenEnabled() {
        return issueTempTokenEnabled;
    }

    public void setAllowAnonymous(boolean allowAnonymous) {
        this.allowAnonymous = allowAnonymous;
    }

    public boolean isAllowAnonymous() {
        return allowAnonymous;
    }

    public void addToken(String token) {
        tokens.add(token);
    }

    public void addBasicCredentials(String username, String password) {
        basicCredentials.add(new String[]{username, password});
    }

    public void clear() {
        tokens.clear();
        basicCredentials.clear();
        tokenPermissions.clear();
        userPermissions.clear();
        // Note: temp tokens are NOT cleared - they expire on their own
    }

    public boolean isConfigured() {
        if (!allowAnonymous) return true;
        return !tokens.isEmpty() || !basicCredentials.isEmpty() || !tempTokens.isEmpty();
    }

    public String createTempToken(long durationMs) {
        cleanExpiredTokens();
        String token = UUID.randomUUID().toString();
        tempTokens.put(token, System.currentTimeMillis() + durationMs);
        return token;
    }

    private void cleanExpiredTokens() {
        long now = System.currentTimeMillis();
        tempTokens.entrySet().removeIf(entry -> entry.getValue() < now);
    }

    public boolean authenticate(TyphonAPIRequest request) {
        cleanExpiredTokens();

        if (!isConfigured()) {
            return true;
        }

        String authHeader = request.getHeader("Authorization");
        if (authHeader == null || authHeader.isEmpty()) {
            return false;
        }

        if (authHeader.startsWith("Bearer ")) {
            String token = authHeader.substring(7).trim();
            if (tokens.contains(token)) {
                return true;
            }
            // Check temp tokens
            Long expiry = tempTokens.get(token);
            if (expiry != null && expiry > System.currentTimeMillis()) {
                return true;
            }
            return false;
        }

        if (authHeader.startsWith("Basic ")) {
            String encoded = authHeader.substring(6).trim();
            try {
                String decoded = new String(Base64.getDecoder().decode(encoded));
                String[] parts = decoded.split(":", 2);
                if (parts.length != 2) return false;
                String username = parts[0];
                String password = parts[1];
                for (String[] cred : basicCredentials) {
                    if (cred[0].equals(username) && cred[1].equals(password)) {
                        return true;
                    }
                }
            } catch (IllegalArgumentException e) {
                return false;
            }
        }

        return false;
    }

    /**
     * The permission nodes a request's credentials hold, or null for all of {@code typhon.*}:
     * temporary tokens and entries without a {@code permissions} list hold all.
     */
    public Set<String> permissions(TyphonAPIRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null) return null;
        if (header.startsWith("Bearer ")) return tokenPermissions.get(header.substring(7).trim());
        if (header.startsWith("Basic ")) {
            try {
                String[] parts = new String(Base64.getDecoder().decode(header.substring(6).trim())).split(":", 2);
                return userPermissions.get(parts[0]);
            } catch (IllegalArgumentException e) {
                return Set.of();
            }
        }
        return Set.of();
    }

    private static Set<String> nodes(Object list) {
        if (!(list instanceof List<?> l)) return null;
        Set<String> set = new HashSet<>();
        for (Object o : l) set.add(String.valueOf(o));
        return set;
    }

    @SuppressWarnings("unchecked")
    public void parseAuthConfig(List<?> authList) {
        clear();
        if (authList == null) return;

        for (Object entry : authList) {
            if (entry instanceof String) {
                addToken((String) entry);
            } else if (entry instanceof Map) {
                Map<String, Object> map = (Map<String, Object>) entry;
                Object token = map.get("token");
                Object username = map.get("username");
                Object password = map.get("password");
                Set<String> nodes = nodes(map.get("permissions"));
                if (token != null) {
                    addToken(token.toString());
                    if (nodes != null) tokenPermissions.put(token.toString(), nodes);
                }
                if (username != null && password != null) {
                    addBasicCredentials(username.toString(), password.toString());
                    if (nodes != null) userPermissions.put(username.toString(), nodes);
                }
            }
        }
    }
}
