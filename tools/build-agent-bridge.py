"""Build the full CodePilot fork, native EDT tools and worker from explicit sources."""
from pathlib import Path
import argparse,re,json,zipfile,os,subprocess,uuid
from validation_process import JAVAC_LIMITS, run
from manifest_requirements import validate_manifest_requirements
from artifact_inputs import (RUNTIME_SOURCE_PATHS, WORKER_CONTROLLER_PATHS, bundle_resources,
                             build_input_paths, bundle_source_resources, edt_sdk_classpath, file_sha256,
                             product_classpath, product_sources, toolchain_input_paths,
                             validate_input_hashes, validate_toolchain)
parser=argparse.ArgumentParser()
parser.add_argument('--edt-home',default=os.environ.get('CODEPILOT_EDT_HOME'))
parser.add_argument('--java-home',default=os.environ.get('JAVA_HOME'))
parser.add_argument('--qualifier',default='development')
parser.add_argument('--extra-bundles',type=Path,help='Additional verified Eclipse target bundles')
parser.add_argument('--classes-root',type=Path,help='Local scratch directory for compiler class files; artifacts remain in the build directory')
parser.add_argument('--summary', action='store_true', help='Print a compact summary while preserving the complete build.json receipt')
args=parser.parse_args()
root=Path(__file__).resolve().parent.parent
for short in ['core','ui']:
 validate_manifest_requirements((root/'bundles'/('com.codepilot1c.'+short)/'META-INF/MANIFEST.MF').read_text(encoding='utf-8-sig'))
if not args.edt_home or not args.java_home:parser.error('Set CODEPILOT_EDT_HOME and JAVA_HOME (JDK 17+)')
edt=Path(args.edt_home).resolve();java=Path(args.java_home).resolve()
if not re.fullmatch(r'[A-Za-z0-9_-]+',args.qualifier):parser.error('Invalid OSGi qualifier')
version='1.4.0.'+args.qualifier
out=root/'.runs/agent-bridge'/args.qualifier;out.mkdir(parents=True,exist_ok=True)
classes_root=args.classes_root.resolve() if args.classes_root else out
classes_root.mkdir(parents=True,exist_ok=True)
classes=classes_root/('classes-'+uuid.uuid4().hex);classes.mkdir(exist_ok=False)
sdk=edt_sdk_classpath(edt)
extra_bundles=[]
if args.extra_bundles:
 extra_bundles=sorted(args.extra_bundles.resolve(strict=True).glob('*.jar'))
 if not extra_bundles:raise RuntimeError('No additional Eclipse target bundles found')
classpath=product_classpath(root,sdk,extra_bundles)
sources=product_sources(root)
runtime_roots=[root/name for name in RUNTIME_SOURCE_PATHS]
worker_controllers=[root/name for name in WORKER_CONTROLLER_PATHS]
input_files=build_input_paths(root,sources,extra_bundles)
input_hashes={str(p):file_sha256(p) for p in sorted(input_files)}
toolchain={'edt_home':str(edt),'java_home':str(java),
           'input_hashes':{str(p):file_sha256(p) for p in sorted(toolchain_input_paths(edt,java,sdk))}}
(out/'build-inputs.json').write_text(json.dumps(input_hashes,indent=2)+'\n',encoding='utf-8')
quote=lambda s:'"'+str(s).replace('\\','/')+'"'
argfile=out/'javac.args'
argfile.write_text('\n'.join(['--release','17','-encoding','UTF-8','-Xmaxerrs','100','-classpath',quote(';'.join(classpath)),'-d',quote(classes)]+[quote(p) for p in sources]),encoding='utf-8')
with (out/'compile.log').open('w',encoding='utf-8') as log:
 result=run([str(java/'bin/javac.exe'),*JAVAC_LIMITS,'@'+str(argfile)],out/'compile-resources.json',stdout=log,stderr=subprocess.STDOUT)
if result.returncode:
 print((out/'compile.log').read_text(encoding='utf-8')[-24000:]);raise SystemExit(result.returncode)
artifacts=[]
for short in ['core','ui']:
 bundle='com.codepilot1c.'+short;base=root/'bundles'/bundle
 manifest=(base/'META-INF/MANIFEST.MF').read_text(encoding='utf-8-sig')
 libraries=sorted((base/'lib').glob('*.jar'))
 libraries=[p for p in libraries if p.name != 'codepilot-runtime-kernel.jar']
 bundle_classpath=['.']+['lib/'+p.name for p in libraries]
 manifest=re.sub(r'Bundle-ClassPath:[\s\S]*?(?=\n\S|\Z)',
                 'Bundle-ClassPath: '+',\n '.join(bundle_classpath),manifest)
 manifest=re.sub(r'Bundle-Version:.*','Bundle-Version: '+version,manifest)
 manifest=re.sub(r'Bundle-Name:.*','Bundle-Name: EDT Agent Bridge '+short.upper(),manifest)
 manifest=re.sub(r'Bundle-Vendor:.*','Bundle-Vendor: EDT Agent Bridge contributors; original CodePilot authors',manifest)
 package_sources=[p for p in sources if p.is_relative_to(base)]
 if short=='core':package_sources += [p for p in sources if any(p.is_relative_to(folder) for folder in runtime_roots)]
 pkgs=sorted({re.search(r'^package\s+([\w.]+);',p.read_text(encoding='utf-8-sig'),re.M)[1] for p in package_sources})
 manifest=re.sub(r'Export-Package:[\s\S]*?(?=\n\S|\Z)','Export-Package: '+',\n '.join(pkgs),manifest)
 # JAR manifest physical lines must be at most 72 bytes (all header names above are ASCII).
 lines=[]
 for line in manifest.strip().splitlines():
  while len(line.encode('utf-8'))>70:lines.append(line[:70]);line=' '+line[70:]
  lines.append(line)
 payload=('\r\n'.join(lines)+'\r\n\r\n').encode('utf-8')
 jar=out/(bundle+'_'+version+'.jar')
 with zipfile.ZipFile(jar,'w',zipfile.ZIP_DEFLATED) as z:
  z.writestr('META-INF/MANIFEST.MF',payload)
  class_roots=[classes/'com/codepilot1c'/short]
  if short=='core':class_roots.append(classes/'com/codepilot1c/runtime')
  for class_root in class_roots:
   for p in class_root.rglob('*.class'):z.write(p,p.relative_to(classes).as_posix())
  for p in sorted(bundle_resources(base)):
   z.write(p,p.relative_to(base).as_posix())
  for library in libraries:
   z.write(library, 'lib/'+library.name)
  z.write(base/'plugin.xml','plugin.xml')
  if short=='core':
   for controller in worker_controllers:
    z.write(controller, 'worker/'+controller.name)
  if short=='core':z.write(root/'tools/run-vanessa-debug.ps1','scripts/run-vanessa-debug.ps1')
  for p in sorted(bundle_source_resources(base)):z.write(p,p.relative_to(base/'src').as_posix())
  z.write(root/'LICENSE','LICENSE');z.write(root/'THIRD_PARTY_NOTICES.md','THIRD_PARTY_NOTICES.md')
 artifacts.append(str(jar))
current_extra=sorted(args.extra_bundles.resolve(strict=True).glob('*.jar')) if args.extra_bundles else []
validate_input_hashes(input_hashes,build_input_paths(root,product_sources(root),current_extra),'Product build')
report={'version':version,'sources':len(sources),'classpath_entries':len(classpath),'artifacts':artifacts,
        'compiler_classes_directory':str(classes),
        'original_codepilot_on_classpath':False,'classpath':classpath,'build_input_hashes':input_hashes,
        'toolchain':toolchain,
        'extra_bundles':[{'path':str(p),'sha256':input_hashes[str(p)]} for p in extra_bundles],
        'extra_bundles_directory':str(args.extra_bundles.resolve()) if args.extra_bundles else None}
validate_toolchain(root,report)
(out/'build.json').write_text(json.dumps(report,indent=2),encoding='utf-8')
if args.summary:
 summary = {key: report[key] for key in [
     'version', 'sources', 'classpath_entries', 'artifacts', 'original_codepilot_on_classpath']}
 summary['build_inputs'] = len(input_hashes)
 summary['toolchain_inputs'] = len(toolchain['input_hashes'])
 summary['report'] = str(out / 'build.json')
 print(json.dumps(summary))
else:
 print(json.dumps({k:v for k,v in report.items() if k!="classpath"}))
