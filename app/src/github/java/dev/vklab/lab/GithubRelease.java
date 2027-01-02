package dev.vklab.lab;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumMap;
import java.util.List;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** One serial, cancellable update attempt. The APK still needs independent local verification. */
final class GithubRelease {
    private static final String API = "https://api.github.com/repos/SeamusBao666/VulkanStudio/releases/";
    static final String LATEST = API + "latest";
    static final String ASSETS = API + "assets/";
    private static final String DESCRIPTOR = "vicofun-update.json";
    private static final int MAX_DESCRIPTOR = 32 * 1024;
    private static final long MAX_APK = 2_000_000_000L;
    private static final Set<String> SUPPORTED = Set.of("arm64-v8a", "x86_64");

    record Info(int code, String version, String packageName, String signerSha256, String abi,
                String notes, String url, long size, String sha256) {}
    interface Progress { void update(long done, long total); }
    interface Transport { InputStream open(String url) throws IOException; }
    interface Picked { InputStream open() throws IOException; }

    private final Transport transport;
    private volatile boolean cancelled;
    private volatile Call active;
    private volatile InputStream reading;

    GithubRelease() { transport = this::open; }
    GithubRelease(Transport transport) { this.transport = transport; }

    static final class NoRelease extends IOException {}

    void cancel() {
        cancelled = true;
        Call call = active;
        if (call != null) call.cancel();
        var input=reading;
        if(input!=null)try{input.close();}catch(IOException ignored){}
    }

    private void checkCancelled() throws InterruptedIOException {
        if (cancelled || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }

    // No repository login, shared cookie jar, analytics, or automatic redirects.
    private static final class Network {
        static final OkHttpClient CLIENT = new OkHttpClient.Builder()
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build();
    }

    private InputStream open(String url) throws IOException {
        boolean latest = LATEST.equals(url);
        for (int hop = 0; hop <= 1; hop++) {
            Request.Builder request = new Request.Builder().url(url)
                    .header("User-Agent", "VicoFun-Update")
                    .header("Accept-Encoding", "identity")
                    .header("Accept", latest ? "application/vnd.github+json" : "application/octet-stream");
            if (hop == 0) request.header("X-GitHub-Api-Version", "2026-03-10");
            Call call = Network.CLIENT.newCall(request.build());
            active = call;
            checkCancelled();
            call.timeout().timeout(latest ? 30 : 1200, TimeUnit.SECONDS);
            Response response = call.execute();
            if (response.code() == 200 && response.body() != null)
                return response.body().byteStream(); // closed by copy()
            try (response) {
                if (latest && response.code() == 404) throw new NoRelease();
                require(!latest && hop == 0 && response.code() == 302
                        && response.headers("Location").size() == 1);
                url = redirect(response.header("Location"));
            }
        }
        throw invalid();
    }

    static String redirect(String location) throws IOException {
        try {
            URI uri = new URI(location);
            require("https".equals(uri.getScheme())
                    && "release-assets.githubusercontent.com".equals(uri.getRawAuthority())
                    && uri.getRawFragment() == null
                    && uri.getRawPath().matches("/github-production-release-asset/[0-9]+/[a-zA-Z0-9_-]+"));
            return location;
        } catch (URISyntaxException bad) {
            throw invalid();
        }
    }

    Info check(String packageName, long installedCode, String signerSha256, String[] deviceAbis)
            throws IOException {
        Info host = inspect(packageName, signerSha256, deviceAbis).host();
        return host.code() > installedCode ? host : null;
    }

    // Keep the validated host and the exact asset table from one stable Release together.
    // A broken optional asset must not prevent the old host-only updater from working.
    final class Release {
        private final Info host;
        private final Map<Long, JsonObject> assets;
        private final Set<Long> used;
        private Release(Info info, Map<Long, JsonObject> rows, Set<Long> hostIds) {
            host=info; assets=rows; used=hostIds;
        }
        Info host() { return host; }
        private JsonObject unique(String filename) throws IOException {
            JsonObject found=null;
            for (var row:assets.entrySet()) {
                String name=string(row.getValue(),"name");
                if (!filename.equalsIgnoreCase(name)) continue;
                require(filename.equals(name) && found==null && !used.contains(row.getKey()));
                found=row.getValue();
            }
            return found;
        }

        private boolean matches(long installed, String version, String[] abis) {
            return host.code()==installed && host.version().equals(version)
                    && java.util.Arrays.asList(abis).contains("arm64-v8a");
        }

        // Existing releases only identified the Codex asset by name. Never guess its version.
        RuntimeOffer runtime(long installedHost, String installedVersion, String[] abis) throws IOException {
            if (!matches(installedHost,installedVersion,abis)) return null;
            var asset=unique(Component.RUNTIME.filename);
            return asset==null ? null : new RuntimeOffer(host,asset,Component.RUNTIME,0,null,0,0,installedHost,installedVersion);
        }

        // Check the *installed* pair before either upgrade. Return only the next safe step.
        // The v1 editor descriptor is unchanged so previous versions can still update.
        Plan plan(long installedHost, String installedVersion, String[] abis, int protocol,
                  InstalledRuntime installed) throws IOException {
            boolean upgrade=host.code()>installedHost;
            if (upgrade && installed.code()==0) return new Plan(Step.HOST,List.of());
            if (!upgrade && !matches(installedHost,installedVersion,abis)) return new Plan(Step.COMPONENTS,List.of());
            if (!java.util.Arrays.asList(abis).contains("arm64-v8a")) return new Plan(Step.BLOCKED,List.of());
            var index=unique("vicofun-components.json");
            if (index==null) {
                // Legacy metadata cannot promise that an installed runtime will survive a host upgrade.
                if (upgrade) return new Plan(Step.BLOCKED,List.of());
                var legacy=runtime(installedHost,installedVersion,abis);
                return new Plan(Step.COMPONENTS,legacy==null?List.of():List.of(legacy));
            }
            var data=readJson(assetUrl(index),positive(index,"size",MAX_DESCRIPTOR),digest(index));
            require(data.size()==4 && positive(data,"schema",1)==1 && host.sha256().equals(string(data,"hostSha256")));
            var target=object(data.get("runtimeSupport"));
            int low=code(target,"min"), high=code(target,"max"), wireTarget=code(target,"protocol");
            require(target.size()==3 && low<=high);
            boolean compatible=installed.code()>=low && installed.code()<=high && installed.protocol()==wireTarget;
            if (upgrade && compatible) return new Plan(Step.HOST,List.of());
            var rows=array(data,"components");
            require(rows.size()<=Component.values().length);
            var seen=new HashSet<Component>();
            var hashes=new HashSet<String>();
            var offers=new EnumMap<Component,RuntimeOffer>(Component.class);
            for (var element:rows) {
                var row=object(element);
                var kind=switch(string(row,"id")) {
                    case "runtime" -> Component.RUNTIME;
                    case "tools" -> Component.TOOLS;
                    case "dsh" -> Component.DSH;
                    default -> throw invalid();
                };
                var asset=unique(kind.filename);
                require(row.size()==14 && seen.add(kind) && asset!=null
                        && asset==assets.get(positive(row,"assetId",Long.MAX_VALUE))
                        && (host.packageName()+kind.suffix).equals(string(row,"packageName"))
                        && host.signerSha256().equals(string(row,"signerSha256"))
                        && "vicofun-signed".equals(string(row,"distribution"))
                        && positive(row,"size",MAX_APK)==positive(asset,"size",MAX_APK)
                        && digest(asset).equals(string(row,"sha256")) && hashes.add(digest(asset)));
                int code=code(row,"versionCode"), min=code(row,"minHost"), max=code(row,"maxHost");
                int wire=code(row,"protocol");
                String version=string(row,"versionName");
                var deps=object(row.get("requires"));
                boolean tools=kind==Component.TOOLS,dsh=kind==Component.DSH;
                int runtime=tools && deps.size()>0 ? code(deps,"runtime") : 0;
                require(min<=max && version.matches("[0-9A-Za-z][0-9A-Za-z._+-]{0,63}")
                        && (tools ? deps.size()==0 || deps.size()==1 && runtime>=14 : deps.size()==0 && code>=(dsh?2:11)));
                if (installedHost<min || installedHost>max || host.code()<min || host.code()>max
                        || !"arm64-v8a".equals(string(row,"abi"))) continue;
                if (tools) {
                    if (upgrade || wire!=TOOLS_PROTOCOL || runtime>0 && (!compatible || installed.code()<runtime)) continue;
                } else if (dsh) {
                    if (upgrade || wire!=DSH_PROTOCOL || code!=2) continue;
                } else if (code<low || code>high || wire!=wireTarget || wire!=protocol || code<=installed.code())
                    continue;
                offers.put(kind,new RuntimeOffer(host,asset,kind,code,version,wire,runtime,installedHost,installedVersion));
            }
            if (upgrade) return new Plan(offers.isEmpty()?Step.BLOCKED:Step.RUNTIME_FIRST,List.copyOf(offers.values()));
            return new Plan(Step.COMPONENTS,List.copyOf(offers.values()));
        }
    }

    private static int code(JsonObject row,String key)throws IOException {
        return (int)positive(row,key,2_100_000_000L);
    }
    record InstalledRuntime(long code,int protocol) {}
    enum Step { HOST, COMPONENTS, RUNTIME_FIRST, BLOCKED }
    record Plan(Step step,List<RuntimeOffer> offers) {}
    static final int TOOLS_PROTOCOL=1,DSH_PROTOCOL=1;
    enum Component {
        RUNTIME(".runtime","VicoFun-Runtime-ARM64.apk"),
        TOOLS(".tools","VicoFun-Tools-ARM64.apk"),
        DSH(".dsh","VicoFun-DSH-ARM64.apk");
        final String suffix,filename;
        Component(String suffix,String filename){this.suffix=suffix;this.filename=filename;}
    }
    final class RuntimeOffer {
        final Info host;
        final Component kind;
        final String packageName, url, sha, version, abi;
        private final Picked picked;
        final int code, protocol, minRuntime;
        final long size, localCode;
        final String localVersion;
        private RuntimeOffer(Info origin, JsonObject asset, Component type, int code, String version,
                             int protocol, int minRuntime, long localCode, String localVersion) throws IOException {
            this.localCode=localCode; this.localVersion=localVersion;
            host=origin; kind=type; packageName=origin.packageName()+type.suffix;
            url=assetUrl(asset); size=positive(asset,"size",MAX_APK); sha=digest(asset);
            abi="arm64-v8a";picked=null;
            require(!sha.equals(host.sha256()));
            this.code=code; this.version=version; this.protocol=protocol; this.minRuntime=minRuntime;
        }
        // Only a host-bundled digest can authorize a user-selected stream. No URL fallback.
        RuntimeOffer(Info local,Component type,int code,String version,int protocol,long bytes,
                     String digest,Picked input)throws IOException{
            require(input!=null&&code>0&&protocol>0&&bytes>0&&bytes<=MAX_APK&&local.code()>0
                    &&("arm64-v8a".equals(local.abi())||type==Component.DSH&&"x86_64".equals(local.abi())));
            host=local;kind=type;packageName=local.packageName()+type.suffix;
            localCode=local.code();localVersion=local.version();
            url=null;size=bytes;sha=sha256(digest);abi=local.abi();picked=input;
            this.code=code;this.version=version;this.protocol=protocol;minRuntime=0;
        }
        boolean local(){return picked!=null;}
        boolean offered(long installed, long runtime) {
            // Legacy releases cannot establish an upgrade before download. Offer only on absence.
            return installed>=0 && (installed==0 || code>installed) && runtime>=minRuntime;
        }
        // This method is called only after an explicit user action.
        File download(File cache, Progress progress) throws IOException {
            return local()?transfer(picked,size,sha,cache,progress):transfer(url,size,sha,cache,progress);
        }
    }

    Release inspect(String packageName, String signerSha256, String[] deviceAbis) throws IOException {
        JsonObject release = readJson(LATEST, 512 * 1024, null);
        require(new JsonPrimitive(false).equals(release.get("draft"))
                && new JsonPrimitive(false).equals(release.get("prerelease")));
        Map<Long, JsonObject> assets = new HashMap<>();
        JsonObject descriptor = null;
        for (JsonElement element : array(release, "assets")) {
            JsonObject asset = object(element);
            long id = positive(asset, "id", Long.MAX_VALUE);
            require(assets.put(id, asset) == null);
            if (DESCRIPTOR.equals(string(asset, "name"))) {
                require(descriptor == null);
                descriptor = asset;
            }
        }
        require(descriptor != null);
        String url = assetUrl(descriptor);
        long size = positive(descriptor, "size", MAX_DESCRIPTOR);
        JsonObject manifest = readJson(url, size, digest(descriptor));
        require(manifest.size() == 8 && positive(manifest, "schema", 1) == 1
                && "stable".equals(string(manifest, "channel"))
                && packageName.equals(string(manifest, "packageName")));
        int code = (int) positive(manifest, "versionCode", 2_100_000_000L);
        String version = string(manifest, "versionName");
        String signer = sha256(string(manifest, "signerSha256"));
        String notes = string(manifest, "notes");
        require(version.matches("[0-9A-Za-z][0-9A-Za-z._+-]{0,63}")
                && ("v" + version).equals(string(release, "tag_name"))
                && signer.equalsIgnoreCase(signerSha256)
                && notes.length() <= 2000 && !notes.matches("(?s).*[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\x7f\\u202a-\\u202e\\u2066-\\u2069].*"));

        Map<String, Info> choices = new HashMap<>();
        Set<Long> used = new HashSet<>();
        for (JsonElement element : array(manifest, "apks")) {
            JsonObject entry = object(element);
            long id = positive(entry, "assetId", Long.MAX_VALUE);
            JsonObject asset = assets.get(id);
            String abi = string(entry, "abi");
            String sha = sha256(string(entry, "sha256"));
            long bytes = positive(entry, "size", MAX_APK);
            require(entry.size() == 4 && asset != null && asset != descriptor && used.add(id)
                    && ("universal".equals(abi) || SUPPORTED.contains(abi))
                    && bytes == positive(asset, "size", MAX_APK) && sha.equals(digest(asset)));
            Info choice = new Info(code, version, packageName, signer, abi, notes, assetUrl(asset), bytes, sha);
            require(choices.put(abi, choice) == null);
        }
        Info selected = null;
        for (String abi : deviceAbis) {
            if (!SUPPORTED.contains(abi)) continue;
            selected = choices.getOrDefault(abi, choices.get("universal"));
            if (selected != null) break;
        }
        require(selected != null);
        checkCancelled();
        return new Release(selected,assets,used);
    }

    private static String assetUrl(JsonObject asset) throws IOException {
        String expected = ASSETS + positive(asset, "id", Long.MAX_VALUE);
        require("uploaded".equals(string(asset, "state")) && expected.equals(string(asset, "url")));
        return expected;
    }

    private static String digest(JsonObject asset) throws IOException {
        String digest = string(asset, "digest");
        require(digest.startsWith("sha256:"));
        return sha256(digest.substring(7));
    }

    private static String sha256(String hex) throws IOException {
        require(hex.matches("[0-9a-f]{64}"));
        return hex;
    }

    /** Use a dedicated app-private cache directory. Caller owns a successful file until installation. */
    File download(Info info, File directory, Progress progress) throws IOException {
        return transfer(info.url(),info.size(),info.sha256(),directory,progress);
    }
    private File transfer(String url,long size,String sha,File directory,Progress progress) throws IOException {
        require(url.startsWith(ASSETS) && url.substring(ASSETS.length()).matches("[1-9][0-9]{0,18}")
                && size>0 && size<=MAX_APK);
        return transfer(()->transport.open(url),size,sha,directory,progress);
    }
    private File transfer(Picked input,long size,String sha,File directory,Progress progress) throws IOException {
        sha256(sha);
        checkCancelled();
        Path cache = Files.createDirectories(directory.toPath());
        require(!Files.isSymbolicLink(cache));
        Path temp = Files.createTempFile(cache, "vicofun-update-", ".apk");
        boolean success = false;
        try {
            try (OutputStream out = Files.newOutputStream(temp, LinkOption.NOFOLLOW_LINKS)) {
                copy(input, out, size, sha, progress);
            }
            checkCancelled();
            success = true;
            return temp.toFile();
        } finally {
            if (!success) Files.deleteIfExists(temp);
        }
    }

    // Enforce the actual byte count regardless of Content-Length, even for chunked responses.
    private void copy(Picked source, OutputStream out, long limit, String expected, Progress progress)
            throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        checkCancelled();
        long count = 0;
        long tick = System.nanoTime();
        try (InputStream in = source.open()) {
            require(in!=null);
            if(active==null)reading=in; // A network Call owns cancellation of its socket.
            byte[] buffer = new byte[65536];
            while (true) {
                checkCancelled();
                int read = in.read(buffer);
                if (read == -1) break;
                count += read;
                require(read > 0 && count <= limit);
                out.write(buffer, 0, read);
                digest.update(buffer, 0, read);
                long now = System.nanoTime();
                if (progress != null && count < limit && now - tick >= 100_000_000L) {
                    progress.update(count, limit);
                    tick = now;
                }
            }
        } finally {
            reading=null;
            active = null;
        }
        checkCancelled();
        if (expected != null) {
            require(count == limit);
            byte[] actual = digest.digest();
            for (int i = 0; i < actual.length; i++)
                require((actual[i] & 255) == Integer.parseInt(expected.substring(2 * i, 2 * i + 2), 16));
        }
        if (progress != null) progress.update(count, limit);
    }

    private JsonObject readJson(String url, long limit, String expected) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        copy(()->transport.open(url), bytes, limit, expected, null);
        String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            reader.setStrictness(Strictness.STRICT);
            JsonObject result = object(value(reader, 0));
            require(reader.peek() == JsonToken.END_DOCUMENT);
            return result;
        } catch (IllegalStateException | NumberFormatException bad) {
            throw invalid();
        }
    }

    // Gson's tree parser permits duplicate keys and primitive coercions. Keep strict wire types.
    private static JsonElement value(JsonReader reader, int depth) throws IOException {
        require(depth <= 16);
        switch (reader.peek()) {
            case BEGIN_OBJECT:
                JsonObject object = new JsonObject();
                reader.beginObject();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    require(!object.has(name));
                    object.add(name, value(reader, depth + 1));
                }
                reader.endObject();
                return object;
            case BEGIN_ARRAY:
                JsonArray array = new JsonArray();
                reader.beginArray();
                while (reader.hasNext()) array.add(value(reader, depth + 1));
                reader.endArray();
                return array;
            case STRING:
                String s = reader.nextString();
                require(StandardCharsets.UTF_8.newEncoder().canEncode(s));
                return new JsonPrimitive(s);
            case NUMBER:
                String n = reader.nextString();
                require(n.matches("0|[1-9][0-9]{0,18}"));
                return new JsonPrimitive(Long.parseLong(n));
            case BOOLEAN:
                return new JsonPrimitive(reader.nextBoolean());
            case NULL:
                reader.nextNull();
                return JsonNull.INSTANCE;
            default:
                throw invalid();
        }
    }

    private static JsonObject object(JsonElement element) throws IOException {
        require(element != null && element.isJsonObject());
        return element.getAsJsonObject();
    }

    private static JsonArray array(JsonObject object, String key) throws IOException {
        require(object.has(key) && object.get(key).isJsonArray());
        return object.getAsJsonArray(key);
    }

    private static String string(JsonObject object, String key) throws IOException {
        JsonElement value = object.get(key);
        require(value instanceof JsonPrimitive && value.getAsJsonPrimitive().isString());
        return value.getAsString();
    }

    private static long positive(JsonObject object, String key, long max) throws IOException {
        JsonElement value = object.get(key);
        require(value instanceof JsonPrimitive && value.getAsJsonPrimitive().isNumber());
        long number = value.getAsLong();
        require(number > 0 && number <= max);
        return number;
    }

    private static IOException invalid() { return new IOException("Invalid update response"); }
    private static void require(boolean ok) throws IOException { if (!ok) throw invalid(); }
}
