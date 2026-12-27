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

/** A Paper build from PaperMC's download service. */
record PaperBuild(String version, int id, String channel, String url, String sha256) {
    private static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(20)).build();

    boolean stable() { return channel.equals("STABLE"); }

    String label() { return "Paper " + version + " build " + id + " (" + channel + ")"; }

    /** The newest STABLE build, or the newest build of any kind if none is stable. */
    static PaperBuild newest(String version, String userAgent) throws IOException, InterruptedException {
        HttpResponse<String> r = HTTP.send(request("https://fill.papermc.io/v3/projects/paper/versions/" + version + "/builds", userAgent),
            HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() == 404) throw new IOException("Paper has no builds for " + version);
        if (r.statusCode() != 200) throw new IOException("PaperMC answered with HTTP " + r.statusCode());
        return pick(r.body(), version);
    }

    static PaperBuild pick(String json, String version) throws IOException {
        PaperBuild best = null;
        for (JsonElement e : JsonParser.parseString(json).getAsJsonArray()) {
            JsonObject b = e.getAsJsonObject();
            JsonObject d = b.getAsJsonObject("downloads").getAsJsonObject("server:default");
            if (d == null) continue;
            PaperBuild x = new PaperBuild(version, b.get("id").getAsInt(), b.get("channel").getAsString(),
                d.get("url").getAsString(), d.getAsJsonObject("checksums").get("sha256").getAsString());
            if (best == null || (x.stable() != best.stable() ? x.stable() : x.id > best.id)) best = x;
        }
        if (best == null) throw new IOException("Paper has no builds for " + version);
        return best;
    }

    void download(Path to, String userAgent) throws IOException, InterruptedException {
        Path tmp = to.resolveSibling(to.getFileName() + ".part");
        Files.createDirectories(to.getParent());
        HttpResponse<Path> r = HTTP.send(request(url, userAgent), HttpResponse.BodyHandlers.ofFile(tmp));
        if (r.statusCode() != 200 || !PendingUpdate.sha256(tmp).equalsIgnoreCase(sha256)) {
            Files.delete(tmp);
            throw new IOException("the Paper download failed its check");
        }
        Files.move(tmp, to, StandardCopyOption.REPLACE_EXISTING);
    }

    private static HttpRequest request(String url, String userAgent) {
        return HttpRequest.newBuilder(URI.create(url)).header("User-Agent", userAgent).build();
    }
}
