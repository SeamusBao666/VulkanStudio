package dev.vklab.lab;

import com.android.apksig.ApkVerifier;
import dev.vklab.lab.GithubRelease.Info;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** JVM integration test with real, offline lab APKs. No Android framework or device needed. */
public final class UpdateApkTest {
    private static String PACKAGE, versionPrefix;
    private static final int SDK = 36;
    private static final String[] X86 = {"x86_64"};
    private static String installedSigner;

    public static void main(String[] args) throws Exception {
        if (args.length != 8)
            throw new IllegalArgumentException("base.apk next.apk other-signer.apk other-package.apk package versionPrefix baseCode nextCode");
        PACKAGE=args[4];
        versionPrefix=args[5];
        int base=Integer.parseInt(args[6]), target=Integer.parseInt(args[7]);
        if(base<=1||target<=base)throw new IllegalArgumentException("Expected increasing version codes");
        var first = new File(args[0]);
        var next = new File(args[1]);
        var wrongKey = new File(args[2]);
        var wrongPackage = new File(args[3]);
        var original = new ApkVerifier.Builder(first).build().verify();
        if (!original.isVerified() || original.getSignerCertificates().size() != 1)
            throw new AssertionError("Untrusted baseline fixture");
        installedSigner = UpdateApk.sha256(original.getSignerCertificates().get(0).getEncoded());

        Info old = info(first, base), good = info(next, target);
        verify(first, old, base-1, X86);
        verify(next, good, base, X86);
        verify(next, good, base, new String[]{"arm64-v8a"});
        System.out.println("PASS "+base+" -> "+target+" archive checks, x86_64 and arm64-v8a");

        reject("upgrade", () -> verify(first, old, base, X86));
        reject("upgrade", () -> verify(first, old, target, X86));
        reject("ABI", () -> verify(next, good, base, new String[]{"armeabi-v7a"}));
        reject("ABI", () -> verify(next, claims(good, target, good.version(), "x86_64",
                good.size(), good.sha256()), base, X86));
        reject("versionCode", () -> verify(next, claims(good, target+1, good.version(), "universal",
                good.size(), good.sha256()), base, X86));
        reject("versionName", () -> verify(next, claims(good, target, old.version(), "universal",
                good.size(), good.sha256()), base, X86));
        reject("size", () -> verify(next, claims(good, target, good.version(), "universal",
                good.size() - 1, good.sha256()), base, X86));
        reject("digest", () -> verify(next, claims(good, target, good.version(), "universal",
                good.size(), old.sha256()), base, X86));
        reject("signer", () -> verify(wrongKey, info(wrongKey, target), base, X86));
        reject("package", () -> verify(wrongPackage, info(wrongPackage, target), base, X86));

        // Keep the ZIP readable. Change only the DOS timestamp in its first local header.
        // Recomputing the advertised digest must not rescue an invalid signature.
        var copy = Files.createTempFile(next.getAbsoluteFile().getParentFile().toPath(), ".tamper-", ".apk");
        try {
            Files.copy(next.toPath(), copy, StandardCopyOption.REPLACE_EXISTING);
            try (var file = new RandomAccessFile(copy.toFile(), "rw")) {
                file.seek(10);
                int value = file.readUnsignedByte();
                file.seek(10);
                file.writeByte(value ^ 1);
            }
            reject("digest", () -> verify(copy.toFile(), good, base, X86));
            reject("signature", () -> verify(copy.toFile(), info(copy.toFile(), target), base, X86));
        } finally {
            Files.deleteIfExists(copy);
        }
    }

    private static Info info(File apk, int code) throws IOException {
        return new Info(code, versionPrefix + code, PACKAGE, installedSigner, "universal",
                "", "", apk.length(), UpdateApk.digest(apk));
    }

    private static Info claims(Info i, int code, String version, String abi, long size, String hash) {
        return new Info(code, version, i.packageName(), i.signerSha256(), abi, "", "", size, hash);
    }

    private static void verify(File apk, Info info, long code, String[] abis) throws IOException {
        UpdateApk.verify(apk, info, PACKAGE, code, installedSigner, abis, SDK);
    }

    private interface Check { void run() throws IOException; }

    private static void reject(String reason, Check check) throws IOException {
        try {
            check.run();
        } catch (IOException failure) {
            if (!("APK " + reason).equals(failure.getMessage())) throw failure;
            System.out.println("PASS rejected " + reason);
            return;
        }
        throw new AssertionError("Expected rejection: " + reason);
    }
}
