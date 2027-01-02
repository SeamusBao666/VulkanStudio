"""Offline DSH checks using JDK 17, desktop Node, an installed SDK and the editor's JVM test jars."""
import argparse
import ast
import os
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
APP = ROOT / 'app/src/main/java/dev/vklab/lab'
ASSETS = ROOT / 'app/src/cliProduct/assets/dsh'
JAVA = Path(os.environ['JAVA_HOME']) / 'bin'
SOURCES = ('AgentDriver AgentProvider ModelProvider ApiProvider ApiVendor ApiCatalog Protocol ApiReply StudioActionSchema ToolMenu McpServer TaskActions LocalBridge ToolSummary McpTraffic '
           'CliMcpBindings CliMcp CliEndpoint DshClient DshWire DshDriver DshRoute DshPiRequest DshPiReply').split()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--bundle-only', action='store_true', help='Use one verified pi tree for all five APIs and check the picker')
    parser.add_argument('--receipts-only', action='store_true', help='Test receipt waits, cancellation and multi-tool calls only')
    parser.add_argument('--browser-only', action='store_true', help='Test browser tools only, including extensions when --pi-root is supplied')
    parser.add_argument('--node', required=True, type=Path)
    parser.add_argument('--sdk-root', type=Path, help='Parent directory of the verified sdk-* tree')
    parser.add_argument('--pi-root', type=Path, help='Also run the official pi-ai SDK extension against mock HTTPS')
    parser.add_argument('--only', choices=['OPENAI','GLM','GEMINI','CLAUDE'], help='Run the specified extension fixture only')
    parser.add_argument('--classes', type=Path, default=ROOT / 'app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes')
    parser.add_argument('--jars', default=os.environ.get('STUDIO_TEST_JARS'), help='org.json and Gson jars on the classpath')
    parser.add_argument('--tmp', type=Path)
    parser.add_argument('--ui-classpath', help='Optional compiled QA87 CLI app and R classes plus android.jar for selection checks')
    options = parser.parse_args()
    if options.bundle_only:
        if options.only or options.browser_only or options.receipts_only or not options.pi_root or not options.ui_classpath:
            parser.error('--bundle-only requires --pi-root and --ui-classpath, without other filters')
    elif not options.sdk_root:
        parser.error('--sdk-root is required unless running --bundle-only')
    if options.receipts_only and (options.browser_only or options.pi_root):
        parser.error('--receipts-only uses the base SDK independently')
    if not options.classes.is_dir() or not options.jars:
        parser.error('Supply compiled app classes and JVM test jars')
    node = options.node.resolve(strict=True)
    sdk = None if options.bundle_only else subprocess.check_output([node, '--no-addons', ASSETS / 'install.mjs', 'verify',
                                   options.sdk_root.resolve(strict=True)], text=True, timeout=60,
                                  env={k: v for k, v in os.environ.items() if k.upper() in ('SYSTEMROOT', 'WINDIR')}).strip()
    if options.only and not options.pi_root:
        parser.error('--only requires --pi-root')
    if options.pi_root:
        pi = subprocess.check_output([node, '--no-addons', ASSETS / 'install.mjs', 'verify-pi',
                                      options.pi_root.resolve(strict=True)], text=True, timeout=60,
                                     env={k: v for k, v in os.environ.items() if k.upper() in ('SYSTEMROOT', 'WINDIR')}).strip()
    with tempfile.TemporaryDirectory(dir=options.tmp, prefix='dsh-check-') as work:
        out = Path(work).resolve()
        # Same Android JSON substitutes as the editor's desktop contract checks.
        tree = ast.parse((ROOT / 'tools/test_agent.py').read_text(encoding='utf-8'))
        sources = next(row.value for row in tree.body if isinstance(row, ast.Assign)
                       and getattr(row.targets[0], 'id', None) == 'JVM_SOURCES')
        for key, value in zip(sources.keys, sources.values):
            name = ast.literal_eval(key)
            if name in ('JsonReader', 'JsonToken', 'MalformedJsonException', 'Bitmap', 'SystemClock', 'Handler'):
                (out / (name+'.java')).write_text(ast.literal_eval(value), encoding='utf-8')
        deps = [str(out), options.jars]
        checks = ['ClientChecks', 'WireChecks', 'ProviderChecks', 'PiRequestChecks', 'PiReplyChecks', 'DriverChecks']
        if options.ui_classpath:
            deps.append(options.ui_classpath)
            checks.append('SelectionChecks')
        else:
            (out / 'R.java').write_text('package dev.vklab.lab; final class R {static class string {'
                                        'static int glm_rate_limit,glm_busy,glm_usage_limit,glm_balance;}}', encoding='utf-8')
        cp = os.pathsep.join([*deps, str(options.classes.resolve())])
        ui_sources = []
        if options.bundle_only:
            cli = ROOT/'app/src/dshStandalone/java/dev/vklab/lab'
            ui_sources = [APP/'CodexDriver.java', cli/'DshPeer.java', cli/'DshSetup.java',
                          HERE/'standalone/SdkBundle.java', HERE/'standalone/DshService.java']
        subprocess.run([JAVA / 'javac', '--release', '17', '-encoding', 'UTF-8', '-classpath', cp, '-d', out,
                        *out.glob('*.java'), *ui_sources, *(APP / (f+'.java') for f in SOURCES),
                        HERE / 'ReceiptChecks.java', HERE / 'MultiChecks.java', HERE / 'BrowserChecks.java', *(HERE / (f+'.java') for f in checks)], check=True, timeout=60)
        if options.bundle_only:
            for test in ('SelectionChecks','ProviderChecks','PiRequestChecks','PiReplyChecks'):
                subprocess.run([JAVA / 'java', '-cp', cp, 'dev.vklab.lab.'+test], check=True, timeout=50)
            for vendor in ('DEEPSEEK','GLM','CLAUDE','OPENAI','GEMINI'):
                subprocess.run([JAVA / 'java', '-cp', cp, 'dev.vklab.lab.DriverChecks', node, pi,
                                ASSETS / 'sdk.mjs', out, vendor, 'bundle'], check=True, timeout=120)
            return
        if options.pi_root:
            vendors = [options.only] if options.only else ['GLM', 'CLAUDE', 'OPENAI', 'GEMINI']
            for vendor in vendors:
                subprocess.run([JAVA / 'java', '-cp', cp, 'dev.vklab.lab.DriverChecks', node, pi,
                                ASSETS / 'sdk.mjs', out, vendor, *(['browser'] if options.browser_only else [])],
                               check=True, timeout=120)
        if options.only:
            return
        for test in (['DriverChecks'] if options.browser_only or options.receipts_only else checks):
            args = [node, sdk, ASSETS / 'sdk.mjs', out] if test == 'DriverChecks' else []
            if options.browser_only:
                args.append('browser')
            if options.receipts_only:
                args.append('receipts')
            subprocess.run([JAVA / 'java', '-cp', cp, 'dev.vklab.lab.'+test, *args], check=True, timeout=120)


if __name__ == '__main__':
    main()
