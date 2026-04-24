import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class Main {

    private static final String BASE_URL = "https://devapigw.vidalhealthtpa.com/srm-quiz-task";
    private static final String REG_NO = "RA2311003020045";
    private static final int TOTAL_POLLS = 10;
    private static final long DELAY_MS = 5000L;
    private static final int SUBMIT_MAX_RETRIES = 2;
    private static final long SUBMIT_RETRY_DELAY_MS = 2000L;

    static class Event {
        final String roundId;
        final String participant;
        final int score;

        Event(String roundId, String participant, int score) {
            this.roundId = roundId;
            this.participant = participant;
            this.score = score;
        }

        String dedupKey() {
            return roundId + "|" + participant;
        }
    }

    static class LeaderboardEntry {
        final String participant;
        final int totalScore;

        LeaderboardEntry(String participant, int totalScore) {
            this.participant = participant;
            this.totalScore = totalScore;
        }
    }

    static class ApiResponse {
        final int statusCode;
        final String body;

        ApiResponse(int statusCode, String body) {
            this.statusCode = statusCode;
            this.body = body;
        }
    }

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    public static void main(String[] args) {
        try {
            new Main().run();
        } catch (Exception e) {
            System.err.println("Fatal error: " + e.getMessage());
            e.printStackTrace();
        }
    }

    private void run() throws Exception {
        Set<String> seenKeys = new HashSet<>();
        Map<String, Integer> scoreByParticipant = new HashMap<>();

        for (int poll = 0; poll < TOTAL_POLLS; poll++) {
            System.out.println("Polling index " + poll + " ...");
            try {
                ApiResponse response = fetchPoll(poll);
                if (response.statusCode >= 200 && response.statusCode < 300) {
                    List<Event> events = parseEvents(response.body);
                    int newCount = 0;
                    int dupCount = 0;
                    for (Event ev : events) {
                        if (seenKeys.add(ev.dedupKey())) {
                            scoreByParticipant.merge(ev.participant, ev.score, Integer::sum);
                            newCount++;
                        } else {
                            dupCount++;
                        }
                    }
                    System.out.println("  -> events received: " + events.size()
                            + " (new: " + newCount + ", duplicates ignored: " + dupCount + ")");
                } else {
                    System.err.println("  -> API failed with status " + response.statusCode
                            + ": " + response.body);
                }
            } catch (Exception e) {
                System.err.println("  -> Error during poll " + poll + ": " + e.getMessage());
            }

            if (poll < TOTAL_POLLS - 1) {
                Thread.sleep(DELAY_MS);
            }
        }

        List<LeaderboardEntry> leaderboard = buildLeaderboard(scoreByParticipant);
        int totalScore = leaderboard.stream().mapToInt(e -> e.totalScore).sum();

        System.out.println();
        System.out.println("=========== LEADERBOARD ===========");
        int rank = 1;
        for (LeaderboardEntry entry : leaderboard) {
            System.out.printf("%d. %-20s %d%n", rank++, entry.participant, entry.totalScore);
        }
        System.out.println("===================================");
        System.out.println("Total Score: " + totalScore);
        System.out.println();

        System.out.println("Submitting leaderboard...");
        ApiResponse submitResponse = submitLeaderboardWithRetry(leaderboard);

        System.out.println();
        System.out.println("=========== SUBMISSION RESULT ===========");
        System.out.println("Status code : " + submitResponse.statusCode);
        System.out.println("Response body:");
        System.out.println(submitResponse.body == null ? "" : submitResponse.body);
        System.out.println("=========================================");

        if (submitResponse.body == null || !submitResponse.body.contains("\"isCorrect\":true")
                && !submitResponse.body.contains("\"isCorrect\": true")) {
            System.out.println("WARNING: Response does not contain \"isCorrect\": true. "
                    + "Please verify the submission carefully.");
        } else {
            System.out.println("Submission acknowledged as correct.");
        }
    }

    private ApiResponse fetchPoll(int poll) throws Exception {
        String url = BASE_URL + "/quiz/messages?regNo=" + urlEncode(REG_NO) + "&poll=" + poll;
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        return new ApiResponse(response.statusCode(), response.body());
    }

    private ApiResponse submitLeaderboardWithRetry(List<LeaderboardEntry> leaderboard) throws Exception {
        String body = buildSubmitJson(REG_NO, leaderboard);

        System.out.println("Submitting JSON:");
        System.out.println(body);

        ApiResponse last = null;
        int totalAttempts = SUBMIT_MAX_RETRIES + 1;
        for (int attempt = 1; attempt <= totalAttempts; attempt++) {
            System.out.println("POST attempt " + attempt + " of " + totalAttempts + " ...");
            try {
                last = submitOnce(body);
                System.out.println("  -> received status " + last.statusCode);
                if (last.statusCode == 200 || last.statusCode == 201) {
                    return last;
                }
                System.err.println("  -> non-success status. Response body: "
                        + (last.body == null ? "" : last.body));
            } catch (Exception e) {
                System.err.println("  -> request failed: " + e.getMessage());
                last = new ApiResponse(-1, "Exception: " + e.getMessage());
            }

            if (attempt < totalAttempts) {
                System.out.println("  -> retrying in " + (SUBMIT_RETRY_DELAY_MS / 1000) + " second(s)...");
                Thread.sleep(SUBMIT_RETRY_DELAY_MS);
            }
        }
        return last;
    }

    private ApiResponse submitOnce(String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(BASE_URL + "/quiz/submit"))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        return new ApiResponse(response.statusCode(), response.body());
    }

    private List<LeaderboardEntry> buildLeaderboard(Map<String, Integer> scores) {
        List<LeaderboardEntry> list = new ArrayList<>();
        for (Map.Entry<String, Integer> e : scores.entrySet()) {
            list.add(new LeaderboardEntry(e.getKey(), e.getValue()));
        }
        list.sort(Comparator
                .comparingInt((LeaderboardEntry e) -> e.totalScore).reversed()
                .thenComparing(e -> e.participant));
        return list;
    }

    private static final Pattern EVENT_PATTERN = Pattern.compile(
            "\\{\\s*" +
                    "(?:\"roundId\"\\s*:\\s*\"(?<r1>[^\"]*)\"|\"participant\"\\s*:\\s*\"(?<p1>[^\"]*)\"|\"score\"\\s*:\\s*(?<s1>-?\\d+))\\s*,\\s*" +
                    "(?:\"roundId\"\\s*:\\s*\"(?<r2>[^\"]*)\"|\"participant\"\\s*:\\s*\"(?<p2>[^\"]*)\"|\"score\"\\s*:\\s*(?<s2>-?\\d+))\\s*,\\s*" +
                    "(?:\"roundId\"\\s*:\\s*\"(?<r3>[^\"]*)\"|\"participant\"\\s*:\\s*\"(?<p3>[^\"]*)\"|\"score\"\\s*:\\s*(?<s3>-?\\d+))\\s*" +
                    "\\}"
    );

    private List<Event> parseEvents(String json) {
        List<Event> events = new ArrayList<>();
        if (json == null) return events;

        int idx = json.indexOf("\"events\"");
        if (idx < 0) return events;
        int arrStart = json.indexOf('[', idx);
        if (arrStart < 0) return events;
        int depth = 0;
        int arrEnd = -1;
        for (int i = arrStart; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '[') depth++;
            else if (c == ']') {
                depth--;
                if (depth == 0) {
                    arrEnd = i;
                    break;
                }
            }
        }
        if (arrEnd < 0) return events;

        String arrayPart = json.substring(arrStart, arrEnd + 1);
        Matcher m = EVENT_PATTERN.matcher(arrayPart);
        while (m.find()) {
            String roundId = firstNonNull(m.group("r1"), m.group("r2"), m.group("r3"));
            String participant = firstNonNull(m.group("p1"), m.group("p2"), m.group("p3"));
            String scoreStr = firstNonNull(m.group("s1"), m.group("s2"), m.group("s3"));
            if (roundId != null && participant != null && scoreStr != null) {
                try {
                    events.add(new Event(roundId, participant, Integer.parseInt(scoreStr)));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return events;
    }

    private static String firstNonNull(String... vals) {
        for (String v : vals) if (v != null) return v;
        return null;
    }

    private String buildSubmitJson(String regNo, List<LeaderboardEntry> leaderboard) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"regNo\":\"").append(escapeJson(regNo)).append("\",");
        sb.append("\"leaderboard\":[");
        for (int i = 0; i < leaderboard.size(); i++) {
            LeaderboardEntry e = leaderboard.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"participant\":\"").append(escapeJson(e.participant)).append("\",");
            sb.append("\"totalScore\":").append(e.totalScore).append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String escapeJson(String s) {
        StringBuilder out = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':  out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n");  break;
                case '\r': out.append("\\r");  break;
                case '\t': out.append("\\t");  break;
                default:
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
            }
        }
        return out.toString();
    }

    private static String urlEncode(String s) {
        return java.net.URLEncoder.encode(s, java.nio.charset.StandardCharsets.UTF_8);
    }
}