"""Run native EDT and worker regression tests against the full product JARs."""
from pathlib import Path
import argparse,hashlib,json,os,re,subprocess,sys,tempfile,uuid,zipfile,xml.etree.ElementTree as ET
from validation_process import JAVA_LIMITS, JAVAC_LIMITS, run as run_process
from artifact_inputs import bundle_source_resources, test_input_paths, validate_input_hashes
root=Path(__file__).resolve().parent.parent
sys.stdout.reconfigure(encoding='utf-8')

def execute(command, resource_receipt, log_file):
 with log_file.open('w',encoding='utf-8') as stream:
  return run_process(command,resource_receipt,cwd=root,stdout=stream,stderr=subprocess.STDOUT)

def checked(command, resource_receipt, log_file):
 result=execute(command, resource_receipt, log_file)
 if result.returncode:
  print(log_file.read_text(encoding='utf-8',errors='replace'),flush=True)
  result.check_returncode()

p=argparse.ArgumentParser();p.add_argument('--build',required=True);p.add_argument('--java-home',default=os.environ.get('JAVA_HOME'))
selection = p.add_mutually_exclusive_group()
selection.add_argument('--test-class', action='append', help='Run only these enabled regression classes')
selection.add_argument('--supplemental-manifest', type=Path,
                       help='Run the listed supplemental core and UI classes with Equinox test services')
p.add_argument('--native-swt', action='store_true',
               help='Run an explicitly selected supplemental SWT suite on its owned display')
p.add_argument('--jacoco-agent', type=Path, help='Record coverage during the full product qualification')
a=p.parse_args()
if not a.java_home:p.error('Set JAVA_HOME to JDK 17+')
if a.native_swt and not a.supplemental_manifest:
 p.error('--native-swt requires --supplemental-manifest')
if a.jacoco_agent and (a.supplemental_manifest or a.test_class):
 p.error('--jacoco-agent requires the full product suite')
build=Path(a.build).resolve();meta=json.loads((build/'build.json').read_text(encoding='utf-8'));java=Path(a.java_home)
def dependency(environment_name, bundle_prefix):
 override=os.environ.get(environment_name)
 if override:return Path(override)
 for entry in meta['classpath']:
  path=Path(entry)
  if path.name.startswith(bundle_prefix) and path.is_file():return path
 raise RuntimeError('Target dependency unavailable: '+environment_name)
junit=dependency('JUNIT_JAR','org.junit_')
hamcrest=dependency('HAMCREST_JAR','org.hamcrest_')
if not junit.is_file() or not hamcrest.is_file():raise RuntimeError('Set JUNIT_JAR and HAMCREST_JAR')
cp=';'.join(meta['artifacts']+meta['classpath']+[str(junit),str(hamcrest)])
base=root/'bundles/com.codepilot1c.core.tests/src/com/codepilot1c/core'
enabled=(root/'agent-bridge/test-suite.txt').read_text(encoding='utf-8').splitlines()
supplemental = a.supplemental_manifest
test_roots = [base.parents[2]]
inputs = test_input_paths(root)
if supplemental:
 supplemental = supplemental.resolve(strict=True)
 tests = json.loads(supplemental.read_text(encoding='utf-8'))['classes']
 if (not isinstance(tests, list) or not tests or any(
         not isinstance(name, str) or not re.fullmatch(r'(?:[A-Za-z_]\w*\.)+[A-Za-z_]\w*', name)
         for name in tests) or len(tests) != len(set(tests)) or set(tests) & set(enabled)):
  raise ValueError('The supplemental manifest must list distinct supplemental test classes')
 test_roots.append(root/'bundles/com.codepilot1c.ui.tests/src')
 inputs.update(test_roots[-1].rglob('*.java'))
 inputs.add(supplemental)
else:
 tests = a.test_class or enabled
 if any(name not in enabled for name in tests):raise RuntimeError('Requested regression class is not enabled')
sources=[]
# javac resolves shared test fixtures through sourcepath for both focused and full runs.
for name in tests:
 relative = Path(name.replace('.', '/') + '.java')
 candidates = [directory / relative for directory in test_roots if (directory / relative).is_file()]
 if len(candidates) != 1:
  raise RuntimeError('Expected one regression source: ' + name)
 if candidates[0] not in sources:
  sources.append(candidates[0])
if supplemental and not a.native_swt:
 # Loaded reflectively by RuntimeArtifactTestRunner, even for an isolated single-class selection.
 sources.append(base/'harness/EquinoxTestRuntimeListener.java')
sources.append(root/'tools/RuntimeArtifactTestRunner.java')
input_hashes={str(path):hashlib.sha256(path.read_bytes()).hexdigest() for path in sorted(inputs)}
artifact_hashes={path:hashlib.sha256(Path(path).read_bytes()).hexdigest() for path in meta['artifacts']}
run=build/'test-results'/uuid.uuid4().hex
classes=run/'test-classes';classes.mkdir(parents=True)
quote=lambda s:'"'+str(s).replace('\\','/')+'"'
sourcepath = os.pathsep.join(map(str, test_roots))
args=run/'test-javac.args';args.write_text('\n'.join(['--release','17','-encoding','UTF-8','-sourcepath',quote(sourcepath),'-classpath',quote(cp),'-d',quote(classes)]+[quote(x) for x in sources]),encoding='utf-8')
checked([str(java/'bin/javac.exe'),*JAVAC_LIMITS,'@'+str(args)],run/'compile-resources.json',run/'compile.log')
report=run/'junit.json'
args=run/'test-java.args'

def java_arguments(classpath, extra=()):
 args.write_text('\n'.join([
     '-Djavax.xml.parsers.DocumentBuilderFactory=com.sun.org.apache.xerces.internal.jaxp.DocumentBuilderFactoryImpl',
     '-Dcore.bundle.path=' + quote(meta['artifacts'][0]), '-Dui.bundle.path=' + quote(meta['artifacts'][1]),
     *extra, '-classpath', quote(classpath), 'RuntimeArtifactTestRunner', quote(report), *tests
 ]), encoding='utf-8')

if supplemental:
 with tempfile.TemporaryDirectory(prefix='edt-supplemental-') as directory:
  home = Path(directory) / 'home'
  temp = Path(directory) / 'tmp'
  home.mkdir()
  temp.mkdir()
  runtime_flag = '-Dcodepilot.test.swt=true' if a.native_swt else '-Dcodepilot.test.equinox=true'
  java_arguments(os.pathsep.join([str(classes), *map(str, test_roots), cp]), [
      runtime_flag, '-Duser.home=' + quote(home), '-Djava.io.tmpdir=' + quote(temp),
      '-Dlog4j.defaultInitOverride=true',
      '-Dhttp.proxyHost=127.0.0.1', '-Dhttp.proxyPort=9', '-Dhttps.proxyHost=127.0.0.1', '-Dhttps.proxyPort=9',
      '-Dhttp.nonProxyHosts=localhost|127.*|[::1]',
  ])
  execution = execute([str(java/'bin/java.exe'), *JAVA_LIMITS, '@' + str(args)],
                      run/'test-resources.json', run/'test.log')
 if not report.is_file():
  raise RuntimeError(f'Supplemental JVM exited {execution.returncode} before writing its report; see {run / "test.log"}')
 outcomes = json.loads(report.read_text(encoding='utf-8'))
 validate_input_hashes(input_hashes, inputs, 'Supplemental test verification')
 if any(hashlib.sha256(Path(path).read_bytes()).hexdigest() != digest for path, digest in artifact_hashes.items()):
  raise RuntimeError('Product artifact changed during supplemental verification')
 passed = execution.returncode == 0 and outcomes['tests_passed'] > 0 and outcomes['tests_failed'] == 0
 result = {'status': 'passed' if passed else 'failed', 'test_selection': 'supplemental', 'product_boundary_passed': False,
           'runtime': 'native_swt' if a.native_swt else 'equinox',
           'tests_passed': outcomes['tests_passed'], 'tests_failed': outcomes['tests_failed'],
           'tests_skipped': outcomes['tests_skipped'], 'junit_report': str(report), 'test_classes': tests,
           'test_source_hashes': input_hashes, 'artifact_hashes': artifact_hashes}
 (run/'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
 print(json.dumps({key: result[key] for key in ('tests_passed', 'tests_failed', 'tests_skipped')} | {
     'report': str(run/'result.json')}), flush=True)
 raise SystemExit(0 if passed else 1)
coverage = None
java_options = []
if a.jacoco_agent:
 agent = a.jacoco_agent.resolve(strict=True)
 agent_sha256 = hashlib.sha256(agent.read_bytes()).hexdigest()
 coverage_data = run / 'jacoco.exec'
 options = f'destfile={coverage_data},append=false,includes=com.codepilot1c.*'
 java_options.append(quote(f'-javaagent:{agent}={options}'))
java_arguments(str(classes) + ';' + cp, java_options)
checked([str(java/'bin/java.exe'),*JAVA_LIMITS,'@'+str(args)],run/'test-resources.json',run/'test.log')
if a.jacoco_agent:
 data = coverage_data.read_bytes()
 if not data or hashlib.sha256(agent.read_bytes()).hexdigest() != agent_sha256:
  raise RuntimeError('JaCoCo instrumentation did not produce verified execution data')
 coverage = {'agent': str(agent), 'agent_sha256': agent_sha256, 'data': str(coverage_data),
             'sha256': hashlib.sha256(data).hexdigest()}
outcomes=json.loads(report.read_text(encoding='utf-8'))
if outcomes['tests_passed']<1 or outcomes['tests_failed']:
 raise RuntimeError('Selected Bridge contracts did not pass')
# Product boundary checks inspect the actual distributable artifacts.
for artifact in meta['artifacts']:
 with zipfile.ZipFile(artifact) as z:
  names=z.namelist()
  bundle_name=Path(artifact).name.split('_',1)[0]
  bundle=root/'bundles'/bundle_name
  for resource in sorted(bundle_source_resources(bundle)):
   entry=resource.relative_to(bundle/'src').as_posix()
   if entry not in names or z.read(entry) != resource.read_bytes():
    raise AssertionError('Packaged source resource differs from canonical source: '+entry)
  if '.core_' in artifact:
   required={'scripts/run-vanessa-debug.ps1','com/codepilot1c/runtime/agent/AgentRuntime.class',
             'com/codepilot1c/runtime/provider/RuntimeProviderFactory.class',
             'com/codepilot1c/core/agent/AgentRunner.class',
             'com/codepilot1c/core/agent/worker/WorkerService.class',
             'com/codepilot1c/core/mcp/host/llm/McpHostLlmBroker.class',
             'com/codepilot1c/core/agent/worker/ExternalWorkerBackend.class',
             'com/codepilot1c/core/agent/worker/WorkerExternalSessions.class',
             'worker/external_codex_worker.py','worker/codex_appserver.py'}
   if not required.issubset(names):raise AssertionError('Required product or worker runtime entry missing')
   for controller in ['external_codex_worker.py', 'codex_appserver.py']:
    if z.read('worker/'+controller) != (root/'tools/worker-pilot'/controller).read_bytes():
     raise AssertionError('Packaged worker controller differs from its canonical source: '+controller)
  manifest=z.read('META-INF/MANIFEST.MF').decode().replace('\r\n ', '')
  if 'EDT Agent Bridge' not in manifest:raise AssertionError('Unexpected product manifest')
  classpath=next(line.split(': ',1)[1] for line in manifest.splitlines() if line.startswith('Bundle-ClassPath: '))
  for entry in classpath.split(','):
   if entry.strip() != '.' and entry.strip() not in names:
    raise AssertionError('Packaged bundle library missing: '+entry.strip())
  xml=ET.fromstring(z.read('plugin.xml'))
  if '.ui_' in artifact:
   required={'com/codepilot1c/ui/views/ChatView.class',
             'com/codepilot1c/ui/preferences/ProvidersPreferencePage.class',
             'com/codepilot1c/ui/preferences/AccountPreferencePage.class',
             'com/codepilot1c/ui/theme/ThemeManager.class',
             'resources/chat.css', 'resources/chat.js'}
   if not required.issubset(names):raise AssertionError('Required internal chat or settings entry missing')
   views=xml.findall("./extension[@point='org.eclipse.ui.views']/view")
   if not any(view.attrib.get('class')=='com.codepilot1c.ui.views.ChatView' for view in views):
    raise AssertionError('Packaged internal chat view registration missing')
   pages=xml.findall("./extension[@point='org.eclipse.ui.preferencePages']/page")
   for page in ['ProvidersPreferencePage','AccountPreferencePage']:
    if not any(value.attrib.get('class')=='com.codepilot1c.ui.preferences.'+page for value in pages):
     raise AssertionError('Packaged settings page registration missing: '+page)
   diagnostics=xml.find("./extension[@point='com.codepilot1c.core.toolProvider']/tool[@class='com.codepilot1c.ui.tools.GetDiagnosticsTool']")
   if diagnostics is None:raise AssertionError('Packaged diagnostics tool registration missing')
validate_input_hashes(input_hashes,test_input_paths(root),'Product verification')
if any(hashlib.sha256(Path(path).read_bytes()).hexdigest()!=digest for path,digest in artifact_hashes.items()):
 raise RuntimeError('Product artifact changed during verification')
result={'status':'passed','tests_passed':outcomes['tests_passed'],'tests_skipped':outcomes['tests_skipped'],
        'tests_failed':outcomes['tests_failed'],'junit_report':str(report),'test_classes':tests,
        'artifact_hashes':artifact_hashes,'test_source_hashes':input_hashes,'product_boundary_passed':True,
        'test_selection':'focused' if a.test_class else 'full'}
if coverage is not None:
 result['coverage'] = coverage
(run/'result.json').write_text(json.dumps(result,indent=2)+'\n',encoding='utf-8')
print('PASS: full product, internal chat, settings and worker artifact boundary')
print(json.dumps({'tests_passed':outcomes['tests_passed'],'tests_skipped':outcomes['tests_skipped'],'report':str(run/'result.json')}))
