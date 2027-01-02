package dev.vklab.lab;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.function.UnaryOperator;

/** Host only. No network, credentials, Android framework, or APK installation. */
public final class GithubReleaseTest {
    private static final String PKG = "dev.vklab.lab.updatefixture";
    private static final String SIGNER = "a0".repeat(32);
    private static final String ARM = "arm64-v8a";
    private static final String X86 = "x86_64";
    private static final String BASE = GithubRelease.ASSETS;
    private static final byte[] APK = "synthetic bytes".getBytes(StandardCharsets.UTF_8);
    private static final String ENTRY = """
            {"assetId":2,"abi":"universal","size":%d,"sha256":"%s"}""".formatted(APK.length, hash(APK));
    private static final String DESCRIPTOR = """
            {"schema":1,"channel":"stable","packageName":"%s","versionCode":121,
             "versionName":"1.2.1","signerSha256":"%s","notes":"Update\\n说明","apks":[%s]}"""
            .formatted(PKG, SIGNER, ENTRY);

    private static String hash(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }

    private static String asset(long id, String name, byte[] bytes) {
        return """
                {"id":%d,"url":"%s%d","name":"%s","state":"uploaded","size":%d,"digest":"sha256:%s"}"""
                .formatted(id, BASE, id, name, bytes.length, hash(bytes));
    }

    private static class Fixture implements GithubRelease.Transport {
        final List<String> requests = new ArrayList<>();
        byte[] descriptor = DESCRIPTOR.getBytes(StandardCharsets.UTF_8);
        UnaryOperator<String> latest = s -> s;
        byte[] payload = APK;

        @Override public InputStream open(String url) throws IOException {
            requests.add(url);
            if (url.equals(GithubRelease.LATEST)) {
                String release = """
                        {"draft":false,"prerelease":false,"tag_name":"v1.2.1","body":null,"assets":[%s,%s,%s]}"""
                        .formatted(asset(1, "vicofun-update.json", descriptor),
                                asset(2, "misleading-arm64.apk", APK), asset(3, "other.apk", APK));
                return new ByteArrayInputStream(latest.apply(release).getBytes(StandardCharsets.UTF_8));
            }
            if (url.equals(BASE + 1)) return new ByteArrayInputStream(descriptor);
            if (url.equals(BASE + 2) || url.equals(BASE + 3)) {
                if (payload == null) throw new IOException("Offline");
                return new ByteArrayInputStream(payload);
            }
            throw new AssertionError("Unexpected request");
        }
    }

    private static int passed;
    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        passed++;
    }

    interface Action { void run() throws IOException; }
    private static void reject(String name, Action action) {
        try {
            action.run();
        } catch (IOException expected) {
            passed++;
            return;
        }
        throw new AssertionError("Accepted: " + name);
    }

    private static GithubRelease.Info lookup(Fixture source, long current, String... abis) throws IOException {
        return new GithubRelease(source).check(PKG, current, SIGNER.toUpperCase(), abis);
    }

    private static void badRelease(String key, String changed) {
        Fixture source = new Fixture();
        source.latest = json -> json.replace(key, changed);
        reject("latest " + changed, () -> lookup(source, 120, X86));
    }

    private static void badDescriptor(String key, String changed) {
        Fixture source = new Fixture();
        source.descriptor = DESCRIPTOR.replace(key, changed).getBytes(StandardCharsets.UTF_8);
        reject("descriptor " + changed, () -> lookup(source, 120, X86));
    }

    private static void metadata() throws IOException {
        Fixture source = new Fixture();
        GithubRelease.Info info = lookup(source, 120, X86);
        check(info.code() == 121 && info.version().equals("1.2.1") && info.packageName().equals(PKG)
                && info.signerSha256().equals(SIGNER) && info.abi().equals("universal")
                && info.notes().equals("Update\n说明") && info.url().equals(BASE + 2)
                && info.size() == APK.length && info.sha256().equals(hash(APK)), "metadata");
        check(source.requests.equals(List.of(GithubRelease.LATEST, BASE + 1)), "no automatic APK");
        check(lookup(source, 121, ARM) == null, "same version");
        check(lookup(source, 122, ARM) == null, "downgrade");
        reject("unsupported device", () -> lookup(source, 120, "armeabi-v7a"));
        source.descriptor = DESCRIPTOR.replace("universal", ARM).getBytes(StandardCharsets.UTF_8);
        reject("wrong ABI", () -> lookup(source, 120, X86));
        source.descriptor = DESCRIPTOR.replace(ENTRY, ENTRY.replace("universal", ARM) + ","
                + ENTRY.replace("universal", X86).replace("Id\":2", "Id\":3")).getBytes(StandardCharsets.UTF_8);
        check(lookup(source, 120, X86, ARM).url().equals(BASE + 3), "ABI preference");
        check(lookup(source, 120, ARM, X86).url().equals(BASE + 2), "inverted preference");

        badRelease("\"draft\":false", "\"draft\":true");
        badRelease("\"draft\":false", "\"draft\":\"false\"");
        badRelease("\"prerelease\":false", "\"prerelease\":true");
        badRelease("\"draft\":false", "\"draft\":true,\"draft\":false");
        badRelease("v1.2.1", "v1.2.0");
        badRelease("uploaded", "starter");
        badRelease("vicofun-update.json", "legacy.json");
        badRelease("other.apk", "vicofun-update.json");
        badRelease("\"id\":3", "\"id\":2");
        badRelease(BASE + 1, "https://other.invalid/1");
        badRelease(BASE + 2, BASE + 3);
        badRelease(BASE + 2, BASE + "2?next=x");
        badRelease("sha256:", "sha1:");
        badRelease(hash(APK), "f".repeat(64));
        badRelease(hash(new Fixture().descriptor), "a".repeat(64));
        badRelease("\"size\":" + APK.length + ",", "\"size\":1,");
        badDescriptor(PKG, PKG + ".wrong");
        badDescriptor(SIGNER, "f".repeat(64));
        badDescriptor("stable", "play");
        badDescriptor("stable", "beta");
        badDescriptor("\"schema\":1", "\"schema\":2");
        badDescriptor("\"schema\":1", "\"schema\":1,\"unrecognized\":false");
        badDescriptor("121", "121.0");
        badDescriptor("121", "121e0");
        badDescriptor("121", "\"121\"");
        badDescriptor("121", "0");
        badDescriptor("121", "-1");
        badDescriptor("121", "2100000001");
        badDescriptor("121", "9223372036854775808");
        badDescriptor("121", "121,\"versionCode\":121");
        badDescriptor("121", "121 /* comment */");
        badDescriptor("universal", "arm32");
        badDescriptor(ENTRY, "");
        badDescriptor(ENTRY, ENTRY + "," + ENTRY.replace("Id\":2", "Id\":3"));
        badDescriptor(ENTRY, ENTRY + "," + ENTRY.replace("universal", X86));
        badDescriptor("Id\":2", "Id\":1");
        badDescriptor("Id\":2", "Id\":999");
        badDescriptor(hash(APK), "z".repeat(64));
        badDescriptor(hash(APK), "0".repeat(64));
        badDescriptor("size\":" + APK.length, "size\":2000000001");
        badDescriptor("Update", "\\u202e");
        badDescriptor("Update", "a".repeat(2001));
        badDescriptor("Update", "a".repeat(32768));
        badDescriptor(DESCRIPTOR, DESCRIPTOR + "{}");
        badDescriptor(DESCRIPTOR, "[".repeat(100) + "]".repeat(100));
        source.descriptor = new byte[] {(byte) 0xc0, (byte) 0x80};
        reject("malformed UTF-8", () -> lookup(source, 120, X86));
        reject("offline check", () -> new GithubRelease(url -> { throw new IOException("offline"); })
                .check(PKG, 120, SIGNER, new String[] { X86 }));
    }

    private static void redirects() throws IOException {
        String cdn = "https://release-assets.githubusercontent.com";
        String path = "/github-production-release-asset/234/ab12-cdef?token=temporary";
        check(GithubRelease.redirect(cdn + path).equals(cdn + path), "allowed CDN");
        for (String uri : List.of(cdn.replace("https:", "http:") + path, cdn + ".invalid" + path,
                cdn + "@example.invalid" + path, cdn + ":444" + path, cdn + path + "#fragment",
                "//example.invalid/path", "https://github.com" + path, cdn + "/../" + path,
                cdn + "/github-production-release-asset/234/%2f", cdn + "/wrong/path", "bad uri"))
            reject("redirect " + uri, () -> GithubRelease.redirect(uri));
    }

    private static void downloads(File cache) throws IOException {
        Fixture source = new Fixture();
        GithubRelease.Info info = lookup(source, 120, X86);
        long[] done = {0};
        File file = new GithubRelease(source).download(info, cache, (n, total) -> {
            check(n <= total && total == APK.length, "bounded progress");
            done[0] = n;
        });
        check(done[0] == APK.length && Arrays.equals(Files.readAllBytes(file.toPath()), APK)
                && file.getParentFile().equals(cache), "verified payload");
        Files.delete(file.toPath());
        for (int length : new int[] {0, APK.length - 1, APK.length, APK.length + 1, 65537}) {
            source.payload = new byte[length];
            reject("corrupt length " + length, () -> new GithubRelease(source).download(info, cache, null));
        }
        source.payload = null;
        reject("offline download", () -> new GithubRelease(source).download(info, cache, null));
        GithubRelease cancelled = new GithubRelease(source);
        cancelled.cancel();
        reject("cancel before download", () -> cancelled.download(info, cache, null));
        GithubRelease[] running = new GithubRelease[1];
        running[0] = new GithubRelease(url -> new ByteArrayInputStream(APK) {
            @Override public int read(byte[] b, int off, int len) {
                running[0].cancel();
                return super.read(b, off, len);
            }
        });
        reject("cancel in download", () -> running[0].download(info, cache, null));
        GithubRelease.Info forged = new GithubRelease.Info(121, "1.2.1", PKG, SIGNER, X86, "",
                "https://example.invalid/download.apk", APK.length, hash(APK));
        reject("injected URL", () -> new GithubRelease(source).download(forged, cache, null));
        check(cache.list() != null && cache.list().length == 0, "no failed files");
    }

    private static void components(File cache) throws IOException {
        var source = new Fixture() {
            byte[] index;
            @Override public InputStream open(String url)throws IOException{
                if(url.equals(BASE+4)){requests.add(url);return new ByteArrayInputStream(index);}
                if(url.equals(BASE+7)){requests.add(url);return new ByteArrayInputStream(new byte[]{7});}
                return super.open(url);
            }
        };
        String[] ids={"runtime","tools","dsh"};
        String[] names={"VicoFun-Runtime-ARM64.apk","VicoFun-Tools-ARM64.apk","VicoFun-DSH-ARM64.apk"};
        int[] codes={15,1,2},wire={3,1,1};
        var assets=new ArrayList<String>();
        var rows=new ArrayList<String>();
        for(int i=0;i<ids.length;i++){
            byte[] bytes={(byte)(5+i)};
            assets.add(asset(5+i,names[i],bytes));
            rows.add("""
                {"id":"%s","assetId":%d,"packageName":"%s.%s","versionCode":%d,"versionName":"test",
                 "signerSha256":"%s","sha256":"%s","size":1,"abi":"arm64-v8a","protocol":%d,
                 "minHost":121,"maxHost":121,"requires":{},"distribution":"vicofun-signed"}"""
                .formatted(ids[i],5+i,PKG,ids[i],codes[i],SIGNER,hash(bytes),wire[i]));
        }
        String index="{\"schema\":1,\"hostSha256\":\""+hash(APK)+"\",\"runtimeSupport\":"+
                "{\"min\":11,\"max\":15,\"protocol\":3},\"components\":["+String.join(",",rows)+"]}";
        source.index=index.getBytes(StandardCharsets.UTF_8);
        source.latest=s->s.replace("]}",","+asset(4,"vicofun-components.json",source.index)+","+
            String.join(",",assets)+"]}");
        var service=new GithubRelease(source);
        var absent=new GithubRelease.InstalledRuntime(0,0);
        var arm=new String[]{ARM};
        var plan=service.inspect(PKG,SIGNER,arm).plan(121,"1.2.1",arm,3,absent);
        check(plan.offers().size()==2&&source.requests.size()==3,"ignore legacy Tools, metadata only");
        for(int i:List.of(0,2)){
            var offer=plan.offers().get(i==0?0:1);
            check(offer.packageName.equals(PKG+"."+ids[i])&&offer.protocol==wire[i]
                &&offer.code==codes[i]&&!offer.local()&&offer.url.equals(BASE+(5+i)),"registered "+ids[i]);
        }
        var file=plan.offers().get(1).download(cache,null);
        check(Arrays.equals(Files.readAllBytes(file.toPath()),new byte[]{7})
            &&source.requests.size()==4&&source.requests.get(3).equals(BASE+7),"only selected component");
        Files.delete(file.toPath());
        source.index=index.replace(rows.get(2),rows.get(2).replace("\"protocol\":1","\"protocol\":9"))
            .getBytes(StandardCharsets.UTF_8);
        check(service.inspect(PKG,SIGNER,arm).plan(121,"1.2.1",arm,3,absent).offers().size()==1,"unknown DSH wire");
        for(String old:List.of(rows.get(0).replace("\"versionCode\":15","\"versionCode\":14"),
                rows.get(0).replace("\"protocol\":3","\"protocol\":4"))){
            source.index=index.replace(rows.get(0),old).getBytes(StandardCharsets.UTF_8);
            var onlyDsh=service.inspect(PKG,SIGNER,arm).plan(121,"1.2.1",arm,3,absent).offers();
            check(onlyDsh.size()==1&&onlyDsh.get(0).kind==GithubRelease.Component.DSH,"skip old or incompatible Runtime");
        }
        source.index=index.replace(rows.get(1)+",","").getBytes(StandardCharsets.UTF_8);
        check(service.inspect(PKG,SIGNER,arm).plan(121,"1.2.1",arm,3,absent).offers().size()==2,"two-package menu");
        var installed=new GithubRelease.InstalledRuntime(15,3);
        var after=service.inspect(PKG,SIGNER,arm).plan(121,"1.2.1",arm,3,installed).offers();
        check(after.size()==1&&after.get(0).kind==GithubRelease.Component.DSH,"no same-version reinstall");
        source.index=index.replace(PKG+".dsh",PKG+".runtime").getBytes(StandardCharsets.UTF_8);
        reject("component substitution",()->service.inspect(PKG,SIGNER,arm).plan(121,"1.2.1",arm,3,absent));
        source.index=index.getBytes(StandardCharsets.UTF_8);
        assets.set(2,asset(7,"other.apk",new byte[]{7}));
        reject("unregistered filename",()->service.inspect(PKG,SIGNER,arm).plan(121,"1.2.1",arm,3,absent));
    }

    public static void main(String[] args) throws IOException {
        metadata();
        redirects();
        Path parent = Files.createDirectories(Path.of(args.length == 0 ? "build" : args[0]));
        Path cache = Files.createTempDirectory(parent, "github-test-");
        downloads(cache.toFile());
        components(cache.toFile());
        Files.delete(cache);
        System.out.println("GithubReleaseTest PASS " + passed + " offline assertions");
    }
}
