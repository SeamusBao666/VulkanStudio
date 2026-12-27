"""Build the offline MCP desktop adapter from two public Python sources only."""
import argparse
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo


def build(target):
    base = Path(__file__).resolve().parent
    with ZipFile(target, "x") as archive:
        for name, source in (("__main__.py", "studio_agent.py"), ("studioctl.py", "studioctl.py")):
            code = (base / source).read_bytes()
            compile(code, name, "exec")
            info = ZipInfo(name)
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            archive.writestr(info, code, compress_type=ZIP_DEFLATED)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="New .pyz path, e.g. VulkanStudio-MCP.pyz")
    args = parser.parse_args()
    if args.output.suffix != ".pyz":
        parser.error("Use a new .pyz file")
    build(args.output)
