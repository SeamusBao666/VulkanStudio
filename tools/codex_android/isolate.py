"""Create a separate Android-only App Server workspace after prepare.py."""
from pathlib import Path
import shutil
import sys

from prepare import RELEASE_LOCK, replace, verify

HERE = Path(__file__).resolve().parent
HASHES = {
    "http-client/src/lib.rs": "d8bf03d499048271b82bd09a2778f9022a4c66dce46bf90e27da2ded53faaa09",
    "http-client/src/transport.rs": "bf2d9d123235e2fbfc63ebba610362b88a91788104fcf1ddf3f38f1331331bbc",
    "utils/home-dir/src/lib.rs": "1338259489ade54b01caa1468b6d25fc5a183657fa94cca0add8b91865635ef5",
    "app-server/Cargo.toml": "008d799a0ecf6a3e736f93a8189e70556dfa7ad3449423c4e8470c37ee4afa23",
    "app-server/src/lib.rs": "f2df6d09bcae07920023f24e6619b07b6e8f52350cd4fae8563e85b7424f4594",
    "state/src/sqlite.rs": "1c2eb86046f8c9574414f90432b82ef234dde938f82b89e665d47bac8b60dd0d",
    "runtime-agent-instance/src/installation_id.rs": "bb2bfb6f4a9c29b4e61fb3adb677b21878889f1c0149bbcf74e6a4cfa7b6e0be",
}


def isolate(work):
    source = work / "upstream/codex-rust-v0.180.0"
    dest = work / "isolated/codex-rust-v0.180.0"
    root = dest / "codex-rs"
    verify(source / "codex-rs/Cargo.lock", RELEASE_LOCK)
    for file, digest in HASHES.items():
        verify(source / "codex-rs" / file, digest)
    shutil.copytree(source, dest)

    def edit(file, before, after):
        path = root / file
        path.write_text(replace(path.read_text(), before, after))

    edit("app-server/Cargo.toml", "[lib]", '[lib]\ncrate-type = ["cdylib"]')
    for crate, name in (("app-server", "studio_jni"), ("http-client", "studio_pipe")):
        shutil.copyfile(HERE / f"{name}.rs", root / crate / "src" / f"{name}.rs")
        with (root / crate / "src/lib.rs").open("a") as f:
            f.write(f"\n#[cfg(target_os = \"android\")]\npub mod {name};\n")

    # Keep normal migration logic, using upstream's in-memory pool for all stores.
    edit("state/src/sqlite.rs", "        self.prepare_logs_directory(path).await?;",
         "        if cfg!(target_os = \"android\") { return Ok(Self::open_in_memory_pool().await?); }\n"
         "        self.prepare_logs_directory(path).await?;")
    # This read-only location always exists. User and project config are disabled.
    edit("utils/home-dir/src/lib.rs", '    let codex_home_env = std::env::var("CODEX_HOME")',
         '    if cfg!(target_os = "android") { return AbsolutePathBuf::from_absolute_path("/system"); }\n'
         '    let codex_home_env = std::env::var("CODEX_HOME")')
    edit("runtime-agent-instance/src/installation_id.rs", "    let path = codex_home.join(INSTALLATION_ID_FILENAME);",
         '    if cfg!(target_os = "android") {\n'
         '        static ID: std::sync::OnceLock<String> = std::sync::OnceLock::new();\n'
         '        return Ok(ID.get_or_init(|| Uuid::new_v4().to_string()).clone());\n'
         '    }\n    let path = codex_home.join(INSTALLATION_ID_FILENAME);')
    for method, result, adapter in (
        ("execute", "Response", 'Err(TransportError::Build("No direct requests".to_owned()))'),
        ("stream", "StreamResponse", "crate::studio_pipe::stream(req).await"),
    ):
        signature = f"    async fn {method}(&self, req: Request) -> Result<{result}, TransportError> {{"
        edit("http-client/src/transport.rs", signature,
             signature + '\n        #[cfg(target_os = "android")]\n'
             f'        if cfg!(target_os = "android") {{ return {adapter}; }}')


if __name__ == "__main__":
    isolate(Path(sys.argv[1]).resolve())
