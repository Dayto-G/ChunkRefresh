package local.chunkrefresh;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;

/** A Paper build from PaperMC's download service. */
record PaperBuild(String version, int id, String channel, String url, String sha256) {
    private static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(20)).build();
    private static final Duration LONGEST_WAIT = Duration.ofMinutes(5);   // also for the download

    boolean stable() { return channel.equals("STABLE"); }

    String label() { return "Paper " + version + " build " + id + " (" + channel + ")"; }

    /** All Minecraft versions that Paper exists for, without release candidates. */
    static List<String> versions(String userAgent) throws IOException, InterruptedException {
        String json = ask("", userAgent);
        if (json == null) throw new IOException("PaperMC does not list its versions");
        return parseVersions(json);
    }

    static List<String> parseVersions(String json) {
        return JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("versions").asMap().values().stream()
            .flatMap(group -> group.getAsJsonArray().asList().stream()).map(JsonElement::getAsString)
            .filter(PaperChoice::isVersion).toList();
    }

    /** The newest STABLE build, or the newest build of any kind if none is stable. Null if there is no build. */
    static PaperBuild newest(String version, String userAgent) throws IOException, InterruptedException {
        String json = ask("/versions/" + version + "/builds", userAgent);
        return json == null ? null : pick(json, version);
    }

    /** What PaperMC answers, or null if it does not know that page. */
    private static String ask(String page, String userAgent) throws IOException, InterruptedException {
        HttpResponse<String> r;
        try {
            r = HTTP.send(request("https://fill.papermc.io/v3/projects/paper" + page, userAgent), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IOException("PaperMC cannot be reached", e);
        }
        if (r.statusCode() == 404) return null;
        if (r.statusCode() != 200) throw new IOException("PaperMC answered with HTTP " + r.statusCode());
        return r.body();
    }

    static PaperBuild pick(String json, String version) {
        PaperBuild best = null;
        for (JsonElement e : JsonParser.parseString(json).getAsJsonArray()) {
            JsonObject b = e.getAsJsonObject();
            JsonObject d = b.getAsJsonObject("downloads").getAsJsonObject("server:default");
            if (d == null) continue;
            PaperBuild x = new PaperBuild(version, b.get("id").getAsInt(), b.get("channel").getAsString(),
                d.get("url").getAsString(), d.getAsJsonObject("checksums").get("sha256").getAsString());
            if (best == null || (x.stable() != best.stable() ? x.stable() : x.id > best.id)) best = x;
        }
        return best;
    }

    void download(Path to, String userAgent) throws IOException, InterruptedException {
        Path tmp = to.resolveSibling(to.getFileName() + ".part");
        Files.createDirectories(to.getParent());
        HttpResponse<Path> r = HTTP.send(request(url, userAgent), HttpResponse.BodyHandlers.ofFile(tmp));
        if (r.statusCode() != 200 || !SafeFiles.sha256(tmp).equalsIgnoreCase(sha256)) {
            Files.delete(tmp);
            throw new IOException("the Paper download failed its check");
        }
        Files.move(tmp, to, StandardCopyOption.REPLACE_EXISTING);
    }

    private static HttpRequest request(String url, String userAgent) {
        return HttpRequest.newBuilder(URI.create(url)).header("User-Agent", userAgent).timeout(LONGEST_WAIT).build();
    }
}
