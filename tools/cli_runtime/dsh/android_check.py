"""Focused, offline javac/aapt2 check with a QA88 Termux source tree and cached CLI classes."""
import argparse
import os
from pathlib import Path
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
PACKAGE = Path('dev/vklab/lab')
MAIN = Path('app/src/main/java') / PACKAGE
CLI = Path('app/src/cliProduct/java') / PACKAGE
JAVA = Path(os.environ['JAVA_HOME']) / 'bin'
SDK = Path(os.environ['ANDROID_HOME'])
ANDROID = SDK / 'platforms/android-36/android.jar'
AAPT = SDK / 'build-tools/36.0.0' / ('aapt2.exe' if os.name == 'nt' else 'aapt2')
CHANGED = ('DshDriver DshClient DshWire DshPiRequest DshPiReply DshRoute AgentDriver AgentCompatibility ApiCatalog ApiProvider '
           'AiMenus CodexDriver CodexPanel StudioOperator CliEndpoint TermuxPackage AcpPanel ToolSummary StudioActions').split()


def run(*args):
    subprocess.run(args, check=True, timeout=180)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--bridge', type=Path, default=ROOT, help='QA88 shared Termux checkout, read only')
    p.add_argument('--classes', type=Path, required=True, help='Compiled personal CLI app dependencies')
    p.add_argument('--bash', type=Path, required=True, help='Bash with coreutils e.g. Git Bash on Windows')
    p.add_argument('--tmp', type=Path, required=True)
    p.add_argument('--commands-only', action='store_true', help='Skip separately verified SDK/provider tests')
    args, checks = p.parse_known_args()
    with tempfile.TemporaryDirectory(dir=args.tmp, prefix='android-dsh-') as name:
        lab = Path(name).resolve()
        manifest = lab/'AndroidManifest.xml'
        manifest.write_text('<manifest xmlns:android="http://schemas.android.com/apk/res/android" '
                            'package="dev.vklab.lab"><uses-sdk android:minSdkVersion="34"/></manifest>')
        run(AAPT, 'compile', '--dir', ROOT/'app/src/main/res', '-o', lab/'resources.zip')
        run(AAPT, 'link', '--java', lab, '--manifest', manifest, '-I', ANDROID,
            '-o', lab/'resources.ap_', lab/'resources.zip')
        sources = [ROOT/MAIN/(f+'.java') for f in CHANGED]+[lab/PACKAGE/'R.java']
        cp = os.pathsep.join(map(str, [args.classes.resolve(), ANDROID]))
        bridge = args.bridge.resolve()
        for flavor in ('cli', 'noncli'):
            output = lab/flavor
            output.mkdir()
            if flavor == 'cli':
                files = [bridge/CLI/(f+'.java') for f in ('TermuxCommand', 'AgySetup', 'TermuxRunner', 'TermuxProgress')]
                files += [bridge/MAIN/(f+'.java') for f in ('AcpLink', 'AcpClient')]
                files += [*sorted((ROOT/CLI).glob('Dsh*.java')), HERE/'CommandChecks.java']
            else:
                files = [ROOT/'app/src/noCliProduct/java'/PACKAGE/(f+'.java') for f in ('DshSetup','TermuxRunner','AgySetup')]
            run(JAVA/'javac', '--release', '17', '-encoding', 'UTF-8', '-proc:none',
                '-classpath', cp, '-d', output, *sources, *files)
            print(flavor, 'source compilation PASS', len(sources)+len(files), flush=True)
        ui = os.pathsep.join(map(str, [lab/'cli', ANDROID]))
        run(JAVA/'java', '-cp', ui+os.pathsep+cp, 'dev.vklab.lab.CommandChecks',
            ROOT/'app/src/cliProduct/assets/dsh', lab, args.bash.resolve())
        if args.commands_only:
            return
        run(sys.executable, HERE/'check.py', '--ui-classpath', ui, '--classes', args.classes,
            '--tmp', lab, *checks)


if __name__ == '__main__':
    main()
