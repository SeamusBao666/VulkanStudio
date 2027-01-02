"""Compile the real guards using the same desktop test dependencies as ../check.py."""
import argparse
import ast
import os
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
APP = ROOT / 'app/src/main/java/dev/vklab/lab'
JAVA = Path(os.environ['JAVA_HOME']) / 'bin'
cli = argparse.ArgumentParser(description=__doc__)
cli.add_argument('--classes', type=Path, required=True, help='Compiled VicoFun CLI product classes')
cli.add_argument('--jars', default=os.getenv('STUDIO_TEST_JARS'), help='org.json and Gson classpath')
args = cli.parse_args()
if not args.classes.is_dir() or not args.jars:
    cli.error('Supply compiled classes and JVM test jars')
tree = ast.parse((ROOT/'tools/test_agent.py').read_text(encoding='utf-8'))
stubs = next(x.value for x in tree.body if isinstance(x, ast.Assign) and
             getattr(x.targets[0], 'id', None) == 'JVM_SOURCES')
with tempfile.TemporaryDirectory(prefix='offline-', dir=HERE) as work:
    dest = Path(work)
    for k, v in zip(stubs.keys, stubs.values):
        name = ast.literal_eval(k)
        if name in ('JsonReader', 'JsonToken', 'MalformedJsonException', 'Bitmap', 'SystemClock', 'Handler'):
            (dest/(name+'.java')).write_text(ast.literal_eval(v), encoding='utf-8')
    cp = os.pathsep.join((work, args.jars, str(args.classes.resolve())))
    names = 'ChatGptResponses DshPiRequest DshPiReply DshWire McpServer Protocol ApiReply AgentDriver AgentProvider ModelProvider'
    subprocess.run([JAVA/'javac', '--release', '17', '-encoding', 'UTF-8', '-cp', cp, '-d', dest,
                    *dest.glob('*.java'), *(APP/(name+'.java') for name in names.split()),
                    HERE.parent/'PiRequestChecks.java', HERE/'SiwcChecks.java'], check=True, timeout=60)
    subprocess.run([JAVA/'java', '-cp', cp, 'dev.vklab.lab.SiwcChecks'], check=True, timeout=20)
