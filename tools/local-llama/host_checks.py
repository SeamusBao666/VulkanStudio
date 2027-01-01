"""Run after :app:assembleDebug and :studio-agent:clientClasspath, using existing JVM fixtures."""
from pathlib import Path
import os, subprocess, sys, tempfile

here=Path(__file__).resolve().parent
src=here.parents[1]
platform=Path(os.environ["ANDROID_HOME"])/"platforms"/"android-36"/"android.jar"
java=Path(os.environ["JAVA_HOME"])/"bin"
app=Path(os.environ.get("STUDIO_TEST_BUILD",src/"app"/"build"/"localDevice")).resolve()/"intermediates"
classes=app/"javac"/"debug"/"compileDebugJavaWithJavac"/"classes"
resources=app/"compile_and_runtime_not_namespaced_r_class_jar"/"debug"/"processDebugResources"/"R.jar"
if not classes.exists() or not resources.is_file():raise RuntimeError("Build the selected local 4B variant first")
os.environ["STUDIO_TEST_JARS"]+=os.pathsep+str(classes)+os.pathsep+str(resources)
sys.path.insert(0,str(here.parent))
from test_agent import JVMTests
with tempfile.TemporaryDirectory() as scratch:
    try:
        JVMTests.setUpClass()
        cp=os.pathsep.join([scratch,JVMTests.cp,str(platform)])
        subprocess.run([java/"javac","-encoding","UTF-8","-cp",cp,"-d",scratch,here/"LocalAtomicChecks.java",
            here/"LocalModelStoreTest.java"],check=True)
        for suite in ("LocalAtomicChecks","LocalModelStoreTest"):
            subprocess.run([java/"java","-cp",cp,"dev.vklab.lab."+suite,scratch],check=True,timeout=45)
    finally:JVMTests.doClassCleanups()
    deps=(src/"studio-agent"/"build"/"client-classpath.txt").read_text().strip()
    argfile=Path(scratch)/"cp.args"
    argfile.write_text('-cp "'+deps.replace(chr(92),"/")+'"',encoding="utf-8")
    subprocess.run([java/"java","@"+str(argfile),here/"LocalProtocolCheck.java"],check=True,timeout=75)
