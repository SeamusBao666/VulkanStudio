"""Pinned upstream texts supplemental to Cargo.lock. Run explicitly to seed an offline cache."""
import hashlib
import io
from pathlib import Path
import sys
import tarfile
import urllib.request


# Commit from the packaged .cargo_vcs_info.json, canonical repository, path and SHA-256.
PINS = {
    "00f97c948e95beb7b2c966fcdb5f946c2a89baeb": (
        "open-telemetry/opentelemetry-rust", "LICENSE",
        "c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4"),
    "0c8d107ab963362ba47ee3ab9e0173bc39bd101d": (
        "facebook/starlark-rust", "LICENSE",
        "50e6751797c50dedd75ef1b8a0d9e42f5f8472e9fbce91f34718e9f97b0c780a"),
    "10f2ba388fca20f7349996ebae26ccda7a6fda5c": (
        "rust-windowing/android-ndk-rs", "LICENSE-APACHE",
        "c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4"),
    "1dce5297090804082e9639d2b7d851ba815aa359": (
        "Aleph-Alpha/ts-rs", "LICENSE",
        "db7f7f8e7236a2d0b41b855b2501b7b913caebbcda6ce498637a304ad1706ce1"),
    "285dc925f98403ff426acc70968f104dc820d4f2": (
        "open-telemetry/opentelemetry-rust", "LICENSE",
        "c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4"),
    "33045a124105c939d1e2cbdcb5a39e5d868ffa03": (
        "jni-rs/jni-rs", "LICENSE-APACHE",
        "a60eea817514531668d7e00765731449fe14d059d3249e0bc93b36de45f759f2"),
    "4733273a10a791762e2b7727850032b0c9b8536d": (
        "plabayo/rama", "LICENSE-APACHE",
        "95bd3988beee069fa2848f648dab43cc6e0b2add2ad6bcb17360caf749802bcc"),
    "5ae9458a4ec44c5318f37ddc7569c1d4ae8a69e7": (
        "jni-rs/jni-rs", "LICENSE-APACHE",
        "a60eea817514531668d7e00765731449fe14d059d3249e0bc93b36de45f759f2"),
    "5f835025d16d691f168315dda93efc52ae1e4e5e": (
        "Marwes/schemafy", "LICENSE",
        "a11232911aa0d746688b560af367728021184084eeb6328a1922d60925c5eda0"),
    "64d77b7a5f119d7b55b4e2c169a4668067ff59e6": (
        "jni-rs/jni-sys", "LICENSE-APACHE",
        "c6596eb7be8581c18be736c846fb9173b69eccf6ef94c5135893ec56bd92ba08"),
    "756ae7daba100d194aa0260131937b7d96672549": (
        "facebookexperimental/rust-shed", "LICENSE-APACHE",
        "bb28c48e3e078166e91cfc2b6db7ffebb8a0973b9e23b3df060561292d8d69ec"),
    "7a854c9c8c02dab2ebea19e02e6693a5730a8b2a": (
        "str4d/rage", "LICENSE-APACHE",
        "3708458dee7f359ac6c9c5558023ed481be87e5372c43ebd7f2ca7ad23c12026"),
    "7fdc590466ea63ca2367ac10fb1b881fe561f1a8": (
        "projectfluent/fluent-langneg-rs", "LICENSE-APACHE",
        "b40930bbcf80744c86c46a12bc9da056641d722716c378f5659b9e555ef833e1"),
    "895c0433c3727a552970ce961e398e20e52d6353": (
        "stepancheg/rust-protoc-bin-vendored", "LICENSE.txt",
        "97647e63047ef75a82ee2928b335df94f45c87e08777dc033393c73294f3a57a"),
    "8978f3cd91b2908e1e61f6b58f84293097abf8f1": (
        "facebook/starlark-rust", "LICENSE",
        "50e6751797c50dedd75ef1b8a0d9e42f5f8472e9fbce91f34718e9f97b0c780a"),
    "a20e5f7319c896737ad0f2557037817b91ad854f": (
        "rusticata/asn1-rs", "LICENSE-APACHE",
        "a60eea817514531668d7e00765731449fe14d059d3249e0bc93b36de45f759f2"),
    "a4a95eac75043f4bffb127c7c8ec886b5b106053": (
        "whatisinternet/inflector", "LICENSE.md",
        "03d1bd5bfbee8d44651e7f57faf9e5b4eda4233f0d4eda36a716f2f0533d230b"),
    "c955befd609a31d8d87bc2d8778969b56e31502d": (
        "maxlambrecht/rust-spiffe", "LICENSE",
        "c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4"),
    "d0715d5b7cca72e228d6e6c4de154bd30dfdd06a": (
        "zbraniecki/pluralrules", "intl_pluralrules/LICENSE-APACHE",
        "62c7a1e35f56406896d7aa7ca52d0cc0d272ac022b5d2796e7d6905db8a3636a"),
    "d36b805dbd7dd65f2df947235c5bcc573afe2c76": (
        "rust-bakery/cookie-factory", "LICENSES/MIT.txt",
        "d09216dc1ea5f273997667935a8d6514d80f00b89fb6954ecc3a43e0a6e360de"),
    "d742c6fffce99ee89da91b934e7ce6fb2a82680c": (
        "Michael-F-Bryan/include_dir", "LICENSE",
        "9369f62987b3a116111f2edfdc4cc72633e44ddc94d5d0c68659cf537b76a31f"),
    "d74c030d9dc4f3cae02146d1f497ff62726ef09a": (
        "Nugine/simd", "LICENSE",
        "71674605ec4c087fe9eb534e3e4f9e26eb2e4aabcd76a29fd156c6a844d44b3d"),
    "ed4bafc35af7a284357cf4e77e26b9c3eb0266ca": (
        "hyperium/tonic", "LICENSE",
        "e24a56698aa6feaf3a02272b3624f9dc255d982970c5ed97ac4525a95056a5b3"),
    "f6383f367e9aa514a3b5fbce7feede08a425d647": (
        "str4d/rage", "LICENSE-APACHE",
        "3708458dee7f359ac6c9c5558023ed481be87e5372c43ebd7f2ca7ad23c12026"),
}

RATATUI = "50eb43e8d742c9c61a9391e42b2184fce54dbd1893a1bb1c85b8c9ee217ab1f5"
DAP_TERMS = ("microsoft/debug-adapter-protocol", "a62c4164506dad981bbccd4d278c584255f1b5b8",
             "License.txt", "8f1242d5b277faab16d63f91b381b185ab3a12435341ad80c0478cb4226cdb91")
DAP_MIT = ("microsoft/debug-adapter-protocol", "331d48971b70b3e5c825760b43e389ca5671d347",
             "License-code.txt", "646f8936b8ddcd14e13e578ff6857e368780b0d1a4f6066bee89211923a373e2")
RATATUI_CRATE = "3274ba0a2c5e1bcad2a2005d20f4dc59dad26b2eb0940fb094500dba4099d57d"
RATATUI_URL = "https://static.crates.io/crates/ratatui/ratatui-0.30.2.crate"

# Additional root notices for the review target. Tree-sitter's packaged
# LICENSE covers a nested Unicode component. display_container declares OR
# in Cargo.toml, while its sole source file refers to both licenses.
REVIEW_TEXTS = {
    "tree-sitter v0.25.10": ("tree-sitter/tree-sitter", "da6fe9beb4f7f67beb75914ca8e0d48ae48d6406",
                              "LICENSE", "5f9cf9fb6acb1972b35ae29119ce563bb60ec097656bc4b69b9bac2d04c7a147"),
    "display_container v0.9.0": ("facebookincubator/gazebo", "13efb6d415c4729178dfccc36fa9c87491f0813d",
                                 "LICENSE-MIT", "da6d3703ed11cbe42bd212c725957c98da23cbff1998c05fa4b3d976d1a58e93"),
}


def checked(data, expected):
    if hashlib.sha256(data).hexdigest() != expected:
        raise ValueError(f"Unexpected license input, expected SHA-256 {expected}")
    return data


def raw_url(repo, rev, path):
    return f"https://raw.githubusercontent.com/{repo}/{rev}/{path}"


def download(url):
    with urllib.request.urlopen(url, timeout=30) as response:
        return response.read(2_000_000)


def fetch(cache, review=False):
    cache.mkdir(exist_ok=True, parents=True)
    items = [(repo, rev, path, digest) for rev, (repo, path, digest) in PINS.items()]
    extra = REVIEW_TEXTS.values() if review else (DAP_TERMS, DAP_MIT)
    for repo, rev, path, digest in [*items, *extra]:
        doc = cache / digest
        if not doc.exists():
            doc.write_bytes(checked(download(raw_url(repo, rev, path)), digest))
        checked(doc.read_bytes(), digest)
    ratatui = cache / RATATUI
    if not ratatui.exists():
        raw = checked(download(RATATUI_URL), RATATUI_CRATE)
        with tarfile.open(fileobj=io.BytesIO(raw), mode="r:gz") as crate:
            ratatui.write_bytes(checked(crate.extractfile("ratatui-0.30.2/LICENSE").read(), RATATUI))
    checked(ratatui.read_bytes(), RATATUI)


if __name__ == "__main__":
    if len(sys.argv) not in (2, 3) or len(sys.argv) == 3 and sys.argv[2] != "--review":
        raise SystemExit("license_inputs.py CACHE [--review]")
    fetch(Path(sys.argv[1]), len(sys.argv) == 3)
