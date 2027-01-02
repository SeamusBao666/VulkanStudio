package dev.vklab.lab;

import com.android.apksig.ApkVerifier;
import com.android.apksig.apk.ApkUtils;
import com.android.apksig.internal.apk.AndroidBinXmlParser;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.zip.ZipFile;

/** Same preflight for downloaded and cached APKs. Installed identity comes from PackageManager. */
final class UpdateApk {
    private static final int MAX_MANIFEST = 1024 * 1024;

    static void verify(File apk, GithubRelease.Info info, String installedPackage, long installedCode,
                       String installedSignerSha256, String[] supportedAbis, int sdk) throws IOException {
        try {
            require(installedPackage.equals(info.packageName()), "package");
            require(installedCode > 0 && info.code() > installedCode && info.code() <= 2_100_000_000, "upgrade");
            require(installedSignerSha256.equals(info.signerSha256()), "signer");
            Set<String> expected = switch (info.abi()) {
                case "universal" -> Set.of("arm64-v8a", "x86_64");
                case "arm64-v8a", "x86_64" -> Set.of(info.abi());
                default -> throw new IOException("APK ABI");
            };
            require(!Collections.disjoint(expected, Arrays.asList(supportedAbis)), "ABI");
            verifyFile(apk,info.size(),info.sha256());
            try (var zip = new ZipFile(apk)) {
                byte[] xml=verifiedXml(apk,zip,installedSignerSha256,sdk);
                verifyManifest(ByteBuffer.wrap(xml), info, sdk);
                verifyLibraries(zip, expected, "libnative_runner.so");
            }
        } catch (IOException error) {
            throw error;
        } catch (Exception malformed) {
            throw new IOException("Invalid APK", malformed);
        }
    }

    static void verifyFile(File apk,long size,String sha) throws IOException {
        require(Files.isRegularFile(apk.toPath(),LinkOption.NOFOLLOW_LINKS)
                && size>0 && size==apk.length(),"size");
        require(digest(apk).equals(sha),"digest");
    }
    static byte[] verifiedXml(File apk,ZipFile zip,String installedSignerSha256,int sdk) throws Exception {
        byte[] xml=readManifest(zip);
        // Verify the full archive under this device's platform rules, before trusting its contents.
        var result = new ApkVerifier.Builder(apk).setMinCheckedPlatformVersion(sdk)
                .setMaxCheckedPlatformVersion(sdk).build().verify();
        require(result.isVerified() && (result.isVerifiedUsingV2Scheme()
                || result.isVerifiedUsingV3Scheme() || result.isVerifiedUsingV31Scheme()), "signature");
        var certs = result.getSignerCertificates();
        var lineage = result.getSigningCertificateLineage();
        require(certs.size() == 1 && (lineage == null || lineage.size() == 1)
                && installedSignerSha256.equals(sha256(certs.get(0).getEncoded())), "signer");

        return xml;
    }

    private static byte[] readManifest(ZipFile zip) throws IOException {
        byte[] xml = null;
        var entries = zip.entries();
        while (entries.hasMoreElements()) {
            var entry = entries.nextElement();
            if (!"AndroidManifest.xml".equals(entry.getName())) continue;
            require(xml == null && entry.getSize() > 0 && entry.getSize() <= MAX_MANIFEST, "manifest");
            try (var in = zip.getInputStream(entry)) {
                xml = in.readNBytes(MAX_MANIFEST + 1);
                require(xml.length == entry.getSize(), "manifest");
            }
        }
        require(xml != null, "manifest");
        return xml;
    }

    private static void verifyManifest(ByteBuffer xml, GithubRelease.Info info, int sdk) throws Exception {
        require(info.packageName().equals(ApkUtils.getPackageNameFromBinaryAndroidManifest(xml.duplicate())), "package");
        require(info.code() == ApkUtils.getLongVersionCodeFromBinaryAndroidManifest(xml.duplicate()), "versionCode");
        require(ApkUtils.getMinSdkVersionFromBinaryAndroidManifest(xml.duplicate()) <= sdk, "minSdk");

        // Pinned apksig's public ApkUtils has no versionName or split accessor.
        var parser = new AndroidBinXmlParser(xml);
        boolean named = false;
        for (int e = parser.next(); e != AndroidBinXmlParser.EVENT_END_DOCUMENT; e = parser.next()) {
            if (e != AndroidBinXmlParser.EVENT_START_ELEMENT) continue;
            require(!"uses-split".equals(parser.getName()), "split");
            if (parser.getDepth() != 1) continue;
            require("manifest".equals(parser.getName()) && parser.getNamespace().isEmpty(), "manifest");
            for (int i = 0; i < parser.getAttributeCount(); i++) {
                switch (parser.getAttributeName(i)) {
                    case "split", "configForSplit", "requiredSplitTypes", "splitTypes",
                         "isFeatureSplit", "isSplitRequired" -> throw new IOException("APK split");
                    case "versionName" -> {
                        require(!named && parser.getAttributeNameResourceId(i) == 0x0101021c
                                && parser.getAttributeValueType(i) == AndroidBinXmlParser.VALUE_TYPE_STRING
                                && info.version().equals(parser.getAttributeStringValue(i)), "versionName");
                        named = true;
                    }
                }
            }
        }
        require(named, "versionName");
    }

    static void verifyLibraries(ZipFile zip, Set<String> expected, String runner) throws IOException {
        var runners = new HashSet<String>();
        var paths = new HashSet<String>();
        var entries = zip.entries();
        while (entries.hasMoreElements()) {
            var entry = entries.nextElement();
            String path = entry.getName();
            if (!path.startsWith("lib/") || entry.isDirectory() || ("libnative_runner.so".equals(runner) && !path.endsWith(".so"))) continue;
            require(paths.add(path), "duplicate ELF");
            String[] parts = path.split("/");
            require(parts.length == 3 && expected.contains(parts[1]), "ABI");
            String abi = parts[1];
            // Check ELF64 little-endian e_machine as well as the packaging directory.
            try (var in = zip.getInputStream(entry)) {
                var elf = ByteBuffer.wrap(in.readNBytes(20)).order(ByteOrder.LITTLE_ENDIAN);
                require(elf.remaining() == 20 && elf.getInt(0) == 0x464c457f
                        && elf.get(4) == 2 && elf.get(5) == 1
                        && elf.getShort(18) == ("arm64-v8a".equals(abi) ? 183 : 62), "ELF");
            }
            if (parts[2].equals(runner)) require(runners.add(abi), "ABI");
        }
        require(runners.equals(expected), "ABI");
    }

    static String sha256(byte[] cert) {
        return HexFormat.of().formatHex(sha().digest(cert));
    }

    static String digest(File apk) throws IOException {
        var digest = sha();
        try (var in = Files.newInputStream(apk.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[128 * 1024];
            for (int n; (n = in.read(buffer)) != -1;) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                digest.update(buffer, 0, n);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static void require(boolean valid, String check) throws IOException {
        if (!valid) throw new IOException("APK " + check);
    }
}
