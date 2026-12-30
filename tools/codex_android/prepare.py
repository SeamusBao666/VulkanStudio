"""Pin the App Server checkout and apply the Android portions of Termux's recipe.

Linux, Python 3.12+, Git. No Termux package, installer or binary is executed.
"""
import hashlib
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile
import urllib.request
import zipfile


CODEX = "rust-v0.180.0"
TERMUX = "a388fb4a9aa7c97e8cdef802f4ef769503266aa8"
V8 = "90a65f887a0c0f048f3784afbcb320b373c8a2e0"
LOCK = "169a68a2814a9c7a7c19991fc332e6d9aecb7bcaf1ebfe19eb201b1506940c62"
RELEASE_LOCK = "7c5ca6be121cd2e6001b89aa8dcdd4d49ff589f340ac97823bbf0f8e33a8eb60"


def verify(path, digest):
    with path.open("rb") as f:
        if hashlib.file_digest(f, "sha256").hexdigest() != digest:
            raise ValueError(f"Unexpected SHA-256 for {path}")


def fetch(cache, name, url, digest):
    path = cache / name
    if path.is_symlink():
        raise ValueError("Use a regular archive: " + str(path))
    if not path.exists():
        with tempfile.TemporaryDirectory(dir=cache) as directory:
            tmp = Path(directory) / name
            urllib.request.urlretrieve("https://codeload.github.com/" + url, tmp)
            verify(tmp, digest)
            tmp.rename(path)
    verify(path, digest)
    return path


def unpack(archive, dest):
    dest.mkdir(parents=True, exist_ok=False)
    with tarfile.open(archive, "r:gz") as src:
        src.extractall(dest, filter="data")
    root, = dest.iterdir()
    return root


def replace(text, before, after):
    if text.count(before) != 1:
        raise ValueError("Patch context changed: " + before)
    return text.replace(before, after)


def adapt(name, patch):
    # This tag has one extra struct field and a newer updater implementation.
    if name == "android-daemon-auto-start":
        patch = replace(patch, "@@ -1265,7 +1265,9 @@", "@@ -1297,8 +1297,10 @@")
        patch = replace(patch, "         key: \"daemon_auto_start\",",
                        "         audience: Audience::General,\n         key: \"daemon_auto_start\",")
    if name == "android-managed-daemon":
        patch = replace(patch, "         let allowed = if settings.auto_update_enabled {\n"
                        "             crate::update_policy::allowed(self).await\n",
                        "         // On a policy read error leave the worker alive. Its scheduled check\n"
                        "         // retries policy loading before it can install anything.\n")
        # No managed socket directory exists in this APK. Never depend on a
        # mutable environment value or replace the fixed root with a public path.
        patch = replace(patch, '+        return Ok(PathBuf::from("@TERMUX_PREFIX@/tmp/codex"));',
                        '+        return Err(io::ErrorKind::Unsupported.into());')
        patch = patch.replace("update codex with pkg instead", "update the Android app instead")
    return patch


def prepare(source, recipe):
    lock = source / "codex-rs/Cargo.lock"
    verify(lock, LOCK)
    # The release tag bumps Cargo.toml but leaves 182 workspace package
    # versions at 0.0.0. Only this exact release-stamp diff is accepted.
    lock.write_text(lock.read_text().replace('version = "0.0.0"', 'version = "0.180.0"'))
    verify(lock, RELEASE_LOCK)
    with zipfile.ZipFile(recipe) as z:
        if z.comment.decode() != TERMUX:
            raise ValueError("Unexpected Termux revision")
        for name in ("android-daemon-auto-start", "android-managed-daemon",
                     "android-mxc-sdk-unsupported", "core-config-disable-update-check"):
            patch = z.read(f"termux-packages-{TERMUX}/packages/codex/{name}.patch").decode()
            subprocess.run(["git", "apply", "--whitespace=error", "-"], cwd=source,
                           env={"GIT_CEILING_DIRECTORIES": str(source.parent)}, input=adapt(name, patch),
                           text=True, check=True)
    # No Termux trust-store assumption. This optional proxy is not the model
    # transport and must remain disabled pending separate Android TLS tests.
    tls = source / "codex-rs/network-proxy/src/native_certs.rs"
    tls.write_text(replace(tls.read_text(), '&["/data/data/com.termux/files/usr/etc/tls/cert.pem"]', '&[]'))
    # Termux supplies a dynamically linked libssl at its own prefix. Reuse
    # upstream's standalone build option with the existing locked openssl-src.
    manifest = source / "codex-rs/app-server-transport/Cargo.toml"
    manifest.write_text(replace(manifest.read_text(), "[dev-dependencies]",
                                "[target.'cfg(target_os = \"android\")'.dependencies]\n"
                                'openssl-sys = { workspace = true, features = ["vendored"] }\n\n'
                                "[dev-dependencies]"))


def main(cache, work):
    cache.mkdir(parents=True, exist_ok=True)
    tar = fetch(cache, "codex.tar.gz", f"openai/codex/tar.gz/refs/tags/{CODEX}",
                "fe7c2c5b7f594c902a23098c88529020372ad0f48227b2a01c16a15c7a6d115d")
    recipe = fetch(cache, "termux.zip", f"termux/termux-packages/zip/{TERMUX}",
                   "6cea51c29b2bdfb6d30ebb0e8ba27646ed6bbe849dbf751b8e290ffbf2dead8f")
    # Cargo resolves metadata for the whole workspace. Use the locked V8
    # source without Chromium submodules. The build checks it isn't linked.
    v8 = fetch(cache, "v8-metadata.tar.gz", f"openai-oss-forks/rusty_v8/tar.gz/{V8}",
               "b0b188d1f1d851abd78337818a28a15e84f143b082ce966976e9206617684373")
    work.mkdir(parents=True, exist_ok=False)
    source = unpack(tar, work / "upstream")
    prepare(source, recipe)
    metadata = unpack(v8, work / "metadata")
    (metadata / ".cargo-checksum.json").write_text('{"files":{},"package":null}\n')
    (work / "cargo").mkdir()
    (work / "cargo/config.toml").write_text(
        '[source.codexv8]\ngit = "https://github.com/openai-oss-forks/rusty_v8.git"\n'
        f'rev = "{V8}"\nreplace-with = "metadata"\n[source.metadata]\n'
        f'directory = "{metadata.parent.as_posix()}"\n')
    print("Prepared", source)


if __name__ == "__main__":
    main(Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve())
